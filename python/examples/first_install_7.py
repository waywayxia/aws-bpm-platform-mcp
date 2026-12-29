"""Interactive macOS installer for one local 7.1GA instance and the reviewed RC package."""
import asyncio
import getpass
import hashlib
import io
import json
import logging
import os
from pathlib import Path
import re
import subprocess
import sys
import warnings
from zipfile import ZipFile

import httpx

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'python/src'))
from aws_dynamic_mcp.admin_keychain import AdminItem, LOCAL
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.console_login import sign_in
from aws_dynamic_mcp.models import CapabilitySnapshot

APP = 'com.awspaas.user.apps.tools.mcpserver'
FILE = APP + '.app'
PACKAGES = {
    '3': (ROOT / 'dist/aws7' / FILE, 'b3e8297302407aac49bb2925e8100fda2afe66fe3c5ecf41e5c478eab2617755', 'aws7-1.0.3.json', 44),
    '4': (ROOT / 'dist/aws7/1.0.4' / FILE, '823cd4723227d035a47aafc13dc41d53df82f6a3073e7e6eb4661da38600b2a9', 'aws7.json', 50),
    '5': (ROOT / 'dist/aws7/1.0.5' / FILE, 'a94c5677821f766f3a627c52f2986d18f9ce91a98dca1a15b62d06202d4c609c', 'aws7.json', 50),
}
BUILD = '5'
PACKAGE, DIGEST, CONTRACT, COUNT = PACKAGES[BUILD]
AMC = 'CONSOLE_ADMIN_AMC_APPLICATION_'
LIST = AMC + 'OPERATION_APP_LIST'
INSTALL = AMC + 'INSTALL_APP_NEW'
ENV = APP + '_environment'
TOOLS = APP + '_capabilities'
SEED = APP + '_seed_modeling_tools'
REPORT = ROOT / 'dist/aws7/installer-status.json'


class Stop(Exception):
    """Display fixed local messages only."""


def require(ok, message):
    if not ok:
        raise Stop(message)


def prompt(label, default):
    """A selected, replaceable default for non-secret prompts only."""
    if not sys.stdin.isatty() or not sys.stdout.isatty() or os.getenv('TERM') == 'dumb':
        value = input(f'{label} [回车采用 {default}] > ')
        return default if value == '' else value.strip()
    import termios
    import tty
    fd = sys.stdin.fileno()
    previous = termios.tcgetattr(fd)
    value = default
    selected = True
    try:
        tty.setcbreak(fd)
        print(label + ' > ', end='', flush=True)
        while True:
            display = f'\033[7m{value}\033[0m' if selected else value
            print(display, end='', flush=True)
            key = sys.stdin.read(1)
            if not key or key in ('\x03', '\x04', '\x1b'):
                raise KeyboardInterrupt
            if key in ('\n', '\r'):
                return value.strip()
            # Move back over the rendered value. Defaults and confirmation words are ASCII.
            width = sum(2 if ord(c) > 127 else 1 for c in value)
            if width:
                print(f'\033[{width}D\033[K', end='')
            if key in ('\x7f', '\b', '\x15'):
                value = '' if selected or key == '\x15' else value[:-1]
            elif key.isprintable():
                value = key if selected else value + key
            else:
                continue
            selected = False
    finally:
        termios.tcsetattr(fd, termios.TCSADRAIN, previous)
        print()


def status(code):
    print(code, flush=True)
    REPORT.parent.mkdir(parents=True, exist_ok=True)
    tmp = REPORT.with_suffix(f'.{os.getpid()}.tmp')
    with tmp.open('x', encoding='utf8') as out:
        json.dump({'stage': code, 'package': DIGEST}, out, ensure_ascii=False)
    tmp.replace(REPORT)


def target():
    def query(*args):
        return subprocess.check_output(['/usr/sbin/lsof', '-nP', *args], timeout=8,
                                       stderr=subprocess.DEVNULL, text=True).splitlines()
    pids = set(query('-iTCP:8088', '-sTCP:LISTEN', '-t'))
    require(len(pids) == 1, '无法唯一确定 8088 监听进程')
    pid = pids.pop()
    cwd = [Path(v[1:]).resolve() for v in query('-a', '-p', pid, '-d', 'cwd', '-Fn') if v.startswith('n')]
    require(len(cwd) == 1 and cwd[0].name == 'bin', '实例目录不明确')
    home = cwd[0].parent
    core = cwd[0] / 'lib/aws-infrastructure-core-7.1.GA.jar'
    require('n' + str(core) in query('-p', pid, '-Fn') and core.is_file(), '未确认运行的 7.1GA 核心库')
    for name in ('install', 'upload'):
        folder = home / 'apps' / name
        require(folder.is_dir() and folder.resolve() == folder, '平台应用目录异常')
    return home, pid, home.stat().st_ino


def item_for(instance):
    home, _, inode = instance
    key = hashlib.sha256(f'{home}:{inode}'.encode()).hexdigest()[:20]
    return AdminItem('INSTALL7_' + key, LOCAL)


