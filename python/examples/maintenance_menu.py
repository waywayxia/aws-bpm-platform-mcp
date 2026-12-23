"""Single-process, local-only maintenance menu for AWS 7."""
import asyncio
import json
import select
import sys

from local_7_maintenance import admin_prompt, run
from check_7_maintenance import check
from verify_7_transaction_snapshot import verify
from aws_dynamic_mcp.aws_gateway import AwsGatewayError


def prompt(label):
    print(label, end='', flush=True)
    if not select.select([sys.stdin], [], [], 15 * 60)[0]:
        raise TimeoutError
    line = sys.stdin.readline()
    if not line:
        raise EOFError
    return line.strip()


async def menu(client, ask=prompt):
    try:
        preflight = await check(client)
        client.forget_login()
        if preflight['status'] != 'ADMIN_PREVIEW_VERIFIED':
            return preflight['status']
        print('本机管理员预检通过，已发布', preflight['activeCount'], '项。等待输入超过 15 分钟自动退出。')
        while True:
            choice = ask('\n1 工具状态   2 事务快照摘要   3 选择新增工具   0 退出\n请选择 > ')
            if choice in ('', '0'):
                return 'CLOSED'
            if choice == '1':
                result = await check(client)
            elif choice == '2':
                result = await verify(client, publish=False)
            elif choice == '3':
                result = await run(client, ask)
            else:
                print('请选择 0 至 3。')
                continue
            print(json.dumps(result, ensure_ascii=False, indent=2))
            if result.get('status') in ('APPLY_UNCONFIRMED', 'REVIEW_RELEASE'):
                return 'CHECK_BEFORE_RETRY'
    finally:
        await client.close()


async def main():
    client = admin_prompt()
    return await menu(client) if client else 'CANCELLED'


if __name__ == '__main__':
    try:
        status = asyncio.run(main())
    except TimeoutError:
        status = '等待输入超时，本机维护窗口已结束。'
    except (KeyboardInterrupt, EOFError):
        status = '已退出。如刚提交操作，请先核对结果。'
    except AwsGatewayError as exc:
        if exc.status_code == 401 or exc.error_code in ('401','SESSION_EXPIRED','SESSION_TIMEOUT','INVALID_SESSION','SESSION_INVALID','UNAUTHENTICATED'):
            status = '会话已过期，请重新打开菜单登录。未自动重放操作。'
        elif exc.error_code in ('KEYCHAIN_UNAVAILABLE','KEYCHAIN_NOT_CONFIGURED','ADMIN_AUTH_FAILED', 'FORBIDDEN', 'TX_OBSERVATION_UNAVAILABLE'):
            status = exc.error_code
        else:
            status = '维护请求未确认，请先核对结果。'
    except Exception:
        status = '操作未确认，已退出。请先核对原单或工具清单。'
    print(status)
