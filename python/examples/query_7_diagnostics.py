#!/usr/bin/env python3
"""Call the AWS 7 administrator-only diagnostics MCP tools. SID is hidden or read from environment."""
import argparse
import asyncio
import getpass
import json
import os
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'src'))
from aws_dynamic_mcp.aws_gateway import AwsGatewayClient, GatewaySettings
from aws_dynamic_mcp.profiles import remote_admin, local_maintenance


async def query(base_url, sid, kind, arguments, remote=None):
    if remote is not None:
        if sid is not None or base_url is not None:
            raise ValueError('Named target does not accept session or URL overrides')
        client = remote_admin(remote, profile='maintenance', timeout=30)
    elif sid is None:
        if base_url not in ('http://localhost:8088', 'http://127.0.0.1:8088'):
            raise ValueError('Local administrator diagnostics require the local AWS 7 endpoint')
        client = local_maintenance(timeout=30)
    else:
        client = AwsGatewayClient(GatewaySettings(base_url, sid=sid, timeout_seconds=30))
    try:
        actions = {'files': 'diagnostic.log.files', 'tail': 'diagnostic.log.tail', 'threads': 'diagnostic.thread.snapshot',
                   'transactions': 'diagnostic.transaction.snapshot', 'guard-rules': 'diagnostic.txguard.rules',
                   'guard-errors':'diagnostic.txguard.errors'}
        capabilities = await client.fetch_capabilities()
        by = {tool.action_code: tool for tool in capabilities.capabilities}
        action = actions[kind]
        if action not in by:
            raise ValueError('诊断工具未发布')
        if not by[action].read_only or by[action].destructive:
            raise ValueError('诊断工具声明与只读要求不一致')
        result = await client.execute(action_code=action, version=by[action].version, arguments=arguments)
        text = json.dumps(result, ensure_ascii=False, indent=2)
        if client._sid:
            text = text.replace(client._sid, '[REDACTED]')
        return json.loads(text)
    finally:
        await client.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('kind', choices=['files', 'tail', 'threads', 'transactions', 'guard-rules', 'guard-errors'])
    parser.add_argument('--base-url')
    parser.add_argument('--remote', metavar='NAME')
    parser.add_argument('--local-admin', action='store_true', help='本机独立管理员认证，不回退到普通会话')
    parser.add_argument('--file')
    parser.add_argument('--lines', type=int)
    parser.add_argument('--order', choices=['asc', 'desc'])
    parser.add_argument('--keyword')
    parser.add_argument('--context', type=int)
    parser.add_argument('--view', choices=['slow', 'top', 'all'])
    parser.add_argument('--min-age-ms', type=int)
    parser.add_argument('--limit', type=int)
    parser.add_argument('--stack-depth', type=int)
    parser.add_argument('--name-contains')
    parser.add_argument('--thread-id', type=int)
    for key in ('app-code','flow-code','instance-code','error-type','outcome','from-time','to-time'):
        parser.add_argument('--'+key)
    parser.add_argument('--output', type=Path, help='可选，本地诊断文件仅适合受控目录，不代表已去除全部业务敏感数据')
    args = parser.parse_args()
    log = {'file': args.file, 'lines': args.lines, 'order': args.order, 'keyword': args.keyword, 'context': args.context}
    threads = {'view': args.view, 'limit': args.limit, 'stackDepth': args.stack_depth,
               'nameContains': args.name_contains, 'threadId': args.thread_id}
    transactions = {'threadId': args.thread_id, 'limit': args.limit, 'minAgeMs': args.min_age_ms}
    guard = dict(APP_CODE=args.app_code,FLOW_CODE=args.flow_code,INSTANCE_CODE=args.instance_code,
                 ERROR_TYPE=args.error_type,OUTCOME=args.outcome,limit=args.limit,**{'from':args.from_time,'to':args.to_time})
    allowed = {'guard-rules':{}, 'guard-errors':guard, 'files': {}, 'tail': log, 'threads': threads, 'transactions': transactions}[args.kind]
    arguments = {k: v for k, v in {**log, **threads, **transactions, **guard}.items() if v is not None}
    if not arguments.keys() <= allowed.keys():
        parser.error('查询参数不适用于所选诊断工具')
    if args.remote is not None and (args.base_url or args.local_admin):
        parser.error('--remote cannot be combined with --base-url or --local-admin')
    if args.remote is None and not args.base_url:
        args.base_url = 'http://localhost:8088'
    sid = None if args.local_admin or args.remote is not None else (os.environ.get('AWS_MCP_SID') or getpass.getpass('管理员控制台真实SID（不回显）: '))
    result = asyncio.run(query(args.base_url, sid, args.kind, arguments, args.remote))
    text = json.dumps(result, ensure_ascii=False, indent=2) + '\n'
    if args.output:
        fd = os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, 'w') as stream:
            stream.write(text)
    print(text)


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        print(json.dumps({'errorType': type(error).__name__, 'errorCode': getattr(error, 'error_code', None)}), file=sys.stderr)
        raise SystemExit(1)
