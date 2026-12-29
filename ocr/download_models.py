"""Prefetch official PP-OCRv6 models at image build time; runtime needs no internet."""
import hashlib
import json
import os
import pathlib
import tarfile
import urllib.request

TIER_ALIASES = {
    'tiny': 'tiny',
    'small': 'small',
    'mobile': 'small',
    'medium': 'medium',
    'server': 'medium',
    'max': 'medium',
}

raw_tier = os.environ.get('OCR_MODEL_TIER', 'small').strip().lower()
tier = TIER_ALIASES.get(raw_tier)
if not tier:
    raise RuntimeError(
        f'Unsupported OCR_MODEL_TIER: {raw_tier} (expected tiny, small, or medium/server/max)'
    )

root = pathlib.Path('/models')
root.mkdir(exist_ok=True)
manifest = []
entries = json.loads(pathlib.Path('models.lock.json').read_text())
selected = [item for item in entries if item.get('tier', 'common') in (tier, 'common')]
if len(selected) != 3:
    raise RuntimeError(f'Expected 3 locked models for tier={tier}, found {len(selected)}')

for item in selected:
    name = item['name']
    url = f'https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/{name}_infer.tar'
    archive = root / f'{name}.tar'
    urllib.request.urlretrieve(url, archive)
    checksum = hashlib.sha256(archive.read_bytes()).hexdigest()
    if checksum != item['sha256'] or url != item['url']:
        raise RuntimeError(f'Official model checksum mismatch: {name}')
    with tarfile.open(archive) as tar:
        tar.extractall(root, filter='data')
    archive.unlink()
    manifest.append(dict(name=name, tier=item.get('tier', 'common'), url=url, sha256=checksum, license=item.get('license', 'Apache-2.0')))

(root / 'manifest.json').write_text(json.dumps(manifest, indent=2))
print(f'Prefetched locked PP-OCRv6 ({tier}) and document orientation models')
