"""Assemble an offline candidate from licensed local model files. Never deploy."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = 'com.awspaas.user.apps.tools.mcpserver'
MODELS = json.loads((ROOT / 'config/models.json').read_text(encoding='utf8'))


def check_path(name):
    path = PurePosixPath(name)
    if not name or path.is_absolute() or '..' in path.parts or '\\' in name or ':' in name:
        raise ValueError('Unsafe archive path')


def verify_jar(data, target):
    with ZipFile(io.BytesIO(data)) as jar:
        if f'BPM-Target: {target}' not in jar.read('META-INF/MANIFEST.MF').decode().splitlines():
            raise ValueError('Wrong JAR target')
        prefix = APP.replace('.', '/') + '/'
        if prefix + 'controller/McpController.class' not in jar.namelist():
            raise ValueError('Missing controller')
        for name in jar.namelist():
            check_path(name)
            if name.endswith('.jar'):
                raise ValueError('Nested JAR')
            if name.endswith('.class'):
                head = jar.read(name)[:8]
                if (not name.startswith(prefix) or head[:4] != b'\xca\xfe\xba\xbe' or
                        int.from_bytes(head[6:], 'big') != (52 if target == 'aws63' else 61)):
                    raise ValueError('Unexpected class ' + name)


def assemble(target, source):
    source = source.resolve(strict=True)
    spec = MODELS[target]
    files = {}

    def add(name, marker=''):
        check_path(name)
        path = (source / name).resolve(strict=True)
        if not path.is_relative_to(source) or name in files:
            raise ValueError(name)
        data = path.read_bytes()
        if not data or marker.encode() not in data:
            raise ValueError('Unexpected model ' + name)
        files[name] = data

    for key, uid in spec['bo'].items():
        add(f'repository/bo/_{uid}/{uid}.xml', 'BO_EU_MCP_' + key)
    for group in ('form', 'dw'):
        for uid in spec[group]:
            add(f'repository/{group}/_{uid}/{uid}.xml', uid)
    for uid in spec['process']:
        for ext in ('.bpmn', '.draw', '_small.png'):
            name = f'repository/process/{uid}/{uid}{ext}'
            if ext != '_small.png' or (source / name).is_file():
                add(name, uid if ext == '.bpmn' else '')
    for title in spec['templates']:
        add(f'template/form/MCP服务配置-{title}.htm')
    v, dep, handler = ('6.3', '_bpm.portal', 'none') if target == 'aws63' else ('7.0', '_platform.infra', 'warning')
    files['manifest.xml'] = f'''<?xml version="1.0" encoding="UTF-8"?>
<app xmlns="http://www.actionsoft.com.cn/app">
  <name>MCP服务管理</name><version>1.0</version><buildNo>{4 if target == 'aws7' else 3}</buildNo>
  <developer id="00000000000000000000000000000000" tablePrefix="EU" url="http://www.awspaas.com">AWSPaaS-EndUser</developer>
  <categoryVisible>true</categoryVisible><description>MCP candidate {target}</description><details/>
  <installListener/><pluginListener/><startListener/><stopListener/><upgradeListener/><uninstallListener/>
  <reloadable>true</reloadable><requires><require appId="com.actionsoft.apps.dict" notActiveHandler="{handler}" res="false"/></requires>
  <properties/><allowStartup>true</allowStartup><allowUpgradeByStore>false</allowUpgradeByStore>
  <depend versions="{v}" env="">{dep}</depend><modelAdministrator/>{"<installDate/>" if target == "aws7" else ""}<icon code="&amp;#xe64f;" color="#009688"/>
</app>'''.encode()
    for name, data in files.items():
        if name.endswith(('.xml', '.bpmn')):
            ET.fromstring(data)
    jar = (ROOT / 'java' / target / 'build/libs' / (APP + '.jar')).read_bytes()
    verify_jar(jar, target)
    files[f'lib/{APP}.jar'] = jar
    folder = ROOT / 'dist' / target
    if target == 'aws7':
        folder = folder / '1.0.4'
    out = folder / (APP + '.app')
    out.parent.mkdir(parents=True, exist_ok=True)
    data = io.BytesIO()
    with ZipFile(data, 'w') as archive:
        for name in sorted(files):
            archive.writestr(ZipInfo(name), files[name], compress_type=ZIP_DEFLATED)
    with ZipFile(data) as archive:
        if archive.testzip() or set(archive.namelist()) != files.keys():
            raise ValueError('Archive validation failed')
    out.write_bytes(data.getvalue())
    digest = hashlib.sha256(data.getvalue()).hexdigest()
    out.with_suffix('.app.sha256').write_text(f'{digest}  {out.name}\n', encoding='ascii')
    print(target, len(files), 'files', digest)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('target', choices=MODELS)
    parser.add_argument('--source', type=Path, help='Local reviewed model base directory')
    args = parser.parse_args()
    home = os.getenv(args.target.upper() + '_HOME')
    if not home and not args.source:
        parser.error('Provide --source or set ' + args.target.upper() + '_HOME')
    assemble(args.target, args.source or Path(home) / 'apps/install' / APP)
