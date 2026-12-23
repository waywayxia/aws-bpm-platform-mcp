"""AWS 7 diagnostic release check. Only --publish may change the diagnostic definitions."""
import argparse
import asyncio
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'src'))
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.profiles import remote_admin, local_maintenance, DIAGNOSTIC_SEED_CMD as CMD

ACTION = 'diagnostic.transaction.snapshot'
EXISTING = {'diagnostic.log.files', 'diagnostic.log.tail', 'diagnostic.thread.snapshot', 'diagnostic.process.snapshot'}


async def verify(client, publish=False):
    async def catalog():
        tools = (await client.fetch_capabilities()).capabilities
        return {t.action_code: t for t in tools}

    before = await catalog()
    tools = before
    if ACTION not in before:
        if not publish:
            return {'status': 'TOOL_NOT_PUBLISHED', 'count': len(before)}
        if not EXISTING.issubset(before):
            return {'status': 'UNEXPECTED_BASELINE'}
        # Fixed, single attempt with an independently provided administrator session.
        result = await client._request_cmd(CMD, {'confirm': 'SEED_DIAGNOSTIC_TOOLS'})
        tools = await catalog()
        if (result.get('created') != [ACTION] or result.get('createdRelease') is not False
                or not result.get('resealedChecksum') or set(tools) != set(before) | {ACTION}
                or any(tools[k] != v for k, v in before.items())):
            return {'status': 'REVIEW_RELEASE', 'count': len(tools)}
    tool = tools[ACTION]
    if not tool.read_only or tool.destructive or tool.tool_name != 'diagnostic_transaction_snapshot':
        return {'status': 'UNEXPECTED_TOOL'}
    data = await client.execute(action_code=ACTION, version=tool.version, arguments={})
    rows = data['transactions']
    if (data['source'] != 'LocalTxManager' or not data['jvmId'] or not isinstance(rows, list)
            or not 0 <= data['matched'] == data['tracked'] <= data['capacity'] == 256
            or len(rows) != min(data['matched'], 20) or data['truncated'] != (data['matched'] > 20)
            or data['skippedUpdates'] < 0):
        return {'status': 'INVALID_SNAPSHOT'}
    return {'status': 'SNAPSHOT_READ', 'count': len(tools), 'tracked': data['tracked'],
            'skippedUpdates': data['skippedUpdates']}


async def main(publish, remote=None):
    try:
        client = (local_maintenance(write_cmd=CMD if publish else None) if remote is None else
                  remote_admin(remote, profile='maintenance'))
    except ValueError:
        return {'status': 'ADMIN_CONFIG_UNAVAILABLE'}
    try:
        return await verify(client, publish)
    except AwsGatewayError as error:
        code = error.error_code
        return {'status': code if code in {'KEYCHAIN_NOT_CONFIGURED','KEYCHAIN_UNAVAILABLE','ADMIN_AUTH_FAILED','FORBIDDEN','TX_OBSERVATION_UNAVAILABLE','CHECKSUM_MISMATCH'} else 'REQUEST_FAILED'}
    except (KeyError, TypeError, ValueError, AttributeError):
        return {'status': 'UNEXPECTED_RESPONSE'}
    finally:
        await client.close()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--remote', metavar='NAME')
    parser.add_argument('--publish', action='store_true', help='If missing, seed the five diagnostics and verify catalog')
    args = parser.parse_args()
    if args.remote is not None and args.publish:
        parser.error('Use sync_7_tools.py for selected remote changes')
    report = asyncio.run(main(args.publish, args.remote))
    print(json.dumps(report))
    sys.exit(0 if report['status'] == 'SNAPSHOT_READ' else 1)
