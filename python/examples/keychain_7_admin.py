"""Enroll or remove one AWS 7 administrator login, or open the local maintenance menu."""
import argparse
import asyncio
import getpass
import os
import sys
import warnings
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'src'))
from aws_dynamic_mcp.admin_keychain import AdminItem, LOCAL
from aws_dynamic_mcp.aws_gateway import AwsGatewayError, GatewaySettings
from aws_dynamic_mcp.profiles import ConsoleAdminGateway, remote_origin, keychain_client
from check_7_maintenance import check
from maintenance_menu import menu


def excluded():
    return {v.strip() for k,v in os.environ.items() if k=='AWS_MCP_SID' or
            (k.startswith('AWS_MCP_REMOTE_') and k.endswith('_ADMIN_SID'))}


async def enroll(item, user, password, ask):
    client=ConsoleAdminGateway(GatewaySettings(item.origin, timeout_seconds=30),profile='maintenance',
                               username=user, password=password, excluded=excluded())
    try:
        report=await check(client)
        if report['status']!='ADMIN_PREVIEW_VERIFIED':
            return 'PREVIEW_FAILED'
        print('管理员预检通过，当前已发布',report['activeCount'],'项。')
        if ask('输入 SAVE 保存或更新此目标的管理员登录，其他输入取消 > ').strip()!='SAVE':
            return 'CANCELLED'
        item.save(user,password)
        return 'SAVED'
    finally:
        await client.close()


async def run(remote=None):
    if sys.platform!='darwin' or not sys.stdin.isatty() or not sys.stdout.isatty():
        return 'MAC_TERMINAL_REQUIRED'
    origin=LOCAL if remote is None else remote_origin(remote)
    if remote is not None and not origin.startswith('https://'):
        return 'HTTPS_REQUIRED'
    item=AdminItem(remote or 'LOCAL',origin)
    print('AWS 7 管理员钥匙串  ',item.name,origin)
    print('1 保存或更新    2 删除此目标的钥匙串项    0 退出')
    if remote is None:
        print('3 使用已保存的登录打开本机维护菜单')
    action=input('请选择 > ').strip()
    if action=='3' and remote is None:
        return await menu(keychain_client('LOCAL','maintenance',60,excluded()))
    if action=='2':
        if input('输入 DELETE 仅删除上方目标的钥匙串项 > ').strip()!='DELETE':
            return 'CANCELLED'
        item.remove()
        return 'REMOVED'
    if action!='1':
        return 'CANCELLED'
    print('请先核对上方地址。仅在可信设备上保存。共享该 Python 解释器的其他程序也可能获得读取权限。')
    user=input('管理员账号 > ').strip()
    if not user: return 'CANCELLED'
    with warnings.catch_warnings():
        warnings.simplefilter('error',getpass.GetPassWarning)
        password=getpass.getpass('控制台口令（不回显）> ')
    if not password: return 'CANCELLED'
    return await enroll(item,user,password,input)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--remote',metavar='NAME')
    try:
        status=asyncio.run(run(parser.parse_args().remote))
    except (EOFError,KeyboardInterrupt):
        status='CANCELLED'
    except AwsGatewayError as exc:
        status=exc.error_code if exc.error_code in ('KEYCHAIN_NOT_CONFIGURED','KEYCHAIN_UNAVAILABLE',
                    'ADMIN_AUTH_FAILED','FORBIDDEN','CHECKSUM_MISMATCH') else 'REQUEST_FAILED'
    except Exception:
        status='OPERATION_UNCONFIRMED'
    print(status)
    if status=='SAVED':
        print('已保存。下次可直接使用钥匙串维护入口。')
    sys.exit(0 if status in ('SAVED','REMOVED','CLOSED','CANCELLED') else 1)
