"""Local 7.1GA stdio. Use a fixed modeler or a single enrolled ordinary alias per process."""
import argparse
import asyncio
import getpass
import json
import logging
import os
import re
import sys
import subprocess
import warnings

import first_install_7 as f
from inspect_installed_7 import InstanceInspect
from aws_dynamic_mcp.admin_keychain import _backend
from aws_dynamic_mcp.aws_gateway import AwsGatewayError, GatewaySettings
from aws_dynamic_mcp.console_login import portal_login
from aws_dynamic_mcp.profiles import ADMIN_ENV, ProfileGateway
from aws_dynamic_mcp.server import DynamicMcpServer, ServerSettings

ACCOUNT = 'business-login-v1'


def guard(instance):
    f.require(f.target() == instance, '实例已变化，请重新启动连接')


def service(instance, alias):
    f.require(re.fullmatch(r'[a-z][a-z0-9_-]{0,31}', alias) and alias not in ('admin','local','modeling'),
              '请使用小写英文开头的独立业务别名')
    return 'com.awspaas.mcp7.business:' + f.item_for(instance).name + ':' + alias


def registered(instance, alias):
    result = subprocess.run(['/usr/bin/security','find-generic-password','-a',ACCOUNT,
                             '-s',service(instance,alias)],stdin=subprocess.DEVNULL,
                            stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=5)
    f.require(result.returncode in (0,44),'无法核对钥匙串登记状态')
    return result.returncode == 0


def business_env():
    blocked = set(ADMIN_ENV) | {'AWS_MCP_SID','AWS_MCP_SID_URL','AWS_MCP_SID_BOOTSTRAP_SECRET',
                                'AWS_MCP_SID_BASIC_USER','AWS_MCP_SID_BASIC_PASSWORD','AWS_MCP_GATEWAY_URL'}
    f.require(not any(v for k,v in os.environ.items() if k in blocked or k.startswith('AWS_MCP_REMOTE_')),
              '请使用独立的普通业务进程，不要混入其他认证配置')


class Ordinary(ProfileGateway):
    def __init__(self, instance, alias):
        business_env()
        self.instance = instance
        self.service = service(instance,alias)
        self.actor = None
        self.can_login = True
        super().__init__(GatewaySettings(f.LOCAL,timeout_seconds=45),profile='business')

    def _can_auto_sid(self):
        return self.can_login

    async def logout(self, sid):
        if sid:
            try:
                guard(self.instance)
                await self._client.post(f.LOCAL+'/r/jd',data={'cmd':'CLIENT_USER_INFO_LOGOUT','sid':sid},timeout=5)
            except Exception:
                pass

    async def close(self):
        try:
            await self.logout(self._sid)
        finally:
            self._sid = None
            await super().close()

    async def native(self, sid, cmd):
        guard(self.instance)
        r = await self._client.post(f.LOCAL+'/r/jd',data={'cmd':cmd,'sid':sid},
                                    headers={'Origin':f.LOCAL,'Referer':f.LOCAL+'/','X-Requested-With':'XMLHttpRequest'})
        r.raise_for_status()
        return r.json()

    async def authenticate(self, uid, password):
        f.require(uid and uid.casefold()!='admin' and password and self.actor in (None,uid), '账号不符或别名已变更')
        guard(self.instance)
        sid = await portal_login(f.LOCAL,uid,password)
        try:
            result = await self.native(sid,'CLIENT_USER_INFO_LOAD_USERINFO')
            f.require(result.get('result')=='ok', '无法确认门户身份')
            profile = result['data']['userInfo']
            if isinstance(profile,str):
                profile = json.loads(profile)
            f.require(profile.get('result')=='ok' and profile['data']['userId']==uid, '实际登录身份与登记不一致')
            denied = await self.native(sid,f.ENV)
            f.require(denied.get('result')=='error' and denied.get('errorCode')=='FORBIDDEN',
                      '无法确认普通账号权限，停止登记或连接')
        except Exception:
            await self.logout(sid)
            raise
        self.actor = uid
        return sid

    async def _issue_sid(self):
        self.can_login = False
        guard(self.instance)
        try:
            raw = _backend().get_password(self.service,ACCOUNT)
            if not raw:
                raise ValueError()
            pair = json.loads(raw)
            if not isinstance(pair,list) or len(pair)!=2 or not all(isinstance(v,str) and v for v in pair):
                raise ValueError()
            sid = await self.authenticate(*pair)
        except Exception:
            raise AwsGatewayError('请核对当前实例的业务别名、登录和普通身份',error_code='BUSINESS_AUTH_FAILED') from None
        self.can_login = True
        return sid

    async def _get_sid(self):
        if not self._sid and not self.can_login:
            raise AwsGatewayError('请重新登记并重启此业务进程',error_code='BUSINESS_AUTH_FAILED')
        return await super()._get_sid()

    async def _send_cmd_form(self, form):
        guard(self.instance)
        return await super()._send_cmd_form(form)

    async def execute(self, *, action_code, version, arguments):
        if 'asUser' in arguments:
            raise AwsGatewayError('使用指定业务别名启动独立进程',error_code='PROFILE_FORBIDDEN')
        return await super().execute(action_code=action_code,version=version,arguments=arguments)


