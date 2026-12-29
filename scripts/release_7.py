"""Assemble macOS runtime artifacts from a clean checkout and approved local media."""
import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'python/examples'))
from first_install_7 import PACKAGES, FILE
from upgrade_7 import validate_upgrade


def build(out):
    out.mkdir(parents=True,exist_ok=False)
    names = subprocess.check_output(['git','ls-files','-z'],cwd=ROOT).decode().split('\0')
    files = {ROOT/n for n in names if n and (n.startswith(('python/src/','python/examples/', 'contracts/','docs/','config/','delivery/templates/'))
        or n in ('python/pyproject.toml','python/uv.lock','python/README.md','START.md','README.md','scripts/check_skill.py','scripts/package_app.py',
                 '7平台首次安装.command','7平台继续初始化.command','7平台环境检查.command','7平台业务账号.command','7平台双人登记.command'))}
    for build,(file,checksum,_,_) in PACKAGES.items():
        if hashlib.sha256(file.read_bytes()).hexdigest()!=checksum:
            raise ValueError('Media checksum mismatch')
        if build in ('4','5'):
            validate_upgrade(file.read_bytes(), build)
        if build=='5':
            # GitHub Releases rejects standalone .app uploads. Preserve the native name inside ZIP.
            with ZipFile(out/'aws-bpm-mcpserver-1.0.5.zip','w') as app:
                app.writestr(ZipInfo(FILE), file.read_bytes(), compress_type=ZIP_DEFLATED)
        files.add(file)
    wheel=ROOT/'python/dist/aws_dynamic_mcp-0.1.19-py3-none-any.whl'
    shutil.copyfile(wheel,out/wheel.name)
    files.add(wheel)
    with ZipFile(out/'aws-bpm-platform-mcp-7.1ga-macos-v0.1.19.zip','w') as bundle:
        for path in sorted(files):
            if path.is_symlink() or not path.is_file() or path.suffix not in {'.md','.command','.py','.json','.lock','.toml','.app','.whl','.in'}:
                raise ValueError('Unexpected runtime file')
            entry=ZipInfo('aws-bpm-platform-mcp/'+path.relative_to(ROOT).as_posix())
            entry.create_system=3
            entry.external_attr=(0o100755 if path.suffix=='.command' else 0o100644)<<16
            bundle.writestr(entry,path.read_bytes(),compress_type=ZIP_DEFLATED)
    sums=''.join(f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n' for p in sorted(out.iterdir()))
    (out/'SHA256SUMS').write_text(sums,encoding='ascii')


if __name__=='__main__':
    build(Path(sys.argv[1]).resolve())
