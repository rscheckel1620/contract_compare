"""Export installed/packaged dependency metadata and bundled legal notices without network calls."""
import argparse
import hashlib
import importlib.metadata
import io
import json
import pathlib
import re
import xml.etree.ElementTree as ET
import zipfile


def safe(value):
    return re.sub(r'[^A-Za-z0-9._-]', '_', value)


def legal_name(name):
    base=pathlib.PurePosixPath(name).name.lower()
    return base.startswith(('license','licence','notice','copying','copyright')) and not base.endswith(('.class','.py','.pyc','.js','.ts','.map'))


def save_notice(output, package, name, data):
    target=output/'notices'/safe(package)/safe(name)
    target.parent.mkdir(parents=True,exist_ok=True); target.write_bytes(data)
    return str(target.relative_to(output)).replace('\\','/')


def java(source, output):
    packages=[]
    with zipfile.ZipFile(source) as app:
        for name in sorted(app.namelist()):
            if not name.startswith('BOOT-INF/lib/') or not name.endswith('.jar'):continue
            data=app.read(name); package=pathlib.PurePosixPath(name).name
            record=dict(archive=package,sha256=hashlib.sha256(data).hexdigest(),notices=[],declaredLicenses=[])
            with zipfile.ZipFile(io.BytesIO(data)) as jar:
                for entry in jar.namelist():
                    if entry.endswith('/'):continue
                    if legal_name(entry):record['notices'].append(save_notice(output,package,entry,jar.read(entry)))
                    if entry.startswith('META-INF/maven/') and entry.endswith('/pom.properties'):
                        props=dict(line.split('=',1) for line in jar.read(entry).decode(errors='replace').splitlines() if '=' in line and not line.startswith('#'))
                        record.setdefault('coordinates',[]).append(props)
                    if entry.startswith('META-INF/maven/') and entry.endswith('/pom.xml'):
                        try:
                            root=ET.fromstring(jar.read(entry)); ns={'m':'http://maven.apache.org/POM/4.0.0'}
                            record['declaredLicenses'].extend({'name':x.findtext('m:name',namespaces=ns),'url':x.findtext('m:url',namespaces=ns)} for x in root.findall('m:licenses/m:license',ns))
                        except ET.ParseError:pass
            if not record['declaredLicenses']:
                candidates=list(pathlib.Path('/scan/poms').rglob(package[:-4]+'.pom'))
                if len(candidates)==1:
                    current=candidates[0]; seen=set()
                    while current.is_file() and current not in seen:
                        seen.add(current); root=ET.parse(current).getroot(); ns={'m':'http://maven.apache.org/POM/4.0.0'}
                        found=[{'name':x.findtext('m:name',namespaces=ns),'url':x.findtext('m:url',namespaces=ns)} for x in root.findall('m:licenses/m:license',ns)]
                        if found:
                            record['declaredLicenses']=found
                            record['licensePom']=save_notice(output,package,current.name,current.read_bytes())
                            break
                        parent=root.find('m:parent',ns)
                        if parent is None:break
                        group=parent.findtext('m:groupId',namespaces=ns); artifact=parent.findtext('m:artifactId',namespaces=ns); version=parent.findtext('m:version',namespaces=ns)
                        current=pathlib.Path('/scan/poms')/group.replace('.','/')/artifact/version/(artifact+'-'+version+'.pom')
            record['metadataReviewRequired']=not bool(record['declaredLicenses'] or record['notices'])
            if any('Broadcom Foundation' in (item.get('name') or '') for item in record['declaredLicenses']):
                record['metadataReviewRequired']=True
                record['reviewReason']='POM license label differs from the bundled Apache-2.0 LICENSE; retain both and resolve the upstream metadata discrepancy before public release.'
            packages.append(record)
    return packages


def python(output):
    packages=[]
    for distribution in sorted(importlib.metadata.distributions(),key=lambda d:d.metadata['Name'].lower()):
        meta=distribution.metadata; label=meta['Name']+'-'+distribution.version
        record=dict(name=meta['Name'],version=distribution.version,declaredLicense=meta.get('License-Expression') or meta.get('License'),classifiers=meta.get_all('Classifier',[]),projectUrls=meta.get_all('Project-URL',[]),notices=[])
        for file in distribution.files or []:
            if legal_name(str(file)):
                path=distribution.locate_file(file)
                if path.is_file():record['notices'].append(save_notice(output,label,str(file),path.read_bytes()))
        record['metadataReviewRequired']=not bool(record['declaredLicense'] or record['notices'])
        packages.append(record)
    return packages


def npm(source, output):
    lock=json.loads((source/'package-lock.json').read_text(encoding='utf-8')); packages=[]
    for location, data in sorted(lock['packages'].items()):
        if not location:continue
        name=location.rsplit('node_modules/',1)[-1]; record=dict(name=name,version=data['version'],development=bool(data.get('dev')),optional=bool(data.get('optional')),declaredLicense=data.get('license'),integrity=data.get('integrity'),notices=[])
        directory=source/location
        if directory.is_dir():
            for path in directory.iterdir():
                if path.is_file() and legal_name(path.name):record['notices'].append(save_notice(output,name+'-'+data['version'],path.name,path.read_bytes()))
        record['metadataReviewRequired']=not bool(record['declaredLicense'] or record['notices'])
        packages.append(record)
    return packages


def main():
    parser=argparse.ArgumentParser(description=__doc__); parser.add_argument('kind',choices=['java','python','npm']);parser.add_argument('--source',type=pathlib.Path);parser.add_argument('--output',type=pathlib.Path,required=True);args=parser.parse_args()
    args.output.mkdir(parents=True,exist_ok=True)
    packages=java(args.source,args.output) if args.kind=='java' else python(args.output) if args.kind=='python' else npm(args.source,args.output)
    result=dict(ecosystem=args.kind,scope='packaged Java runtime' if args.kind=='java' else 'installed Python environment' if args.kind=='python' else 'complete npm lockfile including development and platform optional dependencies',automatedMetadataOnly=True,packages=packages)
    (args.output/'inventory.json').write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
    print(json.dumps(dict(ecosystem=args.kind,packages=len(packages),metadataReviewRequired=sum(p['metadataReviewRequired'] for p in packages),notices=sum(len(p['notices']) for p in packages))))


if __name__=='__main__':main()
