import os
import sys
from pathlib import Path
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch
from urllib.parse import parse_qs
import httpx
sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'examples'))
from aws_dynamic_mcp.profiles import remote_admin, local_maintenance, DIAGNOSTIC_SEED_CMD
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.cli import build_server, parser
from sync_7_tools import sync


class RemoteTests(IsolatedAsyncioTestCase):
    env = dict(AWS_MCP_REMOTE_TEST7_URL='https://test7.example.test', AWS_MCP_REMOTE_TEST7_ADMIN_SID='r7-fixture',
               AWS_MCP_ADMIN_SID='local-fixture', AWS_MCP_SID='business-fixture')

    async def test_routes(self):
        sent=[]
        def respond(request):
            sent.append((str(request.url),parse_qs(request.content.decode())['sid'][0]))
            return httpx.Response(200,json={'result':'ok','data':{'version':'v','capabilities':[]}})
        real=httpx.AsyncClient
        with patch.dict(os.environ,self.env,clear=True), patch('httpx.AsyncClient',side_effect=lambda **kw:real(**{**kw,'transport':httpx.MockTransport(respond)})):
            for client in (local_maintenance(),remote_admin('TEST7',profile='maintenance')):
                try: await client.fetch_capabilities()
                finally: await client.close()
        self.assertEqual(sent,[('http://127.0.0.1:8088/r/jd','local-fixture'),('https://test7.example.test/r/jd','r7-fixture')])

    async def test_no_fallback(self):
        for extra in [dict(AWS_MCP_REMOTE_TEST7_ADMIN_SID=s) for s in ['','local-fixture','business-fixture']]+[dict(AWS_MCP_REMOTE_OTHER_ADMIN_SID='r7-fixture')]:
            with patch.dict(os.environ,{**self.env,**extra},clear=True):
                with self.assertRaises(ValueError): remote_admin('TEST7',profile='maintenance')
        with patch.dict(os.environ,self.env,clear=True):
            for name in ('LOCAL','test','UNKNOWN',''):
                with self.assertRaises(ValueError): remote_admin(name,profile='maintenance')
            with self.assertRaises(ValueError): remote_admin('TEST7',profile='maintenance',write_cmd=DIAGNOSTIC_SEED_CMD)

    async def test_targets(self):
        for url in ('http://test7.example.test','http://127.0.0.1:8088','https://user@x.test','https://x.test/?a=1',
                    'https://x.test/#fragment','https://x.test/portal','https://x.test:0'):
            with patch.dict(os.environ,{**self.env,'AWS_MCP_REMOTE_TEST7_URL':url},clear=True):
                with self.assertRaises(ValueError): remote_admin('TEST7',profile='maintenance')
        with patch.dict(os.environ,{**self.env,'AWS_MCP_REMOTE_TEST7_URL':'http://127.0.0.1:18088'},clear=True):
            client=remote_admin('TEST7',profile='app-admin')
            try:
                self.assertEqual(client.settings.base_url,'http://127.0.0.1:18088')
                with self.assertRaises(AwsGatewayError): await client.execute(action_code='task.complete',version='1',arguments={})
            finally: await client.close()

    async def test_cli(self):
        with patch.dict(os.environ,self.env,clear=True):
            flags=['--profile','app-admin','--transport','stdio','--remote','TEST7']
            server=build_server(parser().parse_args(flags))
            try: self.assertEqual(server.gateway.settings.base_url,self.env['AWS_MCP_REMOTE_TEST7_URL'])
            finally: await server.gateway.close()
            with self.assertRaises(SystemExit): build_server(parser().parse_args(flags+['--aws-url','https://elsewhere.example.test']))
        with patch.dict(os.environ,dict(AWS_MCP_REMOTE_TEST7_ADMIN_SID='fixture',AWS_MCP_GATEWAY_URL='http://localhost',AWS_MCP_SID_TYPE='bootstrap',AWS_MCP_SID_BOOTSTRAP_SECRET='fixture'),clear=True):
            with self.assertRaises(SystemExit): build_server(parser().parse_args(['--profile','business','--transport','stdio']))

    async def test_previews_cannot_cross_targets(self):
        client=AsyncMock();client.settings.base_url='https://first.example.test'
        plan=dict(added=['a'],changed={},disabled=[],onlyPublished=[],previewId='p',activeCount=1,releaseVersion='v')
        client._request_cmd.return_value=plan
        token=(await sync(client,remote='TEST7'))['previewId']
        for name in ('OTHER',None):
            self.assertEqual((await sync(client,['a'],token,name))['status'],'SYNC_STALE')
        client.settings.base_url='https://second.example.test'
        self.assertEqual((await sync(client,['a'],token,'TEST7'))['status'],'SYNC_STALE')
        client.settings.base_url='https://first.example.test'
        result=dict(created=['a'],updated=[],skipped=[],createdRelease=False,resealedChecksum='ok')
        client._request_cmd.side_effect=[plan,result,dict(plan,added=[],activeCount=2)]
        self.assertEqual((await sync(client,['a'],token,'TEST7'))['status'],'VERIFIED')
        self.assertEqual(client._request_cmd.await_args_list[-2].args[1]['previewId'],'p')