def select_build(home):
    # One interactive process serves exactly one local instance. Never replace an installed build.
    from xml.etree import ElementTree as ET
    global BUILD, PACKAGE, DIGEST, CONTRACT, COUNT
    folder = home / 'apps/install' / APP
    build = '5'
    if os.path.lexists(folder):
        require(not folder.is_symlink() and (folder / 'manifest.xml').is_file(), '无法确定已安装版本')
        build = ET.parse(folder / 'manifest.xml').findtext('{*}buildNo')
    require(build in PACKAGES, '现有构建不在本向导的校验清单中')
    BUILD = build
    PACKAGE, DIGEST, CONTRACT, COUNT = PACKAGES[build]


def package():
    data = PACKAGE.read_bytes()
    require(hashlib.sha256(data).hexdigest() == DIGEST, f'安装包与审核的 1.0.{BUILD} 摘要不同')
    return data


def verify_files(home, data):
    folder = home / 'apps/install' / APP
    with ZipFile(io.BytesIO(data)) as z:
        for name in z.namelist():
            if name == 'manifest.xml':
                continue
            path = folder / name
            require(path.resolve() == path and path.read_bytes() == z.read(name), '安装文件不匹配，停止初始化')
    from xml.etree import ElementTree as ET
    manifest = ET.parse(folder / 'manifest.xml')
    require(manifest.findtext('{*}version') == '1.0' and manifest.findtext('{*}buildNo') == BUILD, '应用版本不匹配')


def verify_catalog(data):
    tools = CapabilitySnapshot.from_payload(data).capabilities
    actual = {t.tool_name: dict(action=t.action_code, readOnly=t.read_only,
                                required=t.input_schema.get('required', [])) for t in tools}
    expected = json.loads((ROOT / 'contracts' / CONTRACT).read_text(encoding='utf8'))
    require(len(actual) == COUNT and actual == expected, '工具契约不符，保留现状，不自动覆盖')


def install_ack(body):
    # ApplicationInstallWeb.installApp uses toDataString(), not the usual envelope.
    message = '安装请求未获明确确认，请先核对应用管理和日志，勿重复提交'
    require(isinstance(body, dict) and body.get('result', 'ok') == 'ok'
            and body.get('success', True) is not False and not body.get('errorCode'), message)
    data = body.get('data', body)
    require(isinstance(data, dict) and not data.get('error') and not data.get('errorCode')
            and data.get('result', 'ok') == 'ok' and data.get('success', True) is not False, message)
    info = data.get('info')
    if isinstance(info, dict):
        if not info:
            return data
        require(len(info) == 1 and next(iter(info)) in (APP, FILE), message)
        info = next(iter(info.values()))
    require(isinstance(info, str) and info.lower() in ('', 'ok'), message)
    return data


