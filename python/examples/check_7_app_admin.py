"""Read-only preflight for a single AWS 7.1GA application management target."""
import argparse
import asyncio
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'src'))
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.profiles import remote_admin, local_app_admin
from app_lifecycle import APP_ID


async def check(client, target):
    if len(target) > 200 or not APP_ID.fullmatch(target):
        raise ValueError('INVALID_TARGET')
    snapshot = await client.fetch_capabilities()
    tools = {c.action_code: c for c in snapshot.capabilities}
    report = {'appId': target, 'published': sorted(tools), 'readVerified': False}
    for action in ('app.get', 'app.plugin_listener.get'):
        tool = tools.get(action)
        if not tool or not tool.read_only or tool.destructive:
            return dict(report, status='READ_TOOL_UNAVAILABLE', action=action)
        result = await client.execute(action_code=action, version=tool.version, arguments={'appId': target})
        if not isinstance(result, dict) or result.get('appId') != target:
            return dict(report, status='UNCONFIRMED_TARGET')
        if action == 'app.get':
            if result.get('installed') is not True:
                return dict(report, status='NOT_INSTALLED' if result.get('installed') is False else 'UNCONFIRMED_TARGET')
            report['active'] = result.get('active') is True
        else:
            listener = result.get('pluginListener')
            if not isinstance(listener, str):
                return dict(report, status='UNCONFIRMED_CONFIG')
            report['listenerConfigured'] = bool(listener)
            report['contextMatches'] = listener == result.get('contextPluginListener')
    return dict(report, status='READ_VERIFIED', readVerified=True)


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--remote', metavar='NAME')
    parser.add_argument('app_id')
    args = parser.parse_args()
    try:
        client = local_app_admin(timeout=30) if args.remote is None else remote_admin(args.remote, profile='app-admin', timeout=30)
    except ValueError:
        return {'status': 'ADMIN_CONFIG_UNAVAILABLE'}
    try:
        return await check(client, args.app_id)
    except AwsGatewayError as exc:
        code = exc.error_code if exc.error_code in {'KEYCHAIN_NOT_CONFIGURED','KEYCHAIN_UNAVAILABLE','ADMIN_AUTH_FAILED','FORBIDDEN','APP_SCOPE_DENIED','APP_POLICY_INVALID','UNAUTHENTICATED'} else 'ADMIN_READ_FAILED'
        return {'status': code}
    except ValueError:
        return {'status': 'INVALID_TARGET_OR_RESPONSE'}
    finally:
        await client.close()


if __name__ == '__main__':
    report = asyncio.run(main())
    print(json.dumps(report, ensure_ascii=False))
    sys.exit(0 if report.get('readVerified') else 1)
