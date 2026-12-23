"""Verify the selected stdio connection by reading model counts or one's own task count."""
import argparse
import asyncio
import json
from pathlib import Path
import sys
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
import first_install_7 as f
from aws_dynamic_mcp.profiles import BUSINESS, MODELING
from instance_7 import business_env


async def check(alias=None):
    if alias is not None:
        business_env()
    root=Path(__file__).resolve().parent
    opts=['--modeling'] if alias is None else ['--business',alias]
    params=StdioServerParameters(command=sys.executable,args=['-E','-s',str(root/'instance_7.py'),*opts],cwd=str(root.parent))
    async with stdio_client(params) as streams, ClientSession(*streams) as client:
        await client.initialize()
        by={t.name:t for t in (await client.list_tools()).tools}
        async def read(name,**kwargs):
            f.require(by[name].annotations.readOnlyHint and not by[name].annotations.destructiveHint,'只允许读取')
            result=await client.call_tool(name,kwargs)
            f.require(not result.isError,'只读请求未通过')
            return result.structuredContent or json.loads(result.content[0].text)
        status=await read('aws_gateway_status')
        f.require(status['connected'] and status['toolCount']==len(by)-1,'网关未连接')
        catalog=json.loads((f.ROOT/'contracts/aws7.json').read_text(encoding='utf8'))
        allowed=MODELING if alias is None else BUSINESS
        expected={k for k,v in catalog.items() if v['action'] in allowed}
        f.require(set(by)-{'aws_gateway_status'}==expected,'工具范围不符')
        for name in expected:
            tool=by[name]
            f.require(tool.annotations.readOnlyHint == catalog[name]['readOnly'] and
                      set(tool.inputSchema.get('required',[]))==set(catalog[name]['required']),'契约不符')
        if alias is None:
            result=await read('model_list',appId=f.APP,modelType='FORM')
            f.require(result['count']>=2,'未读到配置表单')
        else:
            result=await read('list_my_tasks',page=1,pageSize=1)
            f.require('total' in result,'待办读取未确认')
        return {'status':'VERIFIED','profile':'modeling' if alias is None else 'business','tools':len(expected)}


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    group=parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--modeling',action='store_true')
    group.add_argument('--business',metavar='ALIAS')
    args=parser.parse_args()
    try:
        print(json.dumps(asyncio.run(asyncio.wait_for(check(args.business),90))))
    except Exception:
        raise SystemExit('请核对构建 4、实例登记及该通道权限。未提交写入。') from None
