"""Resolve one local test workflow's business connections. Does not submit or claim work."""
import argparse
import asyncio
from contextlib import AsyncExitStack
import json
import logging
from pathlib import Path
import re
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
import instance_7 as channel
from instance_7 import f

DEFAULT = Path.home()/'.local/share/aws-bpm-platform/roles-7.json'


class RoutingError(Exception):
    pass


def require(ok, code):
    if not ok:
        raise RoutingError(code)


def unique(pairs):
    require(len(dict(pairs))==len(pairs),'DUPLICATE_KEY')
    return dict(pairs)


def valid_id(value):
    return isinstance(value,str) and bool(re.fullmatch('[A-Za-z0-9_.-]{1,128}',value))


def choose(config, instance, name):
    require(set(config)=={'instances'} and isinstance(config['instances'],dict),'INVALID_CONFIG')
    key=f.item_for(instance).name
    require(key in config['instances'],'INSTANCE_NOT_CONFIGURED')
    env=config['instances'][key]
    require(set(env)=={'accounts','flows'} and isinstance(env['accounts'],dict) and
            isinstance(env['flows'],dict) and valid_id(name) and name in env['flows'],'FLOW_NOT_CONFIGURED')
    flow=env['flows'][name]
    require(set(flow)=={'processDefId','starter','nodes'} and valid_id(flow['processDefId']) and
            isinstance(flow['nodes'],dict) and flow['nodes'],'INVALID_FLOW')
    users=set()
    for alias,account in env['accounts'].items():
        channel.service(instance,alias)
        require(alias!='inspect' and set(account)=={'uid','role'} and valid_id(account['uid']) and
                account['uid'].casefold()!='admin' and isinstance(account['role'],str) and
                0<len(account['role'])<=48 and account['role'].isprintable(),'INVALID_ACCOUNT')
        require(account['uid'].casefold() not in users,'DUPLICATE_ACTOR')
        users.add(account['uid'].casefold())
    aliases={flow['starter']}
    for node,group in flow['nodes'].items():
        require(valid_id(node) and isinstance(group,list) and group and len(set(group))==len(group),'INVALID_NODE')
        aliases.update(group)
    require(aliases <= env['accounts'].keys() and len(aliases)<=20,'UNMAPPED_ACTOR')
    return flow,{alias:env['accounts'][alias] for alias in sorted(aliases)}


def inventory(instance, accounts):
    return [{'alias':a,'role':entry['role'],'connection':'bpm7_'+a,
             'registered':channel.registered(instance,a)} for a,entry in accounts.items()]


async def connect(stack,alias):
    args=['-E','-s',str(Path(__file__).with_name('instance_7.py').resolve()),'--business',alias]
    streams=await stack.enter_async_context(stdio_client(StdioServerParameters(command=sys.executable,args=args)))
    session=await stack.enter_async_context(ClientSession(*streams))
    await session.initialize()
    tools={t.name:t for t in (await session.list_tools()).tools}
    require({'check_start_permission','list_my_tasks','get_process_status','complete_task'}<=tools.keys()
            and not {'app_get','model_apply'} & tools.keys(),'CHECK_BUSINESS_CHANNEL')

    async def read(name,**kwargs):
        require(name in ('aws_gateway_status','check_start_permission','list_my_tasks','get_process_status')
                and tools[name].annotations.readOnlyHint and not tools[name].annotations.destructiveHint,'NOT_READ_ONLY')
        result=await session.call_tool(name,kwargs)
        require(not result.isError,'READ_FAILED')
        return result.structuredContent or json.loads(result.content[0].text)
    require((await read('aws_gateway_status'))['connected'],'CHECK_BUSINESS_LOGIN')
    return read


async def inbox(read, iid, pid):
    tasks={}
    expected=None
    for page in range(1,21):
        batch=await read('list_my_tasks',processInstanceId=iid,page=page,pageSize=50,includeClaimable=True)
        if expected is None:
            expected=batch['total']
        require(batch['total']==expected and batch['page']==page,'TASKS_CHANGED')
        for item in batch['items']:
            tid=item['taskInstanceId']
            require(valid_id(tid) and item['processInstanceId']==iid and item['processDefinitionId']==pid
                    and tid not in tasks,'TASKS_CHANGED')
            tasks[tid]=item
        if len(tasks)==expected:
            return tasks
        require(batch['items'] and len(tasks)<expected,'TASKS_CHANGED')
    raise RoutingError('INCOMPLETE_INBOX')


