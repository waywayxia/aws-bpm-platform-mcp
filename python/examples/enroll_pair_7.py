"""Interactive enrollment for two distinct ordinary users. Explicit alias and actor checks."""
import argparse
import asyncio
import getpass
import json
import logging
import sys
import warnings

import instance_7 as channel
from instance_7 import f, registered


async def verify_actor(instance, alias, expected):
    async with Session(instance,alias) as client:
        await client._get_sid()
        return client.actor == expected


class Session(channel.Ordinary):
    async def __aenter__(self):
        return self

    async def __aexit__(self,*args):
        await self.close()


async def register(instance, alias, uid):
    print('\n', '复核员' if alias=='reviewer' else '填报员',alias,'→',uid,flush=True)
    channel.guard(instance)
    exists=registered(instance,alias)
    if exists and await verify_actor(instance,alias,uid):
        print('已核对，保留现有登记')
        return
    if exists:
        f.require(alias=='submitter' and registered(instance,'reviewer'), '已有其他身份，请先单独核对别名')
        f.require(f.prompt('当前别名对应其他账号，回车确认改绑本次填报员，0 取消','UPDATE')=='UPDATE','已取消')
    with warnings.catch_warnings():
        warnings.simplefilter('error',getpass.GetPassWarning)
        password=getpass.getpass('请仅输入上方账号的普通门户密码（不回显）> ')
    async with Session(instance,alias) as client:
        client._sid=await client.authenticate(uid,password)
        f.require(client.actor==uid,'门户账号与预期不符')
        tools=await client.fetch_capabilities()
        tool=tools.by_tool_name('list_my_tasks')
        f.require(tool and tool.action_code=='task.list.mine' and tool.read_only,'缺少只读待办工具')
        page=await client.execute(action_code=tool.action_code,version=tool.version,arguments={'page':1,'pageSize':1})
        f.require('total' in page,'无法读取本人待办')
        f.require(f.prompt('身份验证通过，回车保存 '+alias+'，0 取消','SAVE')=='SAVE','已取消')
        channel.guard(instance)
        channel._backend().set_password(channel.service(instance,alias),channel.ACCOUNT,json.dumps([uid,password]))
    f.require(await verify_actor(instance,alias,uid),'保存后身份未核对成功')
    print('已保存并重新登录核对',alias,flush=True)


async def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--submitter')
    parser.add_argument('--reviewer')
    args=parser.parse_args()
    f.require(sys.stdin.isatty() and sys.stdout.isatty(),'只在本人终端登记')
    channel.business_env()
    instance=f.target()
    f.select_build(instance[0]);f.verify_files(instance[0],f.package())
    print('7.1GA 双人业务登记',f.LOCAL,instance[0])
    print('核对账号后再输入对应密码。先登记复核员，成功后再核对填报员。')
    print('系统钥匙串按实例与别名保存，共享解释器的其他程序也可能读取该项。Ctrl+C 可取消。')
    submitter=(args.submitter or input('填报员账号 > ')).strip()
    reviewer=(args.reviewer or input('复核员账号 > ')).strip()
    f.require(all(v and v.isprintable() and v.casefold()!='admin' for v in (submitter,reviewer))
              and submitter.casefold()!=reviewer.casefold(),'需要两个不同的普通门户账号')
    await register(instance,'reviewer',reviewer)
    await register(instance,'submitter',submitter)
    print('双人登记核验完成，已打开的旧连接需重启。')


if __name__=='__main__':
    logging.disable(logging.CRITICAL)
    try:
        asyncio.run(main())
    except (EOFError,KeyboardInterrupt):
        raise SystemExit('已取消') from None
    except f.Stop as err:
        raise SystemExit(str(err)) from None
    except Exception:
        raise SystemExit('核验未通过，停止后续登记。请先核对门户登录和钥匙串权限。') from None
