import asyncio
import json
import os
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs

import httpx
from cryptography.hazmat.primitives.asymmetric import rsa
from aws_dynamic_mcp.aws_gateway import AwsGatewayError
from aws_dynamic_mcp.cli import parser, build_server
from aws_dynamic_mcp.profiles import local_maintenance, remote_admin, DEFINITIONS_CMD


class ConsoleAdminTests(unittest.IsolatedAsyncioTestCase):
    local = {'AWS_MCP_ADMIN_USER': 'fixture', 'AWS_MCP_ADMIN_PASSWORD': 'fixture-secret'}
    remote = {'AWS_MCP_REMOTE_STAGE_URL': 'https://stage.example.test',
              'AWS_MCP_REMOTE_STAGE_ADMIN_USER': 'fixture2', 'AWS_MCP_REMOTE_STAGE_ADMIN_PASSWORD': 'remote-only'}

    @classmethod
    def setUpClass(cls):
        cls.public = rsa.generate_private_key(public_exponent=65537, key_size=2048).public_key()

    def wire(self, replies, *, login_failure=None, redirect=False):
        self.logins=[]
        self.commands=[]
        self.keys=[]
        def respond(request):
            root='https://stage.example.test' if request.url.host=='stage.example.test' else 'http://127.0.0.1:8088'
            self.assertNotIn('authorization',request.headers)
            self.assertNotIn('cookie',request.headers)
            if request.method=='GET':
                self.assertEqual(str(request.url),root+'/commons/js/rsa/rsa.pwd.public.js')
                self.keys.append(root)
                if redirect: return httpx.Response(302,headers={'location':'https://other.example.test/'})
                return httpx.Response(200,text=f'var rsa_n="{self.public.public_numbers().n:x}";')
            self.assertEqual(str(request.url),root+'/r/jd')
            form={k:v[0] for k,v in parse_qs(request.content.decode()).items()}
            if form['cmd']=='CONSOLE_ADMIN_LOGIN':
                self.assertEqual(request.headers['origin'],root)
                self.assertEqual(request.headers['referer'],root+'/')
                self.assertEqual(form['userid'],'fixture2' if root.startswith('https') else 'fixture')
                self.assertEqual(form['pwdEncode'],'RSA')
                self.assertEqual(len(bytes.fromhex(form['pwd'])),256)
                self.assertNotIn('sid',form)
                self.logins.append(root)
                return httpx.Response(200,json=login_failure or {'result':'ok','data':{'sid':'test-'+str(len(self.logins))}},headers={'set-cookie':'fixture=only'})
            self.commands.append(form['sid'])
            return httpx.Response(200,json=replies.pop(0))
        real=httpx.AsyncClient
        return patch('httpx.AsyncClient',side_effect=lambda **kw:real(**{**kw,'transport':httpx.MockTransport(respond)}))

    async def test_concurrent_login_and_read_expiry(self):
        replies=[{'result':'error','errorCode':'SESSION_EXPIRED'},{'result':'ok','data':{'activeCount':39}}]
        with patch.dict(os.environ,self.local,clear=True), self.wire(replies):
            c=local_maintenance()
            try:
                self.assertNotIn('fixture-secret',repr(c.settings))
                await asyncio.gather(*(c._get_sid() for _ in range(4)))
                self.assertEqual(len(self.logins),1)
                data=await c._request_cmd(DEFINITIONS_CMD,{'action':'sync_preview'})
                self.assertEqual(data['activeCount'],39)
                self.assertEqual(self.commands,['test-1','test-2'])
            finally: await c.close()
            self.assertIsNone(c._sid)
            self.assertIsNone(c._console_password)

    async def test_remote_only_uses_target_account(self):
        with patch.dict(os.environ,{**self.local,**self.remote},clear=True), self.wire([{'result':'ok','data':{'active':True}}]):
            c=remote_admin('STAGE',profile='app-admin')
            try:
                await c.execute(action_code='app.get',version='1',arguments={'appId':'fixture'})
                self.assertEqual(self.logins,['https://stage.example.test'])
            finally: await c.close()

    async def test_no_retry_for_failure_or_challenge(self):
        for body in ({'result':'warning','msg':'private'},{'result':'error','msg':'private'},
                     {'result':'ok','data':{'challenge':True,'sid':'pending'}},{'result':'ok','data':{'sid':'ordinary'}}):
            with patch.dict(os.environ,{**self.local,'AWS_MCP_SID':'ordinary'},clear=True), self.wire([],login_failure=body):
                c=local_maintenance()
                try:
                    for _ in range(2):
                        with self.assertRaises(AwsGatewayError) as error: await c.fetch_capabilities()
                        self.assertEqual(error.exception.error_code,'ADMIN_AUTH_FAILED')
                        self.assertNotIn('private',str(error.exception))
                    self.assertEqual(len(self.logins),1)
                    self.assertFalse(self.commands)
                finally: await c.close()

    async def test_no_cross_site_redirect(self):
        with patch.dict(os.environ,self.local,clear=True), self.wire([],redirect=True):
            c=local_maintenance()
            try:
                with self.assertRaises(AwsGatewayError): await c.fetch_capabilities()
                self.assertFalse(self.logins)
            finally: await c.close()

    async def test_no_replay_of_write_or_permission_denial(self):
        for action,code in [('app.restart','SESSION_EXPIRED'),('app.get','FORBIDDEN')]:
            with patch.dict(os.environ,self.remote,clear=True), self.wire([{'result':'error','errorCode':code}]):
                c=remote_admin('STAGE',profile='app-admin')
                try:
                    with self.assertRaises(AwsGatewayError): await c.execute(action_code=action,version='1',arguments={})
                    self.assertEqual(self.commands,['test-1'])
                    self.assertEqual(len(self.logins),1)
                finally: await c.close()

    async def test_configuration_isolation(self):
        for env in ({**self.local,'AWS_MCP_ADMIN_SID':'mixed'}, {**self.local,'AWS_MCP_ADMIN_PASSWORD':''},
                    {**self.local,'AWS_MCP_ADMIN_BASIC_USER':'mixed'}):
            with patch.dict(os.environ,env,clear=True):
                with self.assertRaises(ValueError): local_maintenance()
        with patch.dict(os.environ,{**self.remote,'AWS_MCP_REMOTE_STAGE_ADMIN_SID':'mixed'},clear=True):
            with self.assertRaises(ValueError): remote_admin('STAGE',profile='app-admin')
        for env in (self.local,self.remote):
            with patch.dict(os.environ,{**env,'AWS_MCP_GATEWAY_URL':'http://localhost','AWS_MCP_SID_TYPE':'bootstrap','AWS_MCP_SID_BOOTSTRAP_SECRET':'test'},clear=True):
                with self.assertRaises(SystemExit): build_server(parser().parse_args(['--profile','business','--transport','stdio']))