async def enroll(instance):
    f.require(sys.stdin.isatty() and sys.stdout.isatty(), '必须在本人终端中登记')
    business_env()
    print('本机 7.1GA', f.LOCAL, instance[0], '\n仅登记普通门户账号。每个别名单独保存，更新后重启对应进程。')
    default='reviewer' if registered(instance,'submitter') and not registered(instance,'reviewer') else 'submitter'
    alias = f.prompt('业务别名，0 退出',default)
    if alias in ('','0'):
        return
    key = service(instance,alias)
    choice = f.prompt('1 登记或更新，2 删除本别名，0 退出','1')
    if choice=='2':
        if input('输入 DELETE 删除当前实例的此别名 > ').strip()=='DELETE':
            guard(instance)
            _backend().delete_password(key,ACCOUNT)
            print('已移除，请关闭此前打开的该业务进程')
        return
    if choice!='1':
        return
    if registered(instance,alias) and input('已有登记，输入 UPDATE 确认覆盖 '+alias+'，回车取消 > ').strip()!='UPDATE':
        return
    user = input('普通门户账号 > ').strip()
    if not user:
        return
    with warnings.catch_warnings():
        warnings.simplefilter('error',getpass.GetPassWarning)
        password = getpass.getpass('门户密码（不回显）> ')
    client = Ordinary(instance,alias)
    try:
        client._sid = await client.authenticate(user,password)
        tools = await client.fetch_capabilities()
        f.require(tools.by_tool_name('list_my_tasks') is not None, '未发布普通办理工具')
        print('身份与通道核对通过。同一 Python 解释器的其他程序也可能读到此项。')
        if f.prompt('回车保存或更新本实例的 '+alias+'，0 取消','SAVE')=='SAVE':
            guard(instance)
            _backend().set_password(key,ACCOUNT,json.dumps([user,password]))
            print('已登记',alias)
    finally:
        await client.close()


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--modeling',action='store_true')
    group.add_argument('--business',metavar='ALIAS')
    group.add_argument('--enroll',action='store_true')
    args = parser.parse_args()
    instance = f.target()
    f.select_build(instance[0])
    f.verify_files(instance[0],f.package())
    if args.enroll:
        return await enroll(instance)
    if args.modeling:
        gateway = InstanceInspect(instance,profile='modeling')
    else:
        gateway = Ordinary(instance,args.business)
    await DynamicMcpServer(gateway,ServerSettings(transport='stdio')).run_stdio()


if __name__ == '__main__':
    logging.disable(logging.CRITICAL)
    try:
        asyncio.run(main())
    except (KeyboardInterrupt,EOFError):
        raise SystemExit('已取消') from None
    except f.Stop as e:
        raise SystemExit(str(e)) from None
    except Exception:
        raise SystemExit('请检查本机实例、钥匙串权限和门户登录状态') from None
