import sys
from pathlib import Path
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'examples'))
import route_7 as r


class RoutingTests(IsolatedAsyncioTestCase):
    def setUp(self):
        self.flow=dict(processDefId='p',starter='one',nodes={'fill':['one'],'check':['two']})
        self.accounts={'one':dict(uid='a',role='填报'),'two':dict(uid='b',role='复核')}
        self.task=dict(activityDefinitionId='check',taskInstanceId='t',state=1,target='b')
        self.item=dict(self.task,processInstanceId='i',processDefinitionId='p',claimType=0,claimable=False)
        self.state=dict(processInstanceId='i',processDefinitionId='p',activeTaskCount=1,ended=False,
                        exception=False,controlState='run',tasks=[self.task])
        self.boxes={'one':{},'two':{'t':self.item}}
        self.instance=(Path('/fixture'),'pid',1)

    def decide(self):
        return r.decide(self.flow,self.accounts,self.boxes,self.state,'i')

    def test_account_mapping(self):
        key=r.f.item_for(self.instance).name
        cfg={'instances':{key:dict(accounts=self.accounts,flows={'example':self.flow})}}
        self.assertEqual(r.choose(cfg,self.instance,'example')[0],self.flow)
        with self.assertRaisesRegex(r.RoutingError,'INSTANCE_NOT_CONFIGURED'):
            r.choose(cfg,(Path('/other'),'pid',2),'example')
        self.accounts['one']['uid']='B'
        with self.assertRaisesRegex(r.RoutingError,'DUPLICATE_ACTOR'):r.choose(cfg,self.instance,'example')

    def test_no_credentials_or_duplicate_keys(self):
        with self.assertRaises(r.RoutingError):r.unique([('uid','a'),('uid','b')])
        self.accounts['one']['secret']='fixture'
        cfg={'instances':{r.f.item_for(self.instance).name:dict(accounts=self.accounts,flows={'test':self.flow})}}
        with self.assertRaises(r.RoutingError):r.choose(cfg,self.instance,'test')

    def test_match(self):
        self.assertEqual(self.decide(),dict(status='MATCHED',connection='bpm7_two',alias='two',activityDefinitionId='check',taskInstanceId='t'))

    def test_parallel_no_single_winner(self):
        self.state['activeTaskCount']=2
        self.state['tasks'].append(dict(self.task,taskInstanceId='u',activityDefinitionId='fill',target='a'))
        self.boxes['one']['u']=dict(self.item,taskInstanceId='u',activityDefinitionId='fill')
        result=self.decide()
        self.assertEqual(result['status'],'MULTIPLE_TASKS')
        self.assertNotIn('alias',result)
        self.assertEqual(len(result['candidates']),2)

    def test_claim_or_wait(self):
        self.item['claimable']=True
        with self.assertRaisesRegex(r.RoutingError,'CLAIM_REVIEW'):self.decide()
        self.item.update(claimable=False,state=4)
        with self.assertRaisesRegex(r.RoutingError,'WAITING'):self.decide()

    def test_duplicate_holder(self):
        self.boxes['one']['t']=self.item
        with self.assertRaisesRegex(r.RoutingError,'AMBIGUOUS_TASK'):self.decide()

    def test_unmapped_and_mismatch(self):
        self.flow['nodes']['check']=['one']
        with self.assertRaisesRegex(r.RoutingError,'ROLE_MISMATCH'):self.decide()
        self.flow['nodes'].clear()
        with self.assertRaisesRegex(r.RoutingError,'UNMAPPED_NODE'):self.decide()

    def test_hidden_subscription_never_selects_a_user(self):
        self.state['tasks']=[]
        with self.assertRaisesRegex(r.RoutingError,'TASKS_CHANGED'):self.decide()
        self.boxes['two'].clear()
        self.assertEqual(self.decide(),dict(status='WAITING',engineTaskCount=1,visibleTaskCount=0))
        self.state['ended']=True
        with self.assertRaisesRegex(r.RoutingError,'TASKS_CHANGED'):self.decide()

    def test_mixed_engine_and_business_activity_still_stops(self):
        self.state['activeTaskCount']=2
        with self.assertRaisesRegex(r.RoutingError,'TASKS_CHANGED'):self.decide()

    def test_empty_inbox_is_not_end(self):
        self.boxes['two'].clear()
        with self.assertRaisesRegex(r.RoutingError,'NO_MATCHING_INBOX'):self.decide()
        self.state.update(activeTaskCount=0,tasks=[])
        self.assertEqual(self.decide()['status'],'WAITING')
        self.state.update(ended=True,controlState='end')
        self.assertEqual(self.decide()['status'],'ENDED')

    async def test_identity_before_selection(self):
        read=AsyncMock(return_value=dict(uid='b',processDefId='p',canStart=True,versionMatched=True))
        with self.assertRaisesRegex(r.RoutingError,'IDENTITY_MISMATCH'):
            await r.route(self.flow,self.accounts,{'one':read,'two':read})
        read.assert_awaited_once_with('check_start_permission',processDefId='p')

    async def test_recheck_after_task_change(self):
        def client(uid):
            async def read(name,**p):
                if name=='check_start_permission':return dict(uid=uid,processDefId='p')
                if name=='get_process_status':return self.state
                self.assertEqual(name,'list_my_tasks')
                items=[self.item] if uid=='b' and not getattr(self,'seen',False) else []
                if items:self.seen=True
                return dict(items=items,total=len(items),page=1)
            return read
        with self.assertRaises(r.RoutingError):
            await r.route(self.flow,self.accounts,{'one':client('a'),'two':client('b')},'i')

    async def test_wrong_instance_or_pagination(self):
        read=AsyncMock(return_value=dict(items=[dict(self.item,processInstanceId='other')],page=1,total=1))
        with self.assertRaisesRegex(r.RoutingError,'TASKS_CHANGED'):await r.inbox(read,'i','p')
        read=AsyncMock(side_effect=[dict(items=[self.item],page=1,total=2),dict(items=[self.item],page=2,total=2)])
        with self.assertRaisesRegex(r.RoutingError,'TASKS_CHANGED'):await r.inbox(read,'i','p')
    async def test_hidden_wait_must_be_stable(self):
        self.state.update(tasks=[],activeTaskCount=1)
        for changed in (False,True):
            after=dict(self.state)
            if changed:after.update(ended=True,activeTaskCount=0,controlState='end')
            states=iter([self.state,after])
            def client(uid):
                async def read(name,**params):
                    if name=='check_start_permission':return dict(uid=uid,processDefId='p')
                    if name=='get_process_status':return next(states)
                    self.assertEqual(name,'list_my_tasks')
                    return dict(total=0,page=1,items=[])
                return read
            reads={'one':client('a'),'two':client('b')}
            if changed:
                with self.assertRaisesRegex(r.RoutingError,'TASKS_CHANGED'):
                    await r.route(self.flow,self.accounts,reads,'i')
            else:
                self.assertEqual((await r.route(self.flow,self.accounts,reads,'i'))['status'],'WAITING')
