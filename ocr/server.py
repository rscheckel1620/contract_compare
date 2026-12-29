"""Internal bounded PaddleOCR adapter. No URL inputs, public ports or document logging."""
import io
import json
import logging
import os
import pathlib
import threading
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

os.environ['PADDLE_PDX_DISABLE_MODEL_SOURCE_CHECK'] = 'True'
# PaddlePaddle 3.3.1 PIR oneDNN does not yet lower PP-OCRv6 ArrayAttribute<DoubleAttribute>.
os.environ['PADDLE_PDX_ENABLE_MKLDNN_BYDEFAULT'] = 'False'
from PIL import Image
import numpy as np
import paddle
from paddleocr import PaddleOCR, DocImgOrientationClassification
from geometry import original_polygon

Image.MAX_IMAGE_PIXELS = 40_000_000

TIER_ALIASES = {
    'tiny': 'tiny',
    'small': 'small',
    'mobile': 'small',
    'medium': 'medium',
    'server': 'medium',
    'max': 'medium',
}


def resolve_tier(raw: str) -> str:
    tier = TIER_ALIASES.get((raw or 'small').strip().lower())
    if not tier:
        raise RuntimeError(
            f'Unsupported OCR_MODEL_TIER: {raw} (expected tiny, small, or medium/server/max)'
        )
    return tier


def resolve_device(raw: str) -> str:
    requested = (raw or 'cpu').strip().lower()
    if requested == 'auto':
        try:
            if paddle.device.is_compiled_with_cuda() and paddle.device.cuda.device_count() > 0:
                return 'gpu:0'
        except Exception:
            pass
        return 'cpu'
    if requested == 'gpu':
        return 'gpu:0'
    if requested == 'cpu' or requested.startswith('gpu:'):
        return requested
    raise RuntimeError(f'Unsupported OCR_DEVICE: {raw} (expected cpu, gpu, gpu:<id>, or auto)')


MODEL_TIER = resolve_tier(os.environ.get('OCR_MODEL_TIER', 'small'))
DEVICE = resolve_device(os.environ.get('OCR_DEVICE', 'cpu'))
IS_GPU = DEVICE.startswith('gpu')
DEVICE_TAG = 'gpu' if IS_GPU else 'cpu'
CPU_THREADS = max(1, int(os.environ.get('OCR_CPU_THREADS', '2')))
DET_LIMIT_SIDE_LEN = max(640, int(os.environ.get('OCR_DET_LIMIT_SIDE_LEN', '2048' if IS_GPU else '1600')))
REC_BATCH_SIZE = max(1, int(os.environ.get('OCR_REC_BATCH_SIZE', '16' if IS_GPU else '6')))

DET_MODEL = f'PP-OCRv6_{MODEL_TIER}_det'
REC_MODEL = f'PP-OCRv6_{MODEL_TIER}_rec'
MODEL_TAG = f'PP-OCRv6-{MODEL_TIER}'
MODEL_SIGNATURE = f'{MODEL_TAG}/{DEVICE_TAG}/orientation-v1/det{DET_LIMIT_SIDE_LEN}max-rec{REC_BATCH_SIZE}-thread-v4'


def create_engines():
    model = PaddleOCR(
        text_detection_model_name=DET_MODEL,
        text_detection_model_dir=f'/models/{DET_MODEL}_infer',
        text_recognition_model_name=REC_MODEL,
        text_recognition_model_dir=f'/models/{REC_MODEL}_infer',
        use_doc_orientation_classify=False, use_doc_unwarping=False,
        use_textline_orientation=False, device=DEVICE, cpu_threads=CPU_THREADS,
        enable_mkldnn=False, text_rec_score_thresh=0.0,
        # Scale detection only; recognition crops remain at source resolution.
        text_det_limit_type='max', text_det_limit_side_len=DET_LIMIT_SIDE_LEN,
        text_recognition_batch_size=REC_BATCH_SIZE,
    )
    orientation = DocImgOrientationClassification(
        model_name='PP-LCNet_x1_0_doc_ori',
        model_dir='/models/PP-LCNet_x1_0_doc_ori_infer',
        device=DEVICE, cpu_threads=CPU_THREADS, enable_mkldnn=False,
    )
    return model, orientation


# Predictor state is thread-affine (and CUDA contexts bind to threads).
# Construct AND invoke on one dedicated worker thread.
inference = ThreadPoolExecutor(max_workers=1, thread_name_prefix='ocr-inference')
model, orientation = inference.submit(create_engines).result()
lock = threading.Lock()
model_hashes = {entry['name']: entry['sha256'] for entry in json.loads(pathlib.Path('/models/manifest.json').read_text())}


def predict(pixels, parameters):
    prediction = next(iter(orientation.predict(pixels))).json
    prediction = prediction.get('res', prediction)
    confidence = float(prediction['scores'][0])
    detected_angle = int(prediction['label_names'][0])
    if detected_angle not in (0, 90, 180, 270):
        raise ValueError('orientation')
    angle = detected_angle if confidence >= .90 else 0
    upright = np.ascontiguousarray(np.rot90(pixels, angle // 90))
    payload = next(iter(model.predict(upright, **parameters))).json
    return angle, confidence, payload.get('res', payload)


def recognize_pixels(pixels, **parameters):
    return inference.submit(predict, pixels, parameters).result()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, status, value):
        data = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == '/health':
            self.reply(200, dict(status='UP', model=MODEL_TAG, tier=MODEL_TIER, device=DEVICE))
        else:
            self.reply(404, dict(code='NOT_FOUND'))

    def do_POST(self):
        if self.path != '/recognize':
            self.reply(404, dict(code='NOT_FOUND'))
            return
        try:
            size = int(self.headers.get('Content-Length', '0'))
        except ValueError:
            size = 0
        if not 0 < size <= 50 * 1024 * 1024:
            self.reply(413, dict(code='IMAGE_SIZE_LIMIT'))
            return
        if not lock.acquire(blocking=False):
            self.reply(503, dict(code='OCR_BUSY'))
            return
        timer = threading.Timer(150, lambda: os._exit(70))
        timer.daemon = True
        timer.start()
        try:
            self.connection.settimeout(20)
            data = self.rfile.read(size)
            with Image.open(io.BytesIO(data)) as image:
                width, height = image.size
                if width * height > 40_000_000:
                    raise ValueError('pixels')
                image = image.convert('RGB')
                pixels = np.asarray(image)[:, :, ::-1].copy()
                # A lossless quarter-turn avoids interpolating recognition input.
                # Boxes are inverse-mapped below; uploaded bytes are never modified.
                angle, confidence, result = recognize_pixels(pixels)
            blocks = []
            for text, score, polygon in zip(result['rec_texts'], result['rec_scores'], result['rec_polys'], strict=True):
                if not text.strip():
                    continue
                points = original_polygon(polygon, angle, width, height)
                blocks.append(dict(text=text, confidence=float(score), polygon=points))
            self.reply(200, dict(model=MODEL_SIGNATURE, modelHashes=model_hashes,
                                 width=width, height=height, blocks=blocks,
                                 orientationDegrees=angle, orientationConfidence=confidence))
        except (ValueError, Image.DecompressionBombError, OSError):
            self.reply(422, dict(code='INVALID_IMAGE'))
        except Exception as error:
            logging.warning('OCR_FAILURE type=%s', type(error).__name__)
            self.reply(503, dict(code='OCR_FAILURE'))
        finally:
            timer.cancel()
            lock.release()


if __name__ == '__main__':
    ThreadingHTTPServer(('0.0.0.0', 8090), Handler).serve_forever()
