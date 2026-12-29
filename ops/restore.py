"""Restore a verified backup into new, isolated Docker volumes; never overwrite existing volumes."""
import argparse
import json
import pathlib
import re
import subprocess
import tarfile
import shutil
from backup import ROOT, ARCHIVER, VOLUMES, checksum, run
from deletions import validate

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('backup',type=pathlib.Path)
    parser.add_argument('--project',required=True)
    parser.add_argument('--port',type=int,default=18130)
    parser.add_argument('--deletions',type=pathlib.Path,required=True,help='Latest deletion inventory, retained independently of the backup')
    args=parser.parse_args();source=args.backup.resolve()
    if not re.fullmatch(r'[a-z][a-z0-9-]{2,48}',args.project):raise SystemExit('Use a new lowercase project name of 3–49 characters.')
    if not 1024<=args.port<=65535:raise SystemExit('Port must be 1024–65535.')
    manifest=json.loads((source/'manifest.json').read_text(encoding='utf-8'))
    if manifest['schema']!=1 or args.project==manifest['project']:raise SystemExit('Restore requires a distinct project name and supported backup schema.')
    ledger=json.loads(args.deletions.read_text(encoding='utf-8'))
    validate(ledger,manifest,args.project)
    target=ROOT/'.local'/'restores'/args.project
    if target.exists():raise SystemExit('Restore working directory already exists; choose a new project name.')
    for filename in [*(key+'.tgz' for key in VOLUMES),'deployment.env']:
        if checksum(source/filename)!=manifest['files'][filename]:raise SystemExit('Backup checksum mismatch: '+filename)
    for key in VOLUMES:
        with tarfile.open(source/(key+'.tgz'),'r:gz') as archive:
            for member in archive:
                path=pathlib.PurePosixPath(member.name)
                if path.is_absolute() or '..' in path.parts or not (member.isfile() or member.isdir()):
                    raise SystemExit('Unsafe archive member; restore stopped.')
    existing=set(run(['docker','volume','ls','--format','{{.Name}}'],True).splitlines())
    names={key:args.project+'_'+key for key in VOLUMES}
    if existing.intersection(names.values()):raise SystemExit('A target volume already exists; nothing was overwritten.')
    run(['docker','image','inspect',ARCHIVER],True)
    run(['docker','image','inspect','contract-compare/maintenance:0.1.0'],True)
    for tag,digest in manifest['images'].items():
        actual=json.loads(run(['docker','image','inspect',tag],True))[0]['Id']
        if actual!=digest:raise SystemExit('Image differs from backup: '+tag+'. Load the recorded image before recovery.')
    target.mkdir(parents=True)
    shutil.copyfile(args.deletions,target/'deletions.json')
    shutil.copyfile(source/'manifest.json',target/'manifest.json')
    settings=(source/'deployment.env').read_text(encoding='utf-8').splitlines()
    replacements={'HTTP_PORT':str(args.port),'PUBLIC_URL':f'http://localhost:{args.port}','COOKIE_SECURE':'false','ALLOW_HTTP_OIDC':'false','API_REPLICAS':'1','WORKER_REPLICAS':'1','OCR_REPLICAS':'1',
                  'RESTORE_DIRECTORY':target.as_posix(),'RESTORE_TARGET_PROJECT':args.project,'RESTORE_DATABASE_ONLY':'true'}
    settings=[line for line in settings if line.partition('=')[0] not in replacements]
    settings.extend(f'{key}={value}' for key,value in replacements.items())
    env=target/'.env';env.write_text('\n'.join(settings)+'\n',encoding='utf-8')
    try:env.chmod(0o600)
    except OSError:pass
    for key,name in names.items():
        run(['docker','volume','create','--label','com.docker.compose.project='+args.project,'--label','com.docker.compose.volume='+key,name],True)
        run(['docker','run','--rm','--network','none','--entrypoint','tar',
             '--mount',f'type=volume,src={name},dst=/restore',
             '--mount',f'type=bind,src={source},dst=/backup,readonly',ARCHIVER,
             '-C','/restore','-xzf','/backup/'+key+'.tgz'])
    compose=['docker','compose','--project-name',args.project,'--env-file',str(env),'-f',str(ROOT/'compose.yaml')]
    # No API, worker or object store is started before deletion replay succeeds.
    run([*compose,'up','-d','--no-build','--pull','never','--wait','mysql'])
    running=set(run([*compose,'ps','--status','running','--services'],True).split())
    if running!={'mysql'}:raise SystemExit('Restore target must contain only the database before replay.')
    run([*compose,'run','--rm','--no-deps','--pull','never','deletion-replay'])
    proof=json.loads((target/'replay-proof.json').read_text(encoding='utf-8'))
    if proof.get('status')!='SUCCEEDED' or proof.get('targetProject')!=args.project or proof.get('ledgerSha256')!=checksum(target/'deletions.json') or proof.get('manifestSha256')!=checksum(target/'manifest.json'):
        raise SystemExit('Deletion replay evidence is missing or inconsistent; application remains stopped.')
    command=[*compose,'up','-d','--no-build','--pull','never','--wait']
    (target/'start-command.json').write_text(json.dumps(command,ensure_ascii=False,indent=2),encoding='utf-8')
    print('Restored isolated volumes and replayed deletion records. Verify configuration before starting; command argument list:',target/'start-command.json')
    print('Local validation URL: http://localhost:'+str(args.port))

if __name__=='__main__':main()
