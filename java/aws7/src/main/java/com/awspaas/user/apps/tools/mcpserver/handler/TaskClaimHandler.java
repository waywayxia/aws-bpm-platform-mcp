package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.constant.UserTaskRuntimeConst;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.HistoryTaskInstance;
import com.actionsoft.bpms.bpmn.engine.model.def.UserTaskModel;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.sdk.local.api.TaskQueryAPI;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;
import java.util.*;

/** Native role claim/unclaim and fixed-person parallel first receive. */
public final class TaskClaimHandler implements McpActionHandler {
    public static final String ACTION="task.claim";
    private static final int NORMAL=UserTaskRuntimeConst.STATE_TYPE_TRANSACT;
    @Override public String actionCode(){return ACTION;}
    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> args){
        String op=required(args,"operation"), id=required(args,"taskInstanceId"), uid=user.getUID();
        if(!Set.of("claim","unclaim","receive").contains(op))throw bad("仅支持claim/unclaim/receive");
        boolean isClaim="claim".equals(op),isReceive="receive".equals(op),isUnclaim="unclaim".equals(op);
        TaskInstance first=visible(uid,id,isClaim);String pid=first.getProcessInstId(),node=first.getActivityDefId();
        try(RuntimeWriteGuard ignored=RuntimeWriteGuard.enter(pid)){
            TaskInstance task=visible(uid,id,isClaim);
            if(!pid.equals(task.getProcessInstId())||!node.equals(task.getActivityDefId()))throw stale();
            UserTaskModel model=SDK.getRepositoryAPI().getUserTaskModel(task.getProcessDefId(),node);
            if(model==null)throw bad("当前人工节点无法读取");
            List<TaskInstance> before=active(pid,node);if(before.stream().noneMatch(t->id.equals(t.getId())))throw stale();
            String resource=task.getClaimResourceId();
            if(isReceive){
                if(!model.isClaimTask()||model.getSequential()!=1||task.getClaimType()!=0||before.size()<2||
                        before.stream().anyMatch(t->t.getClaimType()!=0||t.getState()!=NORMAL||!Objects.equals(t.getParentTaskInstId(),task.getParentTaskInstId())))
                    throw bad("receive仅支持未处理的同组固定人员并签待办");
            }else{
                String uidRole=Optional.ofNullable(SDK.getORGAPI().getUser(uid)).map(u->u.getRoleId()).orElse("");
                if(model.isClaimTask()||model.getSequential()!=-1||before.size()!=1||task.getClaimType()!=2||
                        uidRole.isBlank()||!uidRole.equals(resource)||SDK.getTaskAPI().isClaimTask(task)!=isClaim)
                    throw bad("claim/unclaim仅支持本人所属角色的一条共享任务");
            }
            String cmd=isReceive?"CLIENT_BPM_TASK_RECEIVE_TRANSACT":isClaim?"CLIENT_BPM_TASK_CLAIMTASK":"CLIENT_BPM_TASK_UNCLAIMTASK";
            List<TaskInstance> after;
            try {
                new PlatformCmdClient().callEnvelope(user.getSessionId(),cmd,Map.of("taskInstId",id));
                after=active(pid,node);
            } catch(RuntimeException e) { throw uncertain(); }
            if(isReceive){
                if(after.size()!=1||!id.equals(after.get(0).getId())||!uid.equals(after.get(0).getTarget())||!received(task))throw uncertain();
            }else{
                String target=after.size()==1?Objects.toString(after.get(0).getTarget(),""):"";
                if(after.size()!=1||!id.equals(after.get(0).getId())||!(isUnclaim?target.isBlank():uid.equals(target))||
                        after.get(0).getClaimType()!=2||!Objects.equals(resource,after.get(0).getClaimResourceId()))throw uncertain();
            }
            return Map.of("verified",true,"operation",op,"processInstanceId",pid,"taskInstanceId",id,"nodeTaskCount",after.size());
        }
    }
    static void receiveGuard(TaskInstance task,UserTaskModel model){
        if(task.getClaimType()!=0&&Objects.toString(task.getTarget(),"").isBlank())throw bad("请先认领角色共享任务");
        if(model.isClaimTask()&&model.getSequential()==1&&!received(task))throw new McpServiceException("TASK_RECEIVE_REQUIRED","并签任务尚未抢先接收");
    }
    private static TaskInstance visible(String uid,String id,boolean includeClaimable){
        TaskQueryAPI q=SDK.getTaskQueryAPI().target(uid).ids(Collections.singletonList(id)).userTaskOfWorking().activeTask().filterTrash(true);
        if(includeClaimable)q=q.supportClaimTask(uid);
        List<TaskInstance> rows=q.listPage(0,2);
        if(rows==null||rows.size()!=1)throw bad("当前账号没有此普通待办或角色可认领任务");
        TaskInstance t=rows.get(0);
        if(!id.equals(t.getId())||!"userTask".equals(t.getActivityType())||t.getState()!=NORMAL||!empty(t.getDelegateUser())||
                (includeClaimable?!Objects.toString(t.getTarget(),"").isBlank():!uid.equals(t.getTarget())))throw stale();
        return t;
    }
    private static List<TaskInstance> active(String pid,String node){
        List<TaskInstance> rows=SDK.getTaskQueryAPI().processInstId(pid).activityDefId(node).activeTask().filterTrash(true).listPage(0,101);
        if(rows==null||rows.isEmpty()||rows.size()>100)throw stale();return rows;
    }
    private static boolean received(TaskInstance t){
        List<HistoryTaskInstance> rows=SDK.getHistoryTaskQueryAPI().processInstId(t.getProcessInstId()).orderByEndTime().desc().listPage(0,100);
        return rows!=null&&rows.stream().anyMatch(h->t.getActivityDefId().equals(h.getActivityDefId())&&
                !empty(t.getParentTaskInstId())&&t.getParentTaskInstId().equals(h.getParentTaskInstId())&&"delete".equals(h.getControlState())&&
                ("##ParallelReceiveTask##"+t.getTarget()).equals(h.getDelegateUser()));
    }
    private static String required(Map<String,Object> a,String k){Object o=a.get(k);if(!(o instanceof String s)||s.isBlank()||s.length()>64)throw bad(k+"无效");return s.strip();}
    private static boolean empty(String s){return s==null||s.isBlank();}
    private static McpServiceException bad(String s){return new McpServiceException("INVALID_TASK_CLAIM",s);}
    private static McpServiceException stale(){return new McpServiceException("STALE_TASK_CLAIM","待办状态或归属已变化，请刷新后重试");}
    private static McpServiceException uncertain(){return new McpServiceException("TASK_CLAIM_UNVERIFIED","原生操作已发出但回读不符，请刷新待办，勿盲目重试");}
}
