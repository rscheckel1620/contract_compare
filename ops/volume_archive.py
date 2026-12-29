"""Offline archive job for explicitly mounted project volumes; never accesses the Docker socket."""
import argparse
import hashlib
import json
import pathlib
import shutil
import tarfile
import time
from datetime import datetime, timezone

KINDS=('mysql-data','object-data','scanner-data')
BACKUP=pathlib.Path('/backup')


def digest(path):
    result=hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda:stream.read(1024*1024),b''):result.update(block)
    return result.hexdigest()


def validate(archive):
    for member in archive:
        path=pathlib.PurePosixPath(member.name)
        if path.is_absolute() or '..' in path.parts or not (member.isfile() or member.isdir()):
            raise ValueError('Unsafe archive member; restore stopped.')


def backup():
    if any((BACKUP/(kind+'.tgz')).exists() for kind in KINDS) or (BACKUP/'manifest.json').exists():
        raise ValueError('Backup output already contains archives; choose a fresh destination.')
    manifest=json.loads((BACKUP/'manifest.seed.json').read_text(encoding='utf-8'))
    manifest.update(schema=1,createdAt=datetime.now(timezone.utc).isoformat(),files={})
    shutil.copyfile('/config/deployment.env',BACKUP/'deployment.env')
    def keep(member):
        if pathlib.PurePosixPath(member.name).name in ('mysql.sock','mysql.sock.lock'):return None
        if not (member.isfile() or member.isdir()):raise ValueError('Unsupported volume entry: '+member.name)
        return member
    started=time.monotonic()
    for kind in KINDS:
        target=BACKUP/(kind+'.tgz')
        with tarfile.open(target,'w:gz') as archive:archive.add('/volumes/'+kind,arcname='.',filter=keep)
        manifest['files'][target.name]=digest(target)
        print(json.dumps({'archived':kind,'bytes':target.stat().st_size}),flush=True)
    manifest['files']['deployment.env']=digest(BACKUP/'deployment.env');manifest['archiveSeconds']=round(time.monotonic()-started,2)
    (BACKUP/'manifest.json').write_text(json.dumps(manifest,indent=2),encoding='utf-8')
    print(json.dumps({'backupComplete':True,'seconds':manifest['archiveSeconds']}),flush=True)


def restore():
    manifest=json.loads((BACKUP/'manifest.json').read_text(encoding='utf-8'))
    if manifest['schema']!=1:raise ValueError('Unsupported backup schema')
    for name in [*(kind+'.tgz' for kind in KINDS),'deployment.env']:
        if digest(BACKUP/name)!=manifest['files'][name]:raise ValueError('Backup checksum mismatch: '+name)
    # Validate every archive and every target before writing the first byte.
    for kind in KINDS:
        target=pathlib.Path('/volumes')/kind
        if any(target.iterdir()):raise ValueError('Restore target is not empty: '+kind)
        with tarfile.open(BACKUP/(kind+'.tgz'),'r:gz') as archive:validate(archive)
    started=time.monotonic()
    for kind in KINDS:
        with tarfile.open(BACKUP/(kind+'.tgz'),'r:gz') as archive:
            archive.extractall('/volumes/'+kind,numeric_owner=True,filter='fully_trusted')
        print(json.dumps({'restored':kind}),flush=True)
    print(json.dumps({'restoreComplete':True,'seconds':round(time.monotonic()-started,2)}),flush=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('action',choices=['backup','restore']);args=parser.parse_args()
    backup() if args.action=='backup' else restore()