def decide(flow,accounts,boxes,state,iid):
    require(state['processInstanceId']==iid and state['processDefinitionId']==flow['processDefId'],'WRONG_PROCESS')
    require(not state['exception'],'PROCESS_EXCEPTION')
    active={t['taskInstanceId']:t for t in state['tasks']}
    count=state['activeTaskCount']
    require(type(count) is int and count>=0 and len(active)==len(state['tasks']),'TASKS_CHANGED')
    # A hidden signal subscription counts as an engine task, but is not a user task.
    if not state['ended'] and not active and count and not any(boxes.values()):
        return {'status':'WAITING','engineTaskCount':count,'visibleTaskCount':0}
    require(len(active)==count,'TASKS_CHANGED')
    require(all(set(box)<=active.keys() for box in boxes.values()),'TASKS_CHANGED')
    if state['ended']:
        require(not active,'TASKS_CHANGED')
        return {'status':'ENDED','controlState':state['controlState']}
    if not active:
        return {'status':'WAITING'}
    matches=[]
    for tid,task in active.items():
        node=task['activityDefinitionId']
        require(node in flow['nodes'],'UNMAPPED_NODE')
        holders=[a for a,box in boxes.items() if tid in box]
        require(holders,'NO_MATCHING_INBOX')
        for alias in holders:
            entry=boxes[alias][tid]
            require(entry['activityDefinitionId']==node,'TASKS_CHANGED')
            require(entry.get('claimable') is False and entry.get('claimType')!=2,'CLAIM_REVIEW')
            require(entry['state']==task['state']==1,'WAITING_OR_SPECIAL_TASK')
        require(len(holders)==1,'AMBIGUOUS_TASK')
        alias=holders[0]
        require(alias in flow['nodes'][node] and accounts[alias]['uid']==task['target'],'ROLE_MISMATCH')
        matches.append(dict(alias=alias,connection='bpm7_'+alias,activityDefinitionId=node,taskInstanceId=tid))
    if len(matches)>1:
        return {'status':'MULTIPLE_TASKS','candidates':matches}
    return dict(status='MATCHED',**matches[0])


async def route(flow,accounts,reads,iid=None):
    pid=flow['processDefId']
    for alias,account in accounts.items():
        identity=await reads[alias]('check_start_permission',processDefId=pid)
        require(identity.get('uid')==account['uid'] and identity.get('processDefId')==pid,'IDENTITY_MISMATCH')
        if alias==flow['starter'] and not iid:
            require(identity['canStart'] and identity.get('versionMatched') is True,'CANNOT_START')
    if iid is None:
        return dict(status='START_READY',alias=flow['starter'],connection='bpm7_'+flow['starter'])
    require(valid_id(iid),'INVALID_INSTANCE')
    boxes={a:await inbox(read,iid,pid) for a,read in reads.items()}
    state=await reads[flow['starter']]('get_process_status',processInstanceId=iid)
    result=decide(flow,accounts,boxes,state,iid)
    if result['status']=='WAITING' and result.get('engineTaskCount'):
        after=await reads[flow['starter']]('get_process_status',processInstanceId=iid)
        require(decide(flow,accounts,boxes,after,iid)==result,'TASKS_CHANGED')
    if result['status']=='MATCHED':
        alias=result['alias']
        boxes[alias]=await inbox(reads[alias],iid,pid)
        after=await reads[flow['starter']]('get_process_status',processInstanceId=iid)
        require(decide(flow,accounts,boxes,after,iid)==result,'TASKS_CHANGED')
    return result


async def main(args):
    instance=f.target()
    config=json.loads(args.config.read_text(encoding='utf8'),object_pairs_hook=unique)
    flow,accounts=choose(config,instance,args.flow)
    entries=inventory(instance,accounts)
    if args.inventory:
        return {'status':'INVENTORY','instances':len(config['instances']),'accounts':entries,
                'administratorRegistered':f.item_for(instance).registered()}
    missing=[i['alias'] for i in entries if not i['registered']]
    if missing:
        return {'status':'ENROLL_REQUIRED','missing':missing,'entry':'7平台业务账号.command'}
    require(args.instance is None or valid_id(args.instance),'INVALID_INSTANCE')
    channel.business_env()
    f.select_build(instance[0]);f.verify_files(instance[0],f.package())
    async with AsyncExitStack() as stack:
        reads={}
        for alias in accounts:
            channel.guard(instance)
            reads[alias]=await connect(stack,alias)
        try:
            result=await route(flow,accounts,reads,args.instance)
        except RoutingError as exc:
            return {'status':str(exc)}
        channel.guard(instance)
        return result


if __name__=='__main__':
    logging.disable(logging.CRITICAL)
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,default=DEFAULT)
    parser.add_argument('--flow',required=True)
    mode=parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--inventory',action='store_true')
    mode.add_argument('--start',action='store_true')
    mode.add_argument('--instance')
    args=parser.parse_args()
    try:
        report=asyncio.run(asyncio.wait_for(main(args),180))
    except RoutingError as exc:
        report={'status':str(exc)}
    except Exception:
        report={'status':'CHECK_INSTANCE_CONFIG_OR_LOGIN'}
    print(json.dumps(report,ensure_ascii=False))
    sys.exit(0 if report['status'] in ('INVENTORY','START_READY','MATCHED','ENDED') else 2)
