"""Local AWS 6.3GA / 7.1GA MCP stdio smoke test. No writes, no task or business payloads printed."""
import argparse,asyncio,json,os,sys
import httpx
from pathlib import Path
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

ROOT=Path(__file__).resolve().parents[1]

async def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version',choices=['63','7'],required=True)
    parser.add_argument("--txguard", action="store_true", help="Also check the optional 7.1 extension")
    parser.add_argument('--installer-keychain', action='store_true', help='Use this Mac’s verified 7.1GA installer instance')
    args=parser.parse_args()
    if args.installer_keychain and args.version != '7':
        parser.error('--installer-keychain requires --version 7')
    command=['-m','aws_dynamic_mcp','--profile','inspect','--transport','stdio']
    env={'PYTHONPATH':str(ROOT/'src'),'LOG_LEVEL':'ERROR'}
    base='http://127.0.0.1:8088'
    if args.version=='63':
        base+='/portal'
    async with httpx.AsyncClient(trust_env=False,timeout=5) as probe:
        if (await probe.get(base+'/')).status_code not in (200,302):
            raise SystemExit('Target context unavailable. Confirm the running version before login.')
    if args.version=='63':
        if not os.getenv('AWS_MCP_SID_BOOTSTRAP_SECRET'):raise SystemExit('Missing 6.3 bootstrap configuration')
        env.update(AWS_MCP_GATEWAY_URL=base,AWS_MCP_SID_TYPE='bootstrap',AWS_MCP_SID_BOOTSTRAP_SECRET=os.environ['AWS_MCP_SID_BOOTSTRAP_SECRET'])
    elif args.installer_keychain:
        command=['-E','-s',str(ROOT/'examples/inspect_installed_7.py')]
    else:
        if os.getenv('AWS_MCP_ADMIN_KEYCHAIN')!='1':raise SystemExit('Select the local administrator Keychain explicitly')
        env.update(AWS_MCP_ADMIN_KEYCHAIN='1')
    params=StdioServerParameters(command=sys.executable,args=command,
        env=env,cwd=str(ROOT))
    async with stdio_client(params) as streams, ClientSession(*streams) as client:
        await client.initialize()
        tools=(await client.list_tools()).tools
        by={t.name:t for t in tools}
        if any(not t.annotations or not t.annotations.readOnlyHint or t.annotations.destructiveHint for t in tools):raise SystemExit('Unexpected annotations')
        async def read(name,**args):
            if name not in by:raise SystemExit('Tool missing: '+name)
            response=await client.call_tool(name,args)
            if response.isError:raise SystemExit('Read failed: '+name)
            return response.structuredContent or json.loads(response.content[0].text)
        status=await read('aws_gateway_status')
        if not status['connected'] or status['toolCount']!=len(by)-1:raise SystemExit('Gateway is not ready')
        app='com.awspaas.user.apps.txguard7' if args.version=='7' and args.txguard else 'com.awspaas.user.apps.tools.mcpserver'
        models=await read('model_list',appId=app,modelType='FORM')
        extra={}
        if args.version=='7':
            result=await read('app_get',appId=app)
            extra=dict(installed=result['installed'],active=result['active'])
            if not result['installed'] or not result['active']:raise SystemExit('Target application is not active')
        if args.version=='7' and args.txguard:
            guard=await read('diagnostic_txguard_rules')
            extra=dict(installed=result['installed'],revision=guard['revision'],activeRules=len(guard['active']))
        print(json.dumps(dict(connected=True,capabilityVersion=status['capabilityVersion'],toolCount=len(by)-1,
            tools=[dict(name=t.name,annotations=t.annotations.model_dump(mode='json'),inputSchema={'required':t.inputSchema.get('required',[])}) for t in tools],formCount=models['count'],**extra)))

if __name__=='__main__':asyncio.run(asyncio.wait_for(main(),90))
