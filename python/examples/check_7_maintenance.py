"""Read-only AWS 7 admin preflight. No publishing, app reload, tool execution or SID output."""
import argparse
import asyncio
import json
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'src'))
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.profiles import remote_admin, local_maintenance, DEFINITIONS_CMD


async def check(client):
    # This CMD checks isSystemAdministrator. Tool discovery alone cannot verify that privilege.
    plan = await client._request_cmd(DEFINITIONS_CMD, {'action': 'sync_preview'})
    if (not isinstance(plan, dict) or not plan.get('previewId') or not isinstance(plan.get('changed'), dict)
            or not all(isinstance(plan.get(k), list) for k in ('added','disabled','onlyPublished'))):
        return {'status': 'INVALID_PREVIEW'}
    tools = {t.action_code:t for t in (await client.fetch_capabilities()).capabilities}
    if len(tools) != plan.get('activeCount'):
        return {'status': 'CATALOG_CHANGED'}
    status = {}
    for code in ('diagnostic.transaction.snapshot', 'app.plugin_listener.get', 'app.plugin_listener.set'):
        if code in tools:
            if code in plan['disabled'] or code in plan['added']:
                return {'status': 'CATALOG_CHANGED'}
            status[code] = 'PUBLISHED'
        elif code in plan['disabled']:
            status[code] = 'DISABLED'
        else:
            status[code] = 'NOT_PUBLISHED' if code in plan['added'] else 'NOT_IN_CATALOG'
    return {'status': 'ADMIN_PREVIEW_VERIFIED', 'activeCount': len(tools), 'tools': status}


async def main(remote=None):
    try:
        client = local_maintenance(timeout=30) if remote is None else remote_admin(remote, profile='maintenance', timeout=30)
    except ValueError:
        return {'status': 'ADMIN_CONFIG_UNAVAILABLE'}
    try:
        return await check(client)
    except AwsGatewayError as error:
        if error.error_code in {'KEYCHAIN_NOT_CONFIGURED','KEYCHAIN_UNAVAILABLE','ADMIN_AUTH_FAILED','FORBIDDEN','INVALID_ARGUMENT','NO_PUBLISHED_RELEASE',
                                'MULTIPLE_PUBLISHED_RELEASES','CHECKSUM_MISMATCH','SYNC_CONFLICT','SYNC_STALE'}:
            return {'status': error.error_code}
        if error.status_code == 403 or error.error_code == '403':
            return {'status': 'FORBIDDEN'}
        if error.status_code == 401 or error.error_code in {'401','SESSION_EXPIRED','INVALID_SESSION','SESSION_INVALID','SESSION_TIMEOUT','UNAUTHENTICATED'}:
            return {'status': 'ADMIN_SESSION_INVALID'}
        return {'status': 'ADMIN_PREVIEW_FAILED'}
    except (TypeError, ValueError, KeyError):
        return {'status': 'INVALID_RESPONSE'}
    finally:
        await client.close()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--remote', metavar='NAME')
    args = parser.parse_args()
    report = asyncio.run(main(args.remote))
    if args.remote and report['status'] == 'ADMIN_PREVIEW_VERIFIED':
        report['target'] = args.remote
    print(json.dumps(report, ensure_ascii=False))
    sys.exit(0 if report['status'] == 'ADMIN_PREVIEW_VERIFIED' else 1)
