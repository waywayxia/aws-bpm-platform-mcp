"""Read-only local 7.1GA readiness report. Authentication requires --live."""
import argparse
import asyncio
import hashlib
import json
import logging
import os
import subprocess
import sys

import httpx
import first_install_7 as f
from upgrade_7 import ADDED, Upgrade, checked_plan, sync, tools, validate_upgrade


def classify(build, catalog, plan):
    if catalog is None:
        return 'CHECK_RELEASE_HISTORY'
    count = len(tools(catalog))
    if build == '4' and count == 44:
        checked_plan(plan, 44, ADDED)
        return 'CHECK_UPGRADE_SNAPSHOT'
    f.verify_catalog(catalog)
    checked_plan(plan, count, set())
    return 'UPGRADE_AVAILABLE' if build in ('3', '4') else 'VERIFY_STDIO'


def bridge():
    result = subprocess.run([sys.executable, '-E', '-s', str(f.ROOT/'python/examples/check_skill_bridge.py'),
                             '--version', '7', '--installer-keychain'], cwd=f.ROOT/'python',
                            stdin=subprocess.DEVNULL, capture_output=True, timeout=100, check=True)
    data = json.loads(result.stdout)
    f.require(data['connected'] and data['active'] and data['installed'] and data['formCount'] >= 2,
              '只读连接未确认')
    return {'inspectTools': data['toolCount'], 'forms': data['formCount']}


async def inspect(report, live):
    instance = f.target()
    home = instance[0]
    folder = home/'apps/install'/f.APP
    report.update(platform='7.1GA', instance=f.item_for(instance).name, installed=os.path.lexists(folder))
    f.select_build(home)
    if report['installed']:
        report['build'] = int(f.BUILD)
    for build, (file, digest, _, _) in f.PACKAGES.items():
        if build == '3' and f.BUILD != '3':
            continue
        data = file.read_bytes()
        f.require(hashlib.sha256(data).hexdigest() == digest, '介质校验失败')
        if build in ('4', '5'):
            validate_upgrade(data, build)
    report['mediaVerified'] = True
    if os.path.lexists(home/'apps/upload'/f.FILE):
        return 'CHECK_STAGED_MEDIA'
    if not report['installed']:
        return 'INSTALL_AVAILABLE'
    f.verify_files(home, f.package())
    report['filesVerified'] = True
    item = f.item_for(instance)
    report['keychainRegistered'] = item.registered()
    if not live:
        return 'FILES_ONLY'
    if report['keychainRegistered'] is not True:
        return 'CHECK_KEYCHAIN'
    async with httpx.AsyncClient(base_url=f.LOCAL, trust_env=False, follow_redirects=False, timeout=30) as client:
        check = Upgrade(instance, client)
        check.guard()
        check.session = await item.sign_in()
        await check.environment()
        catalog = await check.cmd(f.TOOLS)
        report['publishedTools'] = 0 if catalog is None else len(tools(catalog))
        plan = await sync(check) if catalog is not None else None
        state = classify(f.BUILD, catalog, plan)
        if state != 'VERIFY_STDIO':
            return state
        check.guard()
        report.update(await asyncio.to_thread(bridge))
        check.guard()
        return 'READY'


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--live', action='store_true', help='Check the registered instance and read-only stdio')
    args = parser.parse_args()
    report = {'status':'CHECK_INSTANCE','live':args.live}
    try:
        report['status'] = await inspect(report,args.live)
    except FileNotFoundError:
        report['status'] = 'CHECK_FILES'
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
        report['status'] = 'CHECK_STDIO' if 'publishedTools' in report else 'CHECK_PLATFORM'
    except Exception:
        if 'publishedTools' in report:
            report['status'] = 'CHECK_CATALOG'
        elif report.get('filesVerified'):
            report['status'] = 'CHECK_LOGIN_OR_APP'
        elif 'installed' in report:
            report['status'] = 'CHECK_BUILD_OR_MEDIA'
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report['status'] in ('FILES_ONLY','READY') else 2


if __name__ == '__main__':
    logging.disable(logging.CRITICAL)
    sys.exit(asyncio.run(main()))
