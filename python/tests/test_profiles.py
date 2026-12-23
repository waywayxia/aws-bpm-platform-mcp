import unittest
from unittest.mock import patch
import os
import httpx
from aws_dynamic_mcp.cli import parser, build_server
from aws_dynamic_mcp.aws_gateway import AwsGatewayError, GatewaySettings
from aws_dynamic_mcp.profiles import ProfileGateway, BUSINESS, APPLICATIONS


class ProfileTests(unittest.IsolatedAsyncioTestCase):
    def test_runtime_tools_only_in_business(self):
        from aws_dynamic_mcp.profiles import INSPECT, DIAGNOSTICS
        runtime = {'form.runtime.get', 'form.runtime.save', 'form.grid.list',
                   'form.grid.save', 'form.grid.remove', 'dw.query'}
        self.assertTrue(runtime <= BUSINESS)
        self.assertFalse(runtime & (INSPECT | APPLICATIONS | DIAGNOSTICS))

    async def test_discovery_and_direct_calls(self):
        self.assertFalse(BUSINESS & APPLICATIONS)
        for profile, visible, blocked in [('business','task.complete','app.get'), ('app-admin','app.get','task.complete')]:
            calls = []
            def handler(request):
                calls.append(request.method)
                items = [dict(actionCode=a, toolName=a.replace('.', '_'), description='test', inputSchema={'type':'object'})
                         for a in (visible, blocked, 'app.future')]
                return httpx.Response(200, json={'result':'ok','data':{'version':'1','capabilities':items}})
            client = ProfileGateway(GatewaySettings('http://localhost',sid='fixture'),profile=profile,transport=httpx.MockTransport(handler))
            try:
                self.assertEqual([i.action_code for i in (await client.fetch_capabilities()).capabilities],[visible])
                for action in (blocked, 'app.future'):
                    with self.assertRaises(AwsGatewayError) as error:
                        await client.execute(action_code=action,version='1',arguments={})
                    self.assertEqual(error.exception.error_code,'PROFILE_FORBIDDEN')
                self.assertEqual(calls,['POST'])
            finally:
                await client.close()

    def build(self, profile='app-admin', transport='stdio', **env):
        with patch.dict(os.environ,env,clear=True):
            return build_server(parser().parse_args(['--profile',profile,'--transport',transport]))

    async def test_missing_shared_or_remote(self):
        for env in [dict(AWS_MCP_SID='ordinary'),dict(AWS_MCP_ADMIN_SID='same',AWS_MCP_SID='same'),
                    dict(AWS_MCP_ADMIN_SID='fixture',AWS_MCP_GATEWAY_URL='https://example.org'),
                    dict(AWS_MCP_ADMIN_SID='fixture',transport='streamable-http'),
                    dict(profile='business',AWS_MCP_SID='ordinary',AWS_MCP_SID_TYPE='bootstrap',AWS_MCP_SID_BOOTSTRAP_SECRET='test')]:
            with self.assertRaises(SystemExit): self.build(**env)

    async def test_admin_does_not_inherit_bootstrap_or_cmd_overrides(self):
        server=self.build(AWS_MCP_ADMIN_SID='fixture',AWS_MCP_SID_TYPE='bootstrap',AWS_MCP_SID_BOOTSTRAP_SECRET='ordinary',AWS_MCP_CMD_PATH='/ignored')
        try:
            self.assertFalse(server.gateway._can_auto_sid())
            self.assertEqual(server.gateway.settings.cmd_path,'/r/jd')
            self.assertEqual(server.gateway.settings.cmd_method,'POST')
        finally: await server.gateway.close()

    async def test_mixed_business_environment_refused(self):
        with self.assertRaises(SystemExit):
            self.build(profile='business', AWS_MCP_ADMIN_SID='admin-fixture',
                       AWS_MCP_GATEWAY_URL='http://localhost:8088', AWS_MCP_SID_TYPE='bootstrap',
                       AWS_MCP_SID_BOOTSTRAP_SECRET='test')

    async def test_no_admin_retry_after_denial(self):
        calls=[]
        def handler(request):
            calls.append(request.method)
            return httpx.Response(403,json={'result':'error','errorCode':'FORBIDDEN'})
        client=ProfileGateway(GatewaySettings('http://127.0.0.1:8088',sid='fixture'),
                              profile='app-admin',transport=httpx.MockTransport(handler))
        try:
            with self.assertRaises(AwsGatewayError):
                await client.execute(action_code='app.get',version='1',arguments={'appId':'example'})
            self.assertEqual(calls,['POST'])
        finally: await client.close()

