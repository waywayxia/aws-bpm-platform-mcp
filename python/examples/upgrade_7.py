"""Unattended local 7.1GA build 3 -> 4 or 4 -> 5 upgrade. Preview by default, no uninstall or full seed."""
import argparse
import asyncio
import fcntl
import hashlib
import json
import io
from xml.etree import ElementTree as ET
from zipfile import ZipFile
import logging
import os
from pathlib import Path
import shutil
import tempfile
import time

import httpx
import first_install_7 as f
from first_install_7 import require, Stop
from aws_dynamic_mcp.profiles import DEFINITIONS_CMD
from sync_7_tools import sync

ADDED = {'form.runtime.get', 'form.runtime.save', 'form.grid.list', 'form.grid.save',
         'form.grid.remove', 'dw.query'}
UPGRADE = f.AMC + 'UPGRADE_APP_NEW'


def validate_upgrade(data, target='4'):
    with ZipFile(io.BytesIO(data)) as package:
        manifest = ET.fromstring(package.read('manifest.xml'))
        require(manifest.findtext('{*}version') == '1.0' and manifest.findtext('{*}buildNo') == target and target in ('4', '5')
                and manifest.find('{*}installDate') is not None and package.testzip() is None,
                '缺少升级清单字段或目标构建号错误')


def checked_plan(plan, count, added):
    require(plan.get('activeCount') == count and len(plan['added']) == len(added)
            and set(plan['added']) == added and not any(plan[k] for k in ('changed', 'onlyPublished', 'disabled'))
            and plan.get('previewId'), '工具差异超出升级范围，保留现状')


def tools(catalog):
    items = catalog['capabilities']
    rows = {x['actionCode']: x for x in items}
    require(len(rows) == len(items), '工具编码重复')
    return rows


def preserved(before, after):
    old, new = tools(before), tools(after)
    require(before['version'] == after['version'] and set(new) - set(old) == ADDED
            and all(new.get(k) == v for k, v in old.items()), '已有发布定义变化，请核对备份')


def backup(folder, installed, catalog, release):
    path = Path(tempfile.mkdtemp(prefix='before-', dir=folder))
    require(not any(p.is_symlink() for p in installed.rglob('*')), '应用目录含链接，停止备份')
    shutil.copytree(installed, path / 'installed')
    shutil.copyfile(f.PACKAGES[f.BUILD][0], path / f.FILE)
    for name, data in [('catalog', catalog), ('release', release)]:
        (path / (name+'.json')).write_text(json.dumps(data, ensure_ascii=False), encoding='utf8')
    return path


def candidate(target):
    file, digest, _, _ = f.PACKAGES[target]
    payload = file.read_bytes()
    require(hashlib.sha256(payload).hexdigest() == digest, '候选包摘要不符')
    validate_upgrade(payload, target)
    return payload


