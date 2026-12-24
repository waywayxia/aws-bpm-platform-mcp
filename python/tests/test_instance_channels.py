import json
import os
import sys
from pathlib import Path
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'examples'))
import instance_7 as inst
from aws_dynamic_mcp.profiles import BUSINESS, MODELING, APPLICATIONS, DEFINITIONS_CMD
from aws_dynamic_mcp.aws_gateway import AwsGatewayError


class ChannelTests(IsolatedAsyncioTestCase):
    def setUp(self):
        self.instance = (Path('/test/fixture'), 'pid', 1)
        for context in (patch.dict(os.environ,{},clear=True),patch.object(inst.f,'target',return_value=self.instance)):
            context.start()
            self.addCleanup(context.stop)

    def ordinary(self,alias='submitter'):
        client = inst.Ordinary(self.instance,alias)
        self.addAsyncCleanup(client.close)
        client.logout = AsyncMock()
        return client

    def test_alias_isolation(self):
        first = inst.service(self.instance,'reviewer')
        self.assertNotEqual(first,inst.service(self.instance,'submitter'))
        self.assertNotEqual(first,inst.service((self.instance[0],'pid',2),'reviewer'))
        self.assertNotEqual(first,inst.f.item_for(self.instance).service)
        for invalid in ('admin','local','../../x','a:b',''):
            with self.assertRaises(inst.f.Stop):
                inst.service(self.instance,invalid)

    def test_no_mixed_env(self):
        for key in ('AWS_MCP_ADMIN_KEYCHAIN','AWS_MCP_SID','AWS_MCP_SID_BOOTSTRAP_SECRET'):
            with patch.dict(os.environ,{key:'test'}),self.assertRaises(inst.f.Stop):
                self.ordinary()

    async def test_model_allowlist(self):
        self.assertEqual(len(MODELING),14)
        self.assertFalse(MODELING & (BUSINESS | APPLICATIONS))
        c=inst.InstanceInspect(self.instance,profile='modeling')
        self.addAsyncCleanup(c.close)
        for code in ('app.get','task.complete','org.bootstrap','process.start.grant'):
            with self.assertRaises(AwsGatewayError):
                await c.execute(action_code=code,version='1',arguments={})
        with self.assertRaises(AwsGatewayError):
            await c._request_cmd(DEFINITIONS_CMD,{'action':'sync_preview'})

    async def test_no_admin_or_impersonation(self):
        c=self.ordinary()
        with self.assertRaises(AwsGatewayError):
            await c.execute(action_code='instance.start',version='1',arguments={'asUser':'other'})
        with self.assertRaises(AwsGatewayError):
            await c._request_cmd(inst.f.ENV,{})
        with self.assertRaises(inst.f.Stop):
            await c.authenticate('admin','fixture')

    async def test_actor_and_permissions(self):
        c=self.ordinary()
        profile={'result':'ok','data':{'userInfo':json.dumps({'result':'ok','data':{'userId':'fixture'}})}}
        denied={'result':'error','errorCode':'FORBIDDEN'}
        with patch.object(inst,'portal_login',AsyncMock(return_value='sample')) as login:
            for who,env in [('other',denied),('fixture',{'result':'ok'}),('fixture',{'result':'error','errorCode':'401'})]:
                c.native=AsyncMock(side_effect=[profile,env])
                with self.assertRaises(inst.f.Stop):
                    await c.authenticate(who,'fixture')
            self.assertEqual(c.logout.await_count,3)
            c.native=AsyncMock(side_effect=[profile,denied])
            self.assertEqual(await c.authenticate('fixture','fixture'),'sample')
            with self.assertRaises(inst.f.Stop):
                await c.authenticate('other','fixture')
            self.assertEqual(login.await_count,4)

    async def test_missing_alias_no_fallback(self):
        c=self.ordinary()
        with patch.object(inst,'_backend') as store,patch.object(inst,'portal_login',AsyncMock()) as login:
            store.return_value.get_password.return_value=None
            for _ in range(2):
                with self.assertRaises(AwsGatewayError):await c._get_sid()
            store.return_value.get_password.assert_called_once_with(c.service,inst.ACCOUNT)
            login.assert_not_awaited()

    async def test_instance_change_stops_login_and_send(self):
        c=self.ordinary()
        with patch.object(inst.f,'target',return_value=(self.instance[0],'other',1)),patch.object(inst,'_backend') as store:
            with self.assertRaises(inst.f.Stop):await c._issue_sid()
            with self.assertRaises(inst.f.Stop):await c._send_cmd_form({})
            store.assert_not_called()

    async def test_independent_stored_roles(self):
        a,b=self.ordinary(),self.ordinary('reviewer')
        with patch.object(inst,'_backend') as store:
            store.return_value.get_password.side_effect=lambda service,_:json.dumps([service.split(':')[-1],'fixture'])
            for client in (a,b):client.authenticate=AsyncMock(return_value='sample')
            await a._get_sid();await b._get_sid()
            a.authenticate.assert_awaited_once_with('submitter','fixture')
            b.authenticate.assert_awaited_once_with('reviewer','fixture')

    async def test_write_expiry_not_replayed(self):
        c=self.ordinary();c._sid='sample'
        c._send_cmd_form=AsyncMock(side_effect=AwsGatewayError('expired',error_code='SESSION_EXPIRED'))
        with self.assertRaises(AwsGatewayError):
            await c.execute(action_code='task.complete',version='1',arguments={'taskInstanceId':'fixture'})
        self.assertEqual(c._send_cmd_form.await_count,1)

    async def test_enrollment_only_after_identity_and_confirmation(self):
        for answer in ('0','SAVE'):
            with patch('sys.stdin.isatty',return_value=True),patch('sys.stdout.isatty',return_value=True), \
                 patch.object(inst.f,'prompt',side_effect=['submitter','1',answer]), \
                 patch('builtins.input',return_value='fixture'),patch('builtins.print'),patch.object(inst,'registered',return_value=False), \
                 patch('getpass.getpass',return_value='fixture-only'),patch.object(inst,'_backend') as store, \
                 patch.object(inst.Ordinary,'authenticate',AsyncMock(return_value='test')), \
                 patch.object(inst.Ordinary,'logout',AsyncMock()),patch.object(inst.Ordinary,'fetch_capabilities',AsyncMock()) as discover:
                from unittest.mock import Mock
                discover.return_value=Mock()
                await inst.enroll(self.instance)
                self.assertEqual(store.return_value.set_password.call_count, int(answer=='SAVE'))

    async def test_portal_login_never_uses_console(self):
        import httpx
        from urllib.parse import parse_qs
        from cryptography.hazmat.primitives.asymmetric import rsa
        pub = rsa.generate_private_key(public_exponent=65537, key_size=2048).public_key()
        real = httpx.AsyncClient
        def handle(request):
            if request.method=='GET':
                return httpx.Response(200,text=f'var rsa_n="{pub.public_numbers().n:x}";')
            form=parse_qs(request.content.decode())
            self.assertEqual(form['cmd'],['CLIENT_USER_LOGIN'])
            self.assertNotIn('fixture-only',request.content.decode())
            return httpx.Response(200,json={'result':'ok','data':{'sid':'test','mfaRequired':True}})
        with patch('httpx.AsyncClient',side_effect=lambda **kw:real(**kw,transport=httpx.MockTransport(handle))):
            with self.assertRaises(AwsGatewayError) as failure:
                await inst.portal_login(inst.f.LOCAL,'fixture','fixture-only')
            self.assertEqual(failure.exception.error_code,'BUSINESS_AUTH_FAILED')

    async def test_second_enrollment_offers_unused_role(self):
        with patch('sys.stdin.isatty',return_value=True),patch('sys.stdout.isatty',return_value=True), \
             patch('builtins.print'),patch.object(inst,'registered',side_effect=[True,False]), \
             patch.object(inst.f,'prompt',return_value='0') as ask:
            await inst.enroll(self.instance)
            self.assertEqual(ask.call_args.args[1],'reviewer')

    async def test_single_enrollment_cannot_overwrite_by_enter(self):
        with patch('sys.stdin.isatty',return_value=True),patch('sys.stdout.isatty',return_value=True), \
             patch('builtins.print'),patch.object(inst,'registered',return_value=True), \
             patch.object(inst.f,'prompt',side_effect=['submitter','1']),patch('builtins.input',return_value=''), \
             patch('getpass.getpass') as password:
            await inst.enroll(self.instance)
            password.assert_not_called()