class AdminIssuerTests(unittest.IsolatedAsyncioTestCase):
    config = dict(AWS_MCP_ADMIN_SID_URL='https://issuer.example.test/admin',
                  AWS_MCP_ADMIN_BASIC_USER='fixture', AWS_MCP_ADMIN_BASIC_PASSWORD='fixture-password')

    def make(self, **extra):
        with patch.dict(os.environ, {**self.config, **extra}, clear=True):
            return build_server(parser().parse_args(['--profile','app-admin','--transport','stdio'])).gateway

    async def test_reject_mixed_or_unsafe_configuration(self):
        for override in [dict(AWS_MCP_ADMIN_SID='fixed'),dict(AWS_MCP_ADMIN_BASIC_PASSWORD=''),
                         dict(AWS_MCP_SID_URL=self.config['AWS_MCP_ADMIN_SID_URL']),
                         *[dict(AWS_MCP_ADMIN_SID_URL=u) for u in ('http://issuer.test', 'https://a@b.test', 'https://a.test/?key=v')]]:
            with self.assertRaises(SystemExit): self.make(**override)
        with self.assertRaises(SystemExit): ProfileTests().build(profile='business',**self.config)

    async def test_isolated_issuer_and_read_renewal(self):
        from urllib.parse import parse_qs
        import json
        import asyncio
        minted, sent = [], []
        def respond(req):
            if req.url.host == 'issuer.example.test':
                self.assertIn('authorization',req.headers)
                self.assertEqual(json.loads(req.content),{'type':'backend'})
                minted.append('fixture-'+str(len(minted)))
                return httpx.Response(200,json={'result':'ok','data':{'sid':minted[-1]}},headers={'set-cookie':'issuer=private'})
            self.assertEqual(req.url.host,'127.0.0.1')
            self.assertNotIn('authorization',req.headers)
            self.assertNotIn('cookie',req.headers)
            form=parse_qs(req.content.decode());sent.append(form['sid'][0])
            if len(sent)==1: return httpx.Response(200,json={'result':'error','errorCode':'SESSION_EXPIRED'})
            return httpx.Response(200,json={'result':'ok','data':{'active':True}})
        real=httpx.AsyncClient
        with patch('httpx.AsyncClient',side_effect=lambda **kw: real(**{**kw,'transport':httpx.MockTransport(respond)})):
            g=self.make()
            try:
                await asyncio.gather(*(g._get_sid() for _ in range(4)))
                self.assertEqual(len(minted),1)
                result=await g.execute(action_code='app.get',version='1',arguments={'appId':'fixture'})
                self.assertTrue(result['active']);self.assertEqual(sent,minted);self.assertEqual(len(sent),2)
            finally: await g.close()

    async def test_no_write_replay_or_permission_retry(self):
        from unittest.mock import AsyncMock
        for action,code in [('app.restart','SESSION_EXPIRED'),('app.get','FORBIDDEN'),('app.get','403')]:
            g=self.make()
            try:
                with patch.object(g,'_issue_sid',AsyncMock(return_value='fixture')) as issue, \
                     patch.object(g,'_send_cmd_form',AsyncMock(side_effect=AwsGatewayError('error',error_code=code))) as send:
                    with self.assertRaises(AwsGatewayError): await g.execute(action_code=action,version='1',arguments={})
                    self.assertEqual((issue.await_count,send.await_count),(1,1))
            finally: await g.close()

    async def test_reject_reused_session_and_suppress_issuer_details(self):
        for body in [{'sid':'ordinary'}, {'result':'error','msg':'private'}, {'result':'warning','data':{'sid':'bad'}}]:
            g=self.make(AWS_MCP_SID='ordinary')
            try:
                with patch.object(httpx.AsyncClient,'post',return_value=httpx.Response(200,request=httpx.Request('POST','https://issuer.test'),json=body)):
                    with self.assertRaises(AwsGatewayError) as err: await g._get_sid()
                    self.assertEqual(err.exception.error_code,'ADMIN_AUTH_FAILED');self.assertNotIn('private',str(err.exception))
            finally: await g.close()

    async def test_business_denial_does_not_refresh_or_replay(self):
        from unittest.mock import AsyncMock
        g=ProfileGateway(GatewaySettings('http://localhost',sid_type='bootstrap',sid_bootstrap_secret='fixture-key'), profile='business')
        try:
            self.assertNotIn('fixture-key', repr(g.settings))
            for action,code in [('task.complete','SESSION_EXPIRED'), ('process.start.check','403')]:
                with patch.object(g,'_issue_sid',AsyncMock(return_value='ordinary')) as issue, \
                     patch.object(g,'_send_cmd_form',AsyncMock(side_effect=AwsGatewayError('rejected',error_code=code))) as send:
                    with self.assertRaises(AwsGatewayError): await g.execute(action_code=action,version='1',arguments={})
                    self.assertEqual((issue.await_count,send.await_count),(1,1))
        finally: await g.close()
