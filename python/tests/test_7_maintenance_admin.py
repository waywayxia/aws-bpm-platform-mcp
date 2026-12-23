import os
import sys
from pathlib import Path
from types import SimpleNamespace
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch
from urllib.parse import parse_qs
import httpx
sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'examples'))
from check_7_maintenance import check, main
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.profiles import DEFINITIONS_CMD, DIAGNOSTIC_SEED_CMD, local_maintenance
from query_7_diagnostics import query


class MaintenanceTests(IsolatedAsyncioTestCase):
    issuer = dict(AWS_MCP_ADMIN_SID_URL='https://issuer.example.test/management',
                  AWS_MCP_ADMIN_BASIC_USER='fixture', AWS_MCP_ADMIN_BASIC_PASSWORD='fixture-only')

    async def test_missing_or_ordinary(self):
        for env in ({}, {'AWS_MCP_SID':'ordinary'}, {'AWS_MCP_SID':'ordinary','AWS_MCP_ADMIN_SID':'ordinary'},
                    {**self.issuer,'AWS_MCP_ADMIN_SID':'mixed'}):
            with patch.dict(os.environ,env,clear=True):
                self.assertEqual((await main())['status'],'ADMIN_CONFIG_UNAVAILABLE')

    async def test_issuer_preview_renew_once(self):
        calls=[]
        def respond(request):
            calls.append(request.url.host)
            if request.url.host=='issuer.example.test':
                self.assertIn('authorization',request.headers)
                return httpx.Response(200,json={'result':'ok','data':{'sid':'fixture-'+str(len(calls))}})
            self.assertEqual(request.url.host,'127.0.0.1')
            self.assertNotIn('authorization',request.headers)
            params=parse_qs(request.content.decode())
            if len(calls)==2:
                return httpx.Response(200,json={'result':'error','errorCode':'SESSION_EXPIRED'})
            if len(calls)==4:
                self.assertEqual(params['action'],['sync_preview'])
                data=dict(activeCount=1,previewId='p',added=['diagnostic.transaction.snapshot'],
                          changed={},disabled=['app.plugin_listener.set'],onlyPublished=[])
            else:
                data={'version':'v','capabilities':[dict(actionCode='app.plugin_listener.get',toolName='get',
                      description='fixture',inputSchema={'type':'object'})]}
            return httpx.Response(200,json={'result':'ok','data':data})
        real=httpx.AsyncClient
        with patch.dict(os.environ,self.issuer,clear=True), patch('httpx.AsyncClient',side_effect=lambda **kw: real(**{**kw,'transport':httpx.MockTransport(respond)})):
            status=await main()
        self.assertEqual(status['status'],'ADMIN_PREVIEW_VERIFIED')
        self.assertEqual(set(status['tools'].values()),{'PUBLISHED','DISABLED','NOT_PUBLISHED'})
        self.assertEqual(len(calls),5)

    async def test_writes_and_denials(self):
        for cmd,params in [(DEFINITIONS_CMD,dict(action='sync_apply',confirm='SYNC_SELECTED_TOOLS',previewId='p',actionCodes='x')),
                           (DIAGNOSTIC_SEED_CMD,dict(confirm='SEED_DIAGNOSTIC_TOOLS'))]:
            with patch.dict(os.environ,self.issuer,clear=True):
                client=local_maintenance(write_cmd=cmd)
            try:
                with patch.object(client,'_issue_sid',AsyncMock(return_value='fixture')), patch.object(client,'_send_cmd_form',AsyncMock(side_effect=AwsGatewayError('expired',error_code='SESSION_EXPIRED'))) as send:
                    with self.assertRaises(AwsGatewayError): await client._request_cmd(cmd,params)
                    self.assertEqual(send.await_count,1)
            finally: await client.close()
        with patch.dict(os.environ,{'AWS_MCP_ADMIN_SID':'fixture'},clear=True):
            client=local_maintenance()
        try:
            with patch.object(client,'_send_cmd_form',AsyncMock()) as send:
                with self.assertRaises(AwsGatewayError): await client._request_cmd(cmd,params)
                with self.assertRaises(AwsGatewayError): await client.execute(action_code='app.restart',version='1',arguments={})
                send.assert_not_called()
        finally: await client.close()

    async def test_forbidden_never_claims_success(self):
        with patch.dict(os.environ,{'AWS_MCP_ADMIN_SID':'fixture'},clear=True), patch('httpx.AsyncClient.request',side_effect=AsyncMock(return_value=httpx.Response(403,request=httpx.Request('POST','http://127.0.0.1')))) as send:
            self.assertEqual((await main())['status'],'FORBIDDEN')
            self.assertEqual(send.await_count,1)

    async def test_query_and_redaction(self):
        client=AsyncMock();client._sid='fixture-session'
        client.fetch_capabilities.return_value=SimpleNamespace(capabilities=[SimpleNamespace(action_code='diagnostic.transaction.snapshot',version='1',read_only=True,destructive=False)])
        client.execute.return_value={'text':'fixture-session'}
        with patch('query_7_diagnostics.local_maintenance',return_value=client):
            with self.assertRaises(ValueError): await query('https://example.test',None,'transactions',{})
            text=await query('http://localhost:8088',None,'transactions',{})
            self.assertEqual(text,{'text':'[REDACTED]'})
            client.close.assert_awaited_once()
