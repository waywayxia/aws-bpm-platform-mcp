import os
import sys
from pathlib import Path
from unittest import IsolatedAsyncioTestCase
from unittest.mock import patch, AsyncMock, Mock
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'examples'))
from aws_dynamic_mcp.admin_keychain import AdminItem, LOCAL
from aws_dynamic_mcp.profiles import local_maintenance, remote_admin
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.cli import build_server,parser
from keychain_7_admin import enroll


class KeychainTests(IsolatedAsyncioTestCase):
    def setUp(self):
        backend=patch('aws_dynamic_mcp.admin_keychain._backend')
        self.backend=backend.start().return_value
        self.addCleanup(backend.stop)
        self.item=AdminItem('LOCAL',LOCAL)
        self.env={'AWS_MCP_ADMIN_KEYCHAIN':'1'}

    async def test_verification_and_confirmation_required(self):
        for status,answer in [('INVALID_PREVIEW','SAVE'),('ADMIN_PREVIEW_VERIFIED','')]:
            with patch('keychain_7_admin.check',AsyncMock(return_value=dict(status=status,activeCount=42))):
                await enroll(self.item,'test','fixture',lambda _:answer)
        self.backend.set_password.assert_not_called()
        with patch('keychain_7_admin.check',AsyncMock(return_value=dict(status='ADMIN_PREVIEW_VERIFIED',activeCount=42))):
            self.assertEqual(await enroll(self.item,'test','fixture',lambda _:'SAVE'),'SAVED')
        self.backend.set_password.assert_called_once()
        self.item.remove()
        self.assertEqual(self.backend.delete_password.call_args.args,self.backend.set_password.call_args.args[:2])

    async def test_read_only_at_login(self):
        with patch.dict(os.environ,self.env,clear=True):
            client=local_maintenance()
        self.backend.get_password.assert_not_called()
        self.backend.get_password.return_value='["test","fake-password"]'
        with patch('aws_dynamic_mcp.console_login.sign_in',AsyncMock(return_value='fixture')) as login:
            await client._get_sid();client.forget_login();await client._get_sid()
            login.assert_awaited_once_with(LOCAL,'test','fake-password')
            self.backend.get_password.assert_called_once()
            self.assertIsNone(client._console_password)
            self.assertFalse(client._can_auto_sid())
        await client.close()

    async def test_no_fallback(self):
        for value,expected in [(None,'KEYCHAIN_NOT_CONFIGURED'),('not-json','KEYCHAIN_UNAVAILABLE'),(PermissionError('private'),'KEYCHAIN_UNAVAILABLE')]:
            self.backend.get_password.side_effect=[value]
            with patch.dict(os.environ,self.env,clear=True):
                client=local_maintenance()
            with self.assertRaises(AwsGatewayError) as failure: await client._get_sid()
            self.assertEqual(failure.exception.error_code,expected)
            self.assertNotIn('private',str(failure.exception))
            await client.close()

    async def test_isolation(self):
        names=set()
        for target,url in [('DEV','https://a.example.test'),('QA','https://a.example.test'),('DEV','https://b.example.test')]:
            prefix=f'AWS_MCP_REMOTE_{target}_'
            with patch.dict(os.environ,{prefix+'URL':url,prefix+'ADMIN_KEYCHAIN':'1'},clear=True):
                client=remote_admin(target,profile='maintenance')
                names.add(client._item.service);await client.close()
        self.assertEqual(len(names),3)
        self.assertNotIn(self.item.service,names)
        with patch.dict(os.environ,{'AWS_MCP_REMOTE_DEV_URL':'http://127.0.0.1:18088','AWS_MCP_REMOTE_DEV_ADMIN_KEYCHAIN':'1'},clear=True):
            with self.assertRaises(ValueError): remote_admin('DEV',profile='maintenance')

    async def test_reject_mixed(self):
        with patch.dict(os.environ,{**self.env,'AWS_MCP_ADMIN_SID':'fixture'},clear=True):
            with self.assertRaises(ValueError): local_maintenance()
        with patch.dict(os.environ,self.env,clear=True):
            with self.assertRaises(SystemExit): build_server(parser().parse_args(['--profile','business']))