class Installer:
    def __init__(self, instance, client):
        self.instance, self.client = instance, client
        self.home = instance[0]
        self.installed = self.home / 'apps/install' / APP
        self.staged = self.home / 'apps/upload' / FILE
        self.session = None

    def guard(self):
        require(target() == self.instance, '运行实例已变化，请重新启动向导')

    async def cmd(self, name):
        params = {LIST: {'type': '0'}, INSTALL: {'appId': APP}, ENV: {}, TOOLS: {},
                  SEED: {'confirm': 'SEED_MODELING_TOOLS'}}[name]
        self.guard()
        result = await self.client.post('/r/jd', data={'sid': self.session, 'cmd': name, **params})
        result.raise_for_status()
        body = result.json()
        if name == INSTALL:
            return install_ack(body)
        if name == TOOLS and body.get('result') == 'error' and body.get('errorCode') == 'NO_PUBLISHED_RELEASE':
            return None
        stage = {LIST: '读取待安装列表', ENV: '管理员环境检查', TOOLS: '读取发布版', SEED: '首次发布'}[name]
        require(body.get('result') == 'ok' and body.get('success') is not False,
                stage + '未通过，请核对权限和平台日志')
        value = body.get('data')
        require(isinstance(value, dict), '平台响应结构不符合预期')
        return value

    async def pending(self):
        rows = (await self.cmd(LIST)).get('list')
        require(isinstance(rows, list) and all(isinstance(r, dict) and r.get('appId') for r in rows),
                '未能验证原生安装列表')
        return any(r['appId'] == APP for r in rows)

    async def install(self, data):
        require(not os.path.lexists(self.installed), '同 ID 应用已存在，不升级或覆盖')
        present = await self.pending()
        if not os.path.lexists(self.staged) and not present:
            status(f'正在上传 MCP 1.0.{BUILD}…')
            self.guard()
            response = await self.client.post('/r/uf', params={'sid': self.session, 'appId': '_platform.infra',
                'groupValue': 'amc', 'fileValue': 'installApp', 'repositoryName': '!appresource', 'extParam': ''},
                files={'file': (FILE, data, 'application/octet-stream')})
            response.raise_for_status()
            require(response.json()['data']['result'] == 'ok', '上传未确认，请先查待安装列表')
        require(await self.pending() and not self.staged.is_symlink() and self.staged.is_file()
                and self.staged.read_bytes() == data and not os.path.lexists(self.installed),
                '待安装介质不符或应用已存在，不执行安装')
        status('正在提交安装请求…')
        try:
            await self.cmd(INSTALL)
        except (httpx.HTTPError, ValueError, Stop):
            status('安装响应未确认，正在只读核对实际部署结果，不重发安装请求')
        else:
            status('安装请求已受理，正在核对文件和启动状态…')
        for _ in range(40):
            await asyncio.sleep(1.5)
            if (self.installed / 'manifest.xml').is_file():
                try:
                    await self.environment()
                except (Stop, httpx.HTTPError, ValueError):
                    continue
                verify_files(self.home, data)
                status(f'MCP 1.0.{BUILD} 安装成功，文件和管理员接口核验通过')
                return
        raise Stop('安装启动结果待核对，禁止自动重装')

    async def environment(self):
        data = await self.cmd(ENV)
        require(data.get('appPath') and (self.home / 'bin' / data['appPath']).resolve() == self.installed,
                '管理接口返回的应用路径与目标实例不符')

    async def initialize(self, fresh, resume=False):
        await self.environment()
        catalog = await self.cmd(TOOLS)
        if catalog is None:
            status('管理员检查通过，当前无已发布工具集')
            if not fresh and not resume:
                status('应用已安装并运行，工具集未发布。可用“7平台继续初始化.command”单独处理')
                return
            if prompt(f'确认没有需保留的配置，回车首次发布 {COUNT} 项，0 跳过', 'SEED') != 'SEED':
                return
            require(await self.cmd(TOOLS) is None, '发布状态已变化，取消初始化')
            status('正在首次发布工具集…')
            await self.cmd(SEED)
            catalog = await self.cmd(TOOLS)
        verify_catalog(catalog)
        status(f'验收通过，{COUNT} 项工具契约一致')

    async def run(self, resume=False):
        data = package()
        item = item_for(self.instance)
        print('本机 7.1GA', LOCAL, '\n实例目录', self.home, '\n钥匙串分组', item.name,
              '\n目标', APP, f'1.0.{BUILD}\nSHA-256', DIGEST)
        fresh = not os.path.lexists(self.installed)
        if resume:
            require(not fresh, '没有已安装的 MCP，继续初始化入口不会安装应用')
            verify_files(self.home, data)
            print('仅继续首次初始化，不安装或升级。已有发布版时只读核验。')
        else:
            print('未发现应用目录' if fresh else '已存在同名应用，只读检查，不覆盖')
        print('1 单次登录    2 登录后可选保存到本实例钥匙串    3 使用本实例钥匙串    0 退出')
        registered = item.registered()
        default = '3' if registered else ('2' if registered is False else '1')
        choice = prompt('核对目录，回车采用选中值，直接输入可替换', default)
        if choice not in ('1', '2', '3'):
            return
        if choice == '3':
            self.guard()
            self.session = await item.sign_in()
        else:
            user = prompt('本实例管理员账号，0 退出', 'admin')
            if user in ('', '0'):
                return
            with warnings.catch_warnings():
                warnings.simplefilter('error', getpass.GetPassWarning)
                password = getpass.getpass('控制台口令（不回显）> ')
            require(user and password, '输入不完整')
            self.guard()
            self.session = await sign_in(LOCAL, user, password)
        await self.pending()
        status('原生登录和安装列表读取通过')
        if choice == '2':
            print('保存后，同一 Python 解释器运行的其他程序也可能获得该项读取权限。')
            if prompt('回车保存或更新此实例的钥匙串登录，0 不保存', 'SAVE') == 'SAVE':
                self.guard()
                item.save(user, password)
                print('已保存到本实例专用钥匙串项')
        if choice != '3':
            del password
        if fresh:
            if prompt(f'回车上传并安装本机 MCP 1.0.{BUILD}，0 退出', 'INSTALL') != 'INSTALL':
                return
            await self.install(data)
        else:
            verify_files(self.home, data)
        await self.initialize(fresh, resume)


async def main():
    require(sys.platform == 'darwin' and sys.stdin.isatty() and sys.stdout.isatty(), '请在本机独立终端运行')
    instance = target()
    select_build(instance[0])
    status('正在核对本机实例和安装包')
    async with httpx.AsyncClient(base_url=LOCAL, trust_env=False, follow_redirects=False, timeout=90) as client:
        require(sys.argv[1:] in ([], ['--resume']), '不支持的启动选项')
        await Installer(instance, client).run(resume=bool(sys.argv[1:]))


if __name__ == '__main__':
    logging.disable(logging.CRITICAL)
    try:
        asyncio.run(main())
    except Stop as exc:
        status(str(exc))
    except (EOFError, KeyboardInterrupt):
        status('已中断，请先核对操作结果')
    except AwsGatewayError as exc:
        status('请核对钥匙串登记' if str(exc.error_code).startswith('KEYCHAIN_') else '登录未通过，请通过原生控制台确认认证要求')
    except Exception:
        status('操作结果未确认，请核对安装包、平台状态和日志，不要重复提交')
    finally:
        if sys.stdin.isatty():
            try:
                input('按回车关闭窗口 > ')
            except (EOFError, KeyboardInterrupt):
                pass
