"""Preview AWS 7 definitions. Apply explicitly selected action codes once, then read back."""
import argparse
import asyncio
import json
import hashlib
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'src'))
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.profiles import remote_admin, local_maintenance, DEFINITIONS_CMD as CMD



async def sync(client, selected=(), preview_id=None, remote=None):
    async def preview():
        data = await client._request_cmd(CMD, {'action': 'sync_preview'})
        if not isinstance(data, dict) or not data.get('previewId') or not isinstance(data.get('changed'), dict) or not all(
                isinstance(data.get(key), list) for key in ('added', 'onlyPublished', 'disabled')):
            raise ValueError('invalid preview')
        return data

    plan = await preview()
    displayed = plan['previewId']
    if remote is not None:
        scope = json.dumps([remote, client.settings.base_url, displayed]).encode()
        displayed = remote + '-' + hashlib.sha256(scope).hexdigest()
    if not selected:
        return dict(plan, status='PREVIEW', previewId=displayed)
    if preview_id != displayed:
        return {'status': 'SYNC_STALE'}
    wanted = set(selected)
    if len(wanted) != len(selected) or not wanted <= set(plan['added']) | set(plan['changed']):
        return {'status': 'INVALID_SELECTION'}
    try:
        result = await client._request_cmd(CMD, {'action': 'sync_apply', 'previewId': plan['previewId'],
            'actionCodes': ','.join(selected), 'confirm': 'SYNC_SELECTED_TOOLS'})
        after = await preview()
        added = set(plan['added']) & wanted
        if (set(result['created']) != added or set(result['updated']) != wanted - added or result['skipped']
                or result['createdRelease'] is not False or not result.get('resealedChecksum')
                or after['releaseVersion'] != plan['releaseVersion']
                or after['activeCount'] != plan['activeCount'] + len(added)
                or set(after['added']) != set(plan['added']) - added
                or after['changed'] != {k:v for k,v in plan['changed'].items() if k not in wanted}
                or any(after[k] != plan[k] for k in ('disabled','onlyPublished'))):
            return {'status': 'REVIEW_RELEASE'}
        return {'status': 'VERIFIED', 'created': result['created'], 'updated': result['updated'],
                'activeCount': after['activeCount']}
    except (AwsGatewayError, KeyError, TypeError, ValueError):
        return {'status': 'APPLY_UNCONFIRMED', 'next': 'preview'}


async def main(args):
    try:
        write = CMD if args.apply else None
        client = (local_maintenance(write_cmd=write) if args.remote is None else
                  remote_admin(args.remote, profile='maintenance', write_cmd=write))
    except ValueError:
        return {'status': 'ADMIN_CONFIG_UNAVAILABLE'}
    try:
        report = await sync(client, args.apply, args.preview_id, args.remote)
        return dict(report, target=args.remote or 'LOCAL')
    except AwsGatewayError as error:
        return {'status': error.error_code if error.error_code in {'KEYCHAIN_NOT_CONFIGURED','KEYCHAIN_UNAVAILABLE','ADMIN_AUTH_FAILED','FORBIDDEN','CHECKSUM_MISMATCH',
                'NO_PUBLISHED_RELEASE','MULTIPLE_PUBLISHED_RELEASES','INVALID_ARGUMENT'} else 'PREVIEW_FAILED'}
    except (ValueError, KeyError, TypeError):
        return {'status': 'INVALID_PREVIEW'}
    finally:
        await client.close()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--remote', metavar='NAME')
    parser.add_argument('--apply', nargs='+', metavar='ACTION_CODE', default=[])
    parser.add_argument('--preview-id')
    args = parser.parse_args()
    if bool(args.apply) != bool(args.preview_id):
        parser.error('--apply and --preview-id must be supplied together')
    report = asyncio.run(main(args))
    print(json.dumps(report, ensure_ascii=False, indent=2))
    sys.exit(0 if report['status'] in ('PREVIEW', 'VERIFIED') else 1)
