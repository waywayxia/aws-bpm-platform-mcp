import os
import unittest
from unittest.mock import patch
import httpx
from aws_dynamic_mcp.cli import parser,build_server
from aws_dynamic_mcp.profiles import ProfileGateway
from aws_dynamic_mcp.aws_gateway import AwsGatewayError,GatewaySettings


class InspectTests(unittest.IsolatedAsyncioTestCase):
    async def test_filter_and_direct_calls(self):
        calls=[]
        def handler(req):
            calls.append(req.method)
            if len(calls)>1:return httpx.Response(503)
            items=[dict(actionCode=action,toolName=action.replace('.','_'),description='fixture',inputSchema={'type':'object'},
                        annotations={'readOnlyHint':read,'destructiveHint':destructive,'openWorldHint':world})
                   for action,read,destructive,world in [('model.list',True,False,False),('model.apply',True,False,False),
                       ('app.get',False,False,False),('model.discover',True,True,False),('model.impact',True,False,True),
                       ('diagnostic.log.tail',True,False,False)]]
            return httpx.Response(200,json={'result':'ok','data':{'version':'1','capabilities':items}})
        client=ProfileGateway(GatewaySettings('http://127.0.0.1:8088',sid='fixture'),profile='inspect',transport=httpx.MockTransport(handler))
        async def blocked(action,version='1'):
            with self.assertRaises(AwsGatewayError) as e:await client.execute(action_code=action,version=version,arguments={})
            self.assertEqual(e.exception.error_code,'PROFILE_FORBIDDEN')
        try:
            await blocked('model.list')
            self.assertEqual([x.action_code for x in (await client.fetch_capabilities()).capabilities],['model.list'])
            await blocked('model.apply');await blocked('app.get');await blocked('model.list','2')
            with self.assertRaises(AwsGatewayError):await client._request_cmd('admin_save',{})
            with self.assertRaises(AwsGatewayError):await client.fetch_capabilities()
            await blocked('model.list');self.assertEqual(calls,['POST','POST'])
        finally:await client.close()

    def test_scope(self):
        with patch.dict(os.environ,{'AWS_MCP_ADMIN_SID':'fixture'},clear=True):
            for args in [['--transport','streamable-http'],['--transport','stdio','--remote','TEST7'],['--transport','stdio','--aws-url','https://other.example.test']]:
                with self.assertRaises(SystemExit):build_server(parser().parse_args(['--profile','inspect',*args]))

    async def test_63_requires_explicit_local_context(self):
        flags=['--profile','inspect','--transport','stdio','--aws-url','http://127.0.0.1:8088/portal']
        config={'AWS_MCP_SID_TYPE':'bootstrap','AWS_MCP_SID_BOOTSTRAP_SECRET':'fixture-only'}
        with patch.dict(os.environ,config,clear=True):
            gateway=build_server(parser().parse_args(flags)).gateway
            self.assertEqual(gateway.settings.base_url,'http://127.0.0.1:8088/portal')
            await gateway.close()
        for env in ({}, {**config,'AWS_MCP_ADMIN_KEYCHAIN':'1'}, {**config,'AWS_MCP_CMD_PATH':'/other'}):
            with patch.dict(os.environ,env,clear=True):
                with self.assertRaises(SystemExit):build_server(parser().parse_args(flags))