class Upgrade(f.Installer):
    async def post(self, cmd, args):
        self.guard()
        response = await self.client.post('/r/jd', data={'cmd': cmd, 'sid': self.session, **args})
        response.raise_for_status()
        return response.json()

    async def _request_cmd(self, name, args):
        require(name == DEFINITIONS_CMD and args.get('action') in ('sync_preview','release','sync_apply'),
                '非升级命令')
        if args['action'] == 'sync_apply':
            require(set(args['actionCodes'].split(',')) == ADDED and f.BUILD == '4', '超出增量清单')
        result = await self.post(name, args)
        require(result.get('result') == 'ok', '工具管理请求未确认，请只读核对发布状态')
        return result['data']

    async def release(self, catalog):
        return await self._request_cmd(DEFINITIONS_CMD, {'action':'release','releaseVersion':catalog['version']})

    async def pending_upgrade(self):
        response = await self.post(f.LIST, {'type':'2'})
        require(response.get('result') == 'ok' and isinstance(response['data']['list'], list), '无法核对升级列表')
        return [r for r in response['data']['list'] if r['appId'] == f.APP]

    async def deploy(self, package, target='4'):
        require(not os.path.lexists(self.staged) and not await self.pending_upgrade(), '已存在待处理介质，禁止覆盖')
        self.guard()
        print('正在上传已校验的构建', target, flush=True)
        response = await self.client.post('/r/uf', params={'sid':self.session,'appId':'_platform.infra',
            'groupValue':'amc','fileValue':'upgradeApp','repositoryName':'!appresource','extParam':''},
            files={'file':(f.FILE, package,'application/octet-stream')})
        response.raise_for_status()
        require(response.json()['data']['result'] == 'ok', '上传未确认，先查待处理介质')
        require(len(await self.pending_upgrade()) == 1 and self.staged.is_file() and not self.staged.is_symlink()
                and self.staged.read_bytes() == package, '升级介质不一致，停止')
        print('已核对待升级介质，仅提交一次升级', flush=True)
        try:
            f.install_ack(await self.post(UPGRADE, {'appId':f.APP}))
        except (httpx.HTTPError, ValueError, Stop):
            print('回执不明确，只回读部署状态', flush=True)
        deadline = time.monotonic()+90
        while time.monotonic() < deadline:
            await asyncio.sleep(2)
            self.guard()
            try:
                f.select_build(self.home)
                if f.BUILD != target:
                    continue
                f.verify_files(self.home, package)
                await self.environment()
                plan = await sync(self)
                if set(plan['added']) == (ADDED if target == '4' else set()):
                    return
            except (Stop, FileNotFoundError, httpx.HTTPError, ValueError, ET.ParseError):
                continue
        raise Stop('升级状态未确认，核对应用启动及工具预览，不重发升级')

    async def run_upgrade(self, folder, apply):
        f.select_build(self.home)
        f.verify_files(self.home, f.package())
        self.guard()
        self.session = await f.item_for(self.instance).sign_in()
        await self.environment()
        catalog = await self.cmd(f.TOOLS)
        release = await self.release(catalog)
        plan = await sync(self)
        require(release['status']=='PUBLISHED' and release['bindId'] and release['toolCount']==len(tools(catalog)),
                '发布记录与活动工具数量不一致')
        print('构建',f.BUILD,'已发布',len(tools(catalog)),'预览新增',len(plan['added']),flush=True)
        if f.BUILD == '5' or (f.BUILD == '4' and len(tools(catalog)) == 50):
            f.verify_catalog(catalog)
            checked_plan(plan, 50, set())
            if f.BUILD == '5':
                print('已是目标版本，未写入')
                return
            payload = candidate('5')
            require(not os.path.lexists(self.staged) and not await self.pending_upgrade(), '已有待升级包')
            if not apply:
                print('4 → 5 预检通过，保留 50 项，未提交变更')
                return
            path = backup(folder, self.installed, catalog, release)
            await self.deploy(payload, '5')
            after = await self.cmd(f.TOOLS)
            f.verify_catalog(after)
            checked_plan(await sync(self), 50, set())
            require(after['version'] == catalog['version'] and tools(after) == tools(catalog)
                    and await self.release(after) == release, '升级后发布定义变化，停止并核对快照')
            summary = dict(build=5, preserved=50, added=[], verified=True)
            (path/'verified.json').write_text(json.dumps(summary))
            print(json.dumps(summary))
            return
        payload = candidate('4')
        expected = json.loads((f.ROOT/'contracts/aws7-1.0.3.json').read_text())
        require(set(tools(catalog)) == {r['action'] for r in expected.values()}, '原有动作与构建 3 不符')
        checked_plan(plan, 44, set() if f.BUILD == '3' else ADDED)
        if f.BUILD == '3':
            f.verify_catalog(catalog)
            require(not os.path.lexists(self.staged) and not await self.pending_upgrade(), '已有待升级包，请先核对')
        if not apply:
            print('预检通过，未提交变更')
            return
        if f.BUILD == '3':
            path = backup(folder, self.installed, catalog, release)
            print('已保存应用及发布定义快照',path.name,flush=True)
            await self.deploy(payload)
        else:
            matches = [p for p in folder.glob('before-*') if (p/'release.json').is_file()
                       and json.loads((p/'release.json').read_text()) == release
                       and tools(json.loads((p/'catalog.json').read_text())) == tools(catalog)]
            require(matches, '未找到与本次发布一致的升级前快照，不执行增量')
            path = max(matches,key=lambda p:p.stat().st_mtime)
        plan = await sync(self)
        checked_plan(plan, 44, ADDED)
        require(tools(await self.cmd(f.TOOLS)) == tools(catalog) and await self.release(catalog) == release,
                '升级前后原有定义或发布记录不一致，停止同步')
        marker = path / 'sync-sent'
        require(not marker.exists(), '该批次已提交过同步，请先核对事务结果')
        marker.touch(exist_ok=False)
        print('原有 44 项一致，正在同步 6 项新增动作',flush=True)
        report = await sync(self, sorted(ADDED), plan['previewId'])
        after = await self.cmd(f.TOOLS)
        preserved(catalog,after)
        f.verify_catalog(after)
        checked_plan(await sync(self),50,set())
        current = await self.release(after)
        require(current['bindId']==release['bindId'] and current['checksum'] and current['toolCount']==50
                and current['status']=='PUBLISHED', '发布绑定或校验和异常')
        summary = {'build':4,'preserved':44,'added':sorted(ADDED),'active':50,'sync':report['status'],
                   'sameRelease':True,'verified':True}
        (path/'verified.json').write_text(json.dumps(summary,indent=2))
        print(json.dumps(summary))


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apply',action='store_true')
    args = parser.parse_args()
    os.umask(0o077)
    instance = f.target()
    folder = f.ROOT/'dist/aws7/upgrades'/f.item_for(instance).name
    folder.mkdir(mode=0o700, parents=True,exist_ok=True)
    with (folder/'lock').open('a') as lock:
        try:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            raise Stop('已有同一实例升级任务正在执行') from None
        async with httpx.AsyncClient(base_url=f.LOCAL,trust_env=False,follow_redirects=False,timeout=90) as client:
            await Upgrade(instance,client).run_upgrade(folder,args.apply)


if __name__ == '__main__':
    logging.disable(logging.CRITICAL)
    try:
        asyncio.run(main())
    except Stop as exc:
        raise SystemExit(str(exc)) from None
    except Exception as exc:
        raise SystemExit(type(exc).__name__+'，状态待回读，请勿重发写入') from None
