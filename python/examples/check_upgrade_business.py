"""Read-only stdio check of a finished build-4 test case with a configured business profile."""
import argparse
import asyncio
import json
import os
from decimal import Decimal
from pathlib import Path
import sys
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


def check(condition, label):
    if not condition:
        raise ValueError(label)


async def verify(client, case):
    tools = {tool.name:tool for tool in (await client.list_tools()).tools}
    names = {'form_runtime_get','form_runtime_save','form_grid_list','form_grid_save','form_grid_remove','dw_query'}
    check(names <= tools.keys() and 'app_get' not in tools, '业务通道工具范围不符')
    check(tools['form_grid_remove'].annotations.destructiveHint, '行移除未标记为破坏性操作')

    async def read(name, **args):
        check(tools[name].annotations.readOnlyHint, '只允许只读复验')
        reply = await client.call_tool(name,args)
        check(not reply.isError, '读取失败 '+name)
        return reply.structuredContent or json.loads(reply.content[0].text)

    status = await read('aws_gateway_status')
    check(status['connected'], '网关未连接')
    state = await read('get_process_status',processInstanceId=case['instance'],includeComments=True)
    check(state['ended'] and state['controlState']=='end' and not state['exception'] and
          not state['tasks'] and not state['activeTaskCount'] and state['processDefinitionId']==case['process'],
          '流程未正常办结')
    check(not state['commentsTruncated'] and state['commentCount']==2 and
          {(i['createUser'],i['message']) for i in state['comments']} == set(case['comments'].items()),
          '正式审批记录不符')
    results = []
    for view in case['views']:
        data = await read('dw_query',dwViewId=view['id'])
        amounts = {r['DOC_NO']:Decimal(str(r['AMOUNT'])) for r in data['items']}
        expected = {key:Decimal(value) for key,value in view['rows'].items()}
        check(amounts==expected and len(amounts)==data['total']==len(data['items']), '台账明细不符')
        total = sum(amounts.values())
        check(all(Decimal(str(data['totals']['AMOUNT'][key]))==total for key in ('sum','total')), '合计不符')
        results.append(dict(rows=len(amounts),total=str(total)))
    return dict(businessTools=status['toolCount'],comments=2,activeTasks=0,views=results)


async def run(case, secret):
    params = StdioServerParameters(command=sys.executable,
        args=['-I','-m','aws_dynamic_mcp','--profile','business','--transport','stdio'],
        env=dict(AWS_MCP_GATEWAY_URL='http://127.0.0.1:8088',AWS_MCP_SID_TYPE='bootstrap',
                 AWS_MCP_SID_BOOTSTRAP_SECRET=secret,LOG_LEVEL='ERROR'))
    async with stdio_client(params) as streams, ClientSession(*streams) as client:
        await client.initialize()
        return await verify(client,case)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scope',type=Path,required=True)
    args = parser.parse_args()
    try:
        case = json.loads(args.scope.read_text(encoding='utf8'))
        print(json.dumps(asyncio.run(run(case,os.environ['AWS_MCP_SID_BOOTSTRAP_SECRET']))))
    except Exception:
        raise SystemExit('复验失败，请核对实例映射、业务身份和台账范围') from None
