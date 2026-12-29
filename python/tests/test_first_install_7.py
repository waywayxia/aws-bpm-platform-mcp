import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch, AsyncMock
import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'examples'))
import first_install_7 as f


class InstallerTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name).resolve()
        self.instance = self.home, '123', 42
        self.ins = f.Installer(self.instance, AsyncMock())
        self.ins.staged.parent.mkdir(parents=True)
        self.ins.installed.parent.mkdir(parents=True)
        for name, value in [('target', lambda: self.instance), ('REPORT', self.home / 'state.json')]:
            p = patch.object(f, name, value)
            p.start()
            self.addCleanup(p.stop)

    def test_prefill_and_override(self):
        with patch('sys.stdin.isatty', return_value=False), patch('builtins.input', side_effect=['', '0', '2', 'other']):
            self.assertEqual(f.prompt('install', 'INSTALL'), 'INSTALL')
            self.assertEqual(f.prompt('seed', 'SEED'), '0')
            self.assertEqual(f.prompt('login', '3'), '2')
            self.assertEqual(f.prompt('account', 'admin'), 'other')

    async def test_login_defaults(self):
        for registered, default in [(True,'3'), (False,'2'), (None,'1')]:
            with patch.object(f,'package',return_value=b'x'), patch.object(f.AdminItem,'registered',return_value=registered), \
                 patch.object(f,'prompt',return_value='0') as ask, patch('builtins.print'):
                await self.ins.run()
                self.assertEqual(ask.call_args.args[1], default)
        self.ins.client.post.assert_not_called()

    async def test_inspect_stops_on_instance_change(self):
        import inspect_installed_7 as bridge
        client = bridge.InstanceInspect(self.instance)
        try:
            with patch.object(bridge, 'target', return_value=(self.home, '124', 42)), \
                 patch.object(f.AdminItem, 'sign_in', AsyncMock()) as login:
                with self.assertRaises(f.Stop):
                    await client._issue_sid()
                login.assert_not_called()
                with self.assertRaises(f.Stop):
                    await client._send_cmd_form({})
        finally:
            await client.close()

    def test_instance_scope(self):
        item = f.item_for(self.instance)
        self.assertNotEqual(item.service, f.item_for((self.home, '123', 43)).service)
        self.assertNotEqual(item.service, f.AdminItem('LOCAL', f.LOCAL).service)
        self.assertEqual(item.service, f.item_for((self.home, '456', 42)).service)

    def test_build_selection(self):
        f.select_build(self.home)
        self.assertEqual((f.BUILD, f.COUNT), ('5', 50))
        self.ins.installed.mkdir()
        manifest = self.ins.installed / 'manifest.xml'
        try:
            manifest.write_text('<app><buildNo>3</buildNo></app>')
            f.select_build(self.home)
            self.assertEqual((f.BUILD, f.COUNT), ('3', 44))
            manifest.write_text('<app><buildNo>6</buildNo></app>')
            with self.assertRaises(f.Stop):
                f.select_build(self.home)
        finally:
            manifest.write_text('<app><buildNo>4</buildNo></app>')
            f.select_build(self.home)

    def test_wrong_package(self):
        self.ins.staged.write_bytes(b'other')
        with patch.object(f, 'PACKAGE', self.ins.staged), self.assertRaises(f.Stop):
            f.package()

    async def test_native_list_before_install(self):
        from urllib.parse import parse_qs
        def handle(request):
            payload = parse_qs(request.content.decode())
            self.assertEqual(payload['cmd'], [f.LIST])
            self.assertEqual(payload['type'], ['0'])
            return httpx.Response(200, json={'result':'ok', 'data':{'list':[]}})
        async with httpx.AsyncClient(base_url=f.LOCAL, transport=httpx.MockTransport(handle)) as client:
            self.ins.client = client
            self.ins.session = 'fixture'
            self.assertFalse(await self.ins.pending())

    async def test_switched(self):
        with patch.object(f, 'target', return_value=(self.home, '124', 42)), self.assertRaises(f.Stop):
            await self.ins.cmd(f.LIST)
        self.ins.client.post.assert_not_called()

    async def test_existing(self):
        self.ins.installed.mkdir()
        with self.assertRaises(f.Stop):
            await self.ins.install(b'new')
        self.ins.client.post.assert_not_called()

    async def test_conflict(self):
        self.ins.staged.write_bytes(b'other')
        self.ins.pending = AsyncMock(return_value=True)
        with self.assertRaises(f.Stop):
            await self.ins.install(b'new')
        self.ins.client.post.assert_not_called()
        self.assertEqual(self.ins.staged.read_bytes(), b'other')

    async def test_install_and_verify(self):
        self.ins.pending = AsyncMock(side_effect=[False, True])
        async def upload(*a, **kw):
            self.assertEqual(kw['files']['file'][0], f.FILE)
            self.ins.staged.write_bytes(kw['files']['file'][1])
            return httpx.Response(200, json={'data': {'result': 'ok'}}, request=httpx.Request('POST',f.LOCAL))
        self.ins.client.post.side_effect = upload
        async def cmd(name):
            if name == f.INSTALL:
                self.ins.installed.mkdir()
                (self.ins.installed / 'manifest.xml').touch()
                return {'info': {}}
            self.assertEqual(name, f.ENV)
            return {'appPath': str(self.ins.installed)}
        self.ins.cmd = AsyncMock(side_effect=cmd)
        with patch.object(f, 'verify_files') as verify, patch.object(f.asyncio, 'sleep', AsyncMock()):
            await self.ins.install(b'new')
            verify.assert_called_once_with(self.home, b'new')
        self.assertEqual(self.ins.client.post.await_count, 1)

    async def test_unknown_upload_not_replayed(self):
        self.ins.pending = AsyncMock(return_value=False)
        self.ins.client.post.side_effect = httpx.ReadTimeout('unknown')
        with self.assertRaises(httpx.ReadTimeout):
            await self.ins.install(b'new')
        self.assertEqual(self.ins.client.post.await_count, 1)

    async def test_no_mcp_during_login(self):
        self.ins.pending = AsyncMock(return_value=False)
        with patch.object(f, 'package', return_value=b'x'), patch.object(f,'sign_in', AsyncMock(return_value='fixture-session')), \
             patch('getpass.getpass', return_value='fixture-pw'), patch('builtins.input', side_effect=['1','user','0']), \
             patch.object(f.AdminItem,'save') as save, patch('builtins.print') as output:
            await self.ins.run()
            save.assert_not_called()
            self.ins.client.post.assert_not_called()
            for val in ('fixture-pw','fixture-session'):
                self.assertNotIn(val, repr(output.call_args_list) + f.REPORT.read_text())

    async def test_existing_no_seed(self):
        self.ins.environment = AsyncMock()
        self.ins.cmd = AsyncMock(return_value=None)
        await self.ins.initialize(False)
        self.ins.cmd.assert_awaited_once_with(f.TOOLS)

    async def test_install_response_shapes(self):
        for data in [{'info': {}}, {'result':'ok','data':{'info':{}}}, {'info':{f.FILE:'ok'}}]:
            self.ins.client.post.return_value = httpx.Response(200, json=data, request=httpx.Request('POST',f.LOCAL))
            self.assertIn('info', await self.ins.cmd(f.INSTALL))
        with self.assertRaises(f.Stop):
            await self.ins.cmd(f.ENV)

    def test_uncertain_install_is_not_ack(self):
        for data in [{}, {'result':'error','info':{}}, {'result':'warning','data':{'info':{}}},
                     {'info':{'other':'ok'}}, {'info':{f.APP:'failed'}}, {'info':None}, {'success':False,'info':{}}]:
            with self.assertRaises(f.Stop):
                f.install_ack(data)

    async def test_ambiguous_install_only_reads_back(self):
        self.ins.staged.write_bytes(b'new')
        self.ins.pending = AsyncMock(return_value=True)
        self.ins.cmd = AsyncMock(side_effect=f.Stop('unknown'))
        with patch.object(f.asyncio, 'sleep', AsyncMock()), self.assertRaises(f.Stop):
            await self.ins.install(b'new')
        self.ins.cmd.assert_awaited_once_with(f.INSTALL)

    async def test_resume_requires_application(self):
        with patch.object(f, 'package', return_value=b'x'), self.assertRaises(f.Stop):
            await self.ins.run(resume=True)
        self.ins.client.post.assert_not_called()

    async def test_resume_no_confirmation(self):
        self.ins.environment = AsyncMock()
        self.ins.cmd = AsyncMock(return_value=None)
        with patch('builtins.input', return_value='0'):
            await self.ins.initialize(False, resume=True)
        self.ins.cmd.assert_awaited_once_with(f.TOOLS)

    async def test_changed_no_seed(self):
        self.ins.environment = AsyncMock()
        self.ins.cmd = AsyncMock(side_effect=[None, {'version':'new'}])
        with patch('builtins.input', return_value='SEED'), self.assertRaises(f.Stop):
            await self.ins.initialize(True)
        self.assertEqual(self.ins.cmd.await_count, 2)

    async def test_catalog(self):
        specs = json.loads((f.ROOT/'contracts/aws7.json').read_text())
        rows = [dict(toolName=n, actionCode=s['action'], description='fixture', readOnly=s['readOnly'],
                     inputSchema={'type':'object','required':s['required']}) for n,s in specs.items()]
        self.ins.environment = AsyncMock()
        self.ins.cmd = AsyncMock(side_effect=[None,None,{},dict(capabilities=rows)])
        with patch('builtins.input', return_value=''):
            await self.ins.initialize(True)
        self.assertEqual([c.args[0] for c in self.ins.cmd.await_args_list],[f.TOOLS,f.TOOLS,f.SEED,f.TOOLS])
        rows.pop()
        with self.assertRaises(f.Stop):
            f.verify_catalog(dict(capabilities=rows))
