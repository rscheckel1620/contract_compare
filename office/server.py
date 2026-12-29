"""Local Word normalization and PDF preview. No document data is persisted or logged."""
import http.server
import os
import pathlib
import signal
import subprocess
import tempfile
import threading

LIMIT = 50 * 1024 * 1024
CONCURRENCY = max(1, min(4, int(os.environ.get("OFFICE_CONCURRENCY", "2"))))
SLOT = threading.BoundedSemaphore(CONCURRENCY)
PROFILE = """<?xml version="1.0" encoding="UTF-8"?>
<oor:items xmlns:oor="http://openoffice.org/2001/registry">
<item oor:path="/org.openoffice.Office.Common/Security/Scripting">
<prop oor:name="MacroSecurityLevel" oor:op="fuse"><value>3</value></prop>
</item>
<item oor:path="/org.openoffice.Office.Writer/Content/Update">
<prop oor:name="Link" oor:op="fuse"><value>2</value></prop>
</item>
</oor:items>"""


def convert(data, source_format="doc", preview=False):
    signatures = {"doc": bytes.fromhex("d0cf11e0a1b11ae1"), "docx": b"PK\x03\x04"}
    if source_format not in signatures or not data.startswith(signatures[source_format]):
        raise ValueError("Invalid Word container")
    with tempfile.TemporaryDirectory(prefix="cc-office-") as directory:
        root = pathlib.Path(directory)
        profile = root / "profile"
        (profile / "user").mkdir(parents=True)
        (profile / "user/registrymodifications.xcu").write_text(PROFILE)
        source = root / ("input." + source_format)
        source.write_bytes(data)
        process = subprocess.Popen(
            ["/usr/bin/libreoffice", "-env:UserInstallation=" + profile.as_uri(),
             "--headless", "--nologo", "--nodefault", "--nofirststartwizard",
             "--convert-to", "pdf:writer_pdf_Export" if preview else "docx:Office Open XML Text",
             "--outdir", str(root), str(source)],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True,
        )
        try:
            process.wait(timeout=75)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait()
            raise TimeoutError("Office conversion timed out") from None
        output = root / ("input.pdf" if preview else "input.docx")
        if process.returncode or not output.is_file() or output.stat().st_size > LIMIT:
            raise ValueError("Office conversion failed")
        return output.read_bytes()


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, status, body=b"", content_type="text/plain"):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.reply(200 if self.path == "/health" else 404)

    def do_POST(self):
        if self.path not in ("/normalize", "/preview"):
            self.reply(404)
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length <= 0 or length > LIMIT:
            self.reply(413)
            return
        if not SLOT.acquire(blocking=False):
            self.reply(503)
            return
        try:
            self.connection.settimeout(30)
            data = self.rfile.read(length)
            if len(data) != length:
                self.reply(400)
                return
            preview = self.path == "/preview"
            source_format = self.headers.get("X-Document-Format", "doc") if preview else "doc"
            result = convert(data, source_format, preview)
            self.reply(200, result, "application/pdf" if preview else
                       "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        except ValueError:
            self.reply(422, b"Invalid document")
        except (TimeoutError, OSError):
            self.reply(503, b"Office temporarily unavailable")
        finally:
            SLOT.release()


if __name__ == "__main__":
    http.server.ThreadingHTTPServer(("0.0.0.0", 8091), Handler).serve_forever()
