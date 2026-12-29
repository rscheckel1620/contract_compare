"""Consistent, offline backup of this Compose project. Requires Docker CLI access."""
import argparse
import hashlib
import json
import pathlib
import shutil
import subprocess
from datetime import datetime, timezone

ROOT=pathlib.Path(__file__).resolve().parents[1]
ARCHIVER='eclipse-temurin:21-jre-noble'
VOLUMES=('mysql-data','object-data','scanner-data')

def run(args, capture=False):
    result=subprocess.run(args,cwd=ROOT,check=True,text=True,stdout=subprocess.PIPE if capture else None)
    return result.stdout if capture else None

def checksum(path):
    digest=hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda:stream.read(1024*1024),b''):digest.update(chunk)
    return digest.hexdigest()

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination',type=pathlib.Path)
    args=parser.parse_args();target=args.destination.resolve()
    if target.exists() and any(target.iterdir()):raise SystemExit('Backup destination must be empty.')
    if not (ROOT/'.env').is_file():raise SystemExit('Missing deployment .env.')
    config=json.loads(run(['docker','compose','config','--format','json'],True))
    volumes={key:config['volumes'][key]['name'] for key in VOLUMES}
    for volume in volumes.values():run(['docker','volume','inspect',volume],True)
    run(['docker','image','inspect',ARCHIVER],True)
    services=run(['docker','compose','ps','--status','running','--services'],True).split()
    services=sorted(set(services))
    target.mkdir(parents=True,exist_ok=True)
    shutil.copyfile(ROOT/'.env',target/'deployment.env')
    try:(target/'deployment.env').chmod(0o600)
    except OSError:pass
    manifest={'schema':1,'createdAt':datetime.now(timezone.utc).isoformat(),'project':config['name'],'volumes':volumes,'files':{},'images':{}}
    for image in sorted({s['image'] for s in config['services'].values() if not s.get('profiles')}):
        manifest['images'][image]=json.loads(run(['docker','image','inspect',image],True))[0]['Id']
    try:
        if services:run(['docker','compose','stop','--timeout','45',*services])
        for key,volume in volumes.items():
            filename=key+'.tgz'
            run(['docker','run','--rm','--network','none','--entrypoint','tar',
                 '--mount',f'type=volume,src={volume},dst=/source,readonly',
                 '--mount',f'type=bind,src={target},dst=/backup',ARCHIVER,
                 '-C','/source','--exclude=mysql.sock','--exclude=mysql.sock.lock','-czf','/backup/'+filename,'.'])
            manifest['files'][filename]=checksum(target/filename)
        manifest['files']['deployment.env']=checksum(target/'deployment.env')
        (target/'manifest.json').write_text(json.dumps(manifest,indent=2),encoding='utf-8')
        print('Backup complete:',target)
    finally:
        if services:run(['docker','compose','start',*services])

if __name__=='__main__':main()
