"""Interactive local-only administrator preview, selective addition and snapshot check."""
import asyncio
import getpass
import json
import os
import sys
import warnings
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'src'))
from aws_dynamic_mcp.aws_gateway import AwsGatewayError, GatewaySettings
from aws_dynamic_mcp.profiles import ConsoleAdminGateway, DEFINITIONS_CMD, local_maintenance
from sync_7_tools import sync
from verify_7_transaction_snapshot import ACTION, verify

ORIGIN = 'http://127.0.0.1:8088'
OPTIONS = {
    '1': (ACTION, '只读查询活动事务'),
    '2': ('app.plugin_listener.get', '只读查询应用监听器配置'),
    '3': ('app.plugin_listener.set', '允许管理员修改监听器配置，发布本身不修改监听器'),
}


def choose(plan, ask):
    pending = {}
    print('已发布工具数量', int(plan['activeCount']))
    for index, (code, label) in OPTIONS.items():
        if code in plan['disabled']:
            state = '已停用，保留'
        elif code in plan['changed']:
            state = '定义有变化，保留'
        elif code in plan['added']:
            pending[index] = code
            state = '可新增'
        else:
            state = '不在新增清单'
        print(f'{index}. {code}  {label}  [{state}]')
    if not pending:
        return []
    print('现在仅完成了预览，尚未发布。')
    print('可选编号为 ' + ' '.join(pending) + '。多个编号用空格分隔。')
    selection = ask('输入要新增的编号，直接回车只预览并退出 > ').split()
    if len(set(selection)) != len(selection) or not set(selection) <= pending.keys():
        raise ValueError('INVALID_SELECTION')
    return [pending[i] for i in selection]


async def run(client, ask):
    plan = await sync(client)
    before = {t.action_code: t for t in (await client.fetch_capabilities()).capabilities}
    if len(before) != plan['activeCount'] or set(before).intersection(plan['added'] + plan['disabled']):
        return {'status': 'CATALOG_CHANGED'}
    selected = choose(plan, ask)
    report = {'status': 'PREVIEW_ONLY', 'activeCount': len(before)}
    if selected:
        print('本次仅向本机发布', ', '.join(selected))
        if ask('输入 PUBLISH 确认，其他输入取消 > ').strip() != 'PUBLISH':
            return {'status': 'CANCELLED'}
        client._write_cmd = DEFINITIONS_CMD
        try:
            report = await sync(client, selected, plan['previewId'])
        finally:
            client._write_cmd = None
        if report['status'] != 'VERIFIED':
            return report
        try:
            after = {t.action_code: t for t in (await client.fetch_capabilities()).capabilities}
        except (AwsGatewayError, ValueError):
            return {'status': 'REVIEW_RELEASE'}
        if set(after) != set(before) | set(selected) or any(after[k] != v for k,v in before.items()):
            return {'status': 'REVIEW_RELEASE'}
        print('发布清单回读通过，当前工具数量',len(after))
    if ACTION in before or ACTION in selected:
        try:
            report['snapshot'] = await verify(client, publish=False)
        except AwsGatewayError as error:
            status = error.error_code if error.error_code in {'FORBIDDEN','TX_OBSERVATION_UNAVAILABLE'} else 'SNAPSHOT_FAILED'
            report['snapshot'] = {'status':status}
        except (ValueError, TypeError, KeyError, AttributeError):
            report['snapshot'] = {'status':'INVALID_SNAPSHOT'}
    return report


def admin_prompt():
    if not sys.stdin.isatty() or not sys.stdout.isatty():
        raise RuntimeError('INTERACTIVE_TERMINAL_REQUIRED')
    if os.getenv('AWS_MCP_ADMIN_KEYCHAIN'):
        return local_maintenance()
    print('AWS 7 本机管理  ' + ORIGIN + '  仅限已授权的测试账号。输入留空可退出。')
    username = input('本机管理员账号 > ').strip()
    if not username:
        return None
    with warnings.catch_warnings():
        warnings.simplefilter('error', getpass.GetPassWarning)
        password = getpass.getpass('本机控制台口令（不回显）> ')
    if not password:
        return None
    excluded = {v.strip() for k,v in os.environ.items() if k == 'AWS_MCP_SID' or
                (k.startswith('AWS_MCP_REMOTE_') and k.endswith('_ADMIN_SID'))}
    client = ConsoleAdminGateway(GatewaySettings(ORIGIN, timeout_seconds=60), profile='maintenance',
                                 username=username, password=password, excluded=excluded)
    del password
    return client


async def main():
    if not sys.stdin.isatty() or not sys.stdout.isatty():
        return {'status':'INTERACTIVE_TERMINAL_REQUIRED'}
    client = admin_prompt()
    if client is None:
        return {'status':'CANCELLED'}
    try:
        return await run(client, input)
    finally:
        await client.close()


if __name__ == '__main__':
    try:
        result = asyncio.run(main())
    except (EOFError, KeyboardInterrupt):
        result = {'status':'INTERRUPTED_CHECK_CATALOG_BEFORE_RETRY'}
    except (getpass.GetPassWarning, OSError):
        result = {'status':'SECURE_TERMINAL_REQUIRED'}
    except AwsGatewayError as exc:
        result = {'status':exc.error_code if exc.error_code in {'KEYCHAIN_UNAVAILABLE','KEYCHAIN_NOT_CONFIGURED','ADMIN_AUTH_FAILED','FORBIDDEN','CHECKSUM_MISMATCH',
                  'NO_PUBLISHED_RELEASE','MULTIPLE_PUBLISHED_RELEASES'} else 'REQUEST_FAILED'}
    except (KeyError, AttributeError, TypeError, ValueError) as exc:
        result = {'status':'INVALID_SELECTION' if str(exc)=='INVALID_SELECTION' else 'REVIEW_RELEASE'}
    messages = {
        'PREVIEW_ONLY': '仅预览，本次未发布任何工具。',
        'CANCELLED': '已取消，本次未提交发布请求。',
        'INVALID_SELECTION': '编号无效或重复，本次未发布。',
        'VERIFIED': '选定工具已发布，在线清单回读通过。',
        'APPLY_UNCONFIRMED': '发布结果未确认，请先核对在线清单，不要直接重复提交。',
        'REVIEW_RELEASE': '需要核对发布版与在线清单，请勿直接重复提交。',
        'SYNC_STALE': '预览已过期，本次未提交，请重新预览。',
    }
    if result['status'] in messages:
        print(messages[result['status']])
    print(json.dumps(result,ensure_ascii=False,indent=2))
    sys.exit(0 if result['status'] in {'PREVIEW_ONLY','VERIFIED','CANCELLED'} and
             result.get('snapshot',{}).get('status','SNAPSHOT_READ')=='SNAPSHOT_READ' else 1)
