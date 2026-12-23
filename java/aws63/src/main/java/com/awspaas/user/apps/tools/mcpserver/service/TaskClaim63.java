package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.constant.UserTaskRuntimeConst;
import com.actionsoft.bpms.bpmn.engine.model.def.UserTaskModel;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.HistoryTaskInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.sdk.local.api.TaskQueryAPI;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Current user's native worklist only. Claiming a role task and receiving a personal task have different postconditions. */
public final class TaskClaim63 implements McpActionHandler {
    private final PlatformCmdClient api = new PlatformCmdClient();
    @Override public String actionCode() { return "task.claim"; }

    static String command(String operation) {
        switch (operation) {
            case "receive": return "CLIENT_BPM_TASK_RECEIVE_TRANSACT";
            case "claim": return "CLIENT_BPM_TASK_CLAIMTASK";
            case "unclaim": return "CLIENT_BPM_TASK_UNCLAIMTASK";
            default: throw invalid("仅支持 receive、claim、unclaim");
        }
    }

    @Override public Map<String,Object> execute(UserContext user, McpCapabilityDefinition capability, Map<String,Object> input) {
        if (input.size()!=2 || !(input.get("taskInstanceId") instanceof String) || !(input.get("operation") instanceof String))
            throw invalid("仅接受 taskInstanceId 和 operation");
        String id=((String)input.get("taskInstanceId")).trim(), op=(String)input.get("operation");
        String cmd=command(op), uid=user.getUID();
        if (id.isEmpty()) throw invalid("缺少任务 ID");
        boolean claim="claim".equals(op), receive="receive".equals(op);
        String pid=visible(uid,id,claim).getProcessInstId();
        String key="collaboration:"+pid;
        Semaphore lock=ApplyLocks.acquire(key);
        try {
            TaskInstance t=visible(uid,id,claim);
            if (!pid.equals(t.getProcessInstId())) throw invalid("任务已变化，请重新查询");
            UserTaskModel model=SDK.getRepositoryAPI().getUserTaskModel(t.getProcessDefId(),t.getActivityDefId());
            if (model==null) throw invalid("找不到当前人工节点");
            String node=t.getActivityDefId();
            List<TaskInstance> before=active(pid,node);
            if (before.stream().noneMatch(row -> id.equals(row.getId()))) throw invalid("待办已变化");
            if (receive) {
                if (!model.isClaimTask() || model.getSequential()!=1 || t.getClaimType()!=0 || before.size()<2
                        || before.stream().anyMatch(row -> !Objects.equals(t.getParentTaskInstId(),row.getParentTaskInstId())
                            || row.getState()!=UserTaskRuntimeConst.STATE_TYPE_TRANSACT || row.getClaimType()!=0))
                    throw invalid("仅支持尚未接收的同组个人并签待办");
            } else {
                String role=SDK.getORGAPI().getUser(uid).getRoleId();
                if (model.isClaimTask() || before.size()!=1 || t.getClaimType()!=2 || role==null || role.isEmpty()
                        || !role.equals(t.getClaimResourceId()) || claim!=SDK.getTaskAPI().isClaimTask(t))
                    throw invalid("仅支持本人所属角色的一条共享任务，请核对认领状态");
            }
            api.callEnvelope(user.getSessionId(),cmd,Collections.singletonMap("taskInstId",id));
            List<TaskInstance> after=active(pid,node);
            boolean release="unclaim".equals(op);
            if (after.size()!=1 || !id.equals(after.get(0).getId())
                    || !(release ? empty(after.get(0).getTarget()) : uid.equals(after.get(0).getTarget()))
                    || (receive ? !received(t) : after.get(0).getClaimType()!=2 || !Objects.equals(t.getClaimResourceId(),after.get(0).getClaimResourceId())))
                throw new McpServiceException("TASK_CLAIM_UNVERIFIED","操作后未核实目标状态，请重新查询待办，勿自动重试");
            Map<String,Object> out=new LinkedHashMap<>();
            out.put("verified",true);out.put("operation",op);out.put("taskInstanceId",id);
            out.put("processInstanceId",pid);out.put("nodeTaskCount",after.size());
            return out;
        } finally { ApplyLocks.release(key,lock); }
    }

    private static TaskInstance visible(String uid,String id,boolean claim) {
        TaskQueryAPI query=SDK.getTaskQueryAPI().target(uid).ids(Collections.singletonList(id))
                .userTaskOfWorking().activeTask().filterTrash(true);
        if (claim) query.supportClaimTask(uid);
        List<TaskInstance> rows=query.listPage(0,2);
        if (rows==null || rows.size()!=1) throw invalid("当前账号没有对应待办");
        TaskInstance t=rows.get(0);
        if (!id.equals(t.getId()) || !"userTask".equals(t.getActivityType()) || t.getState()!=UserTaskRuntimeConst.STATE_TYPE_TRANSACT
                || !(claim ? empty(t.getTarget()) : uid.equals(t.getTarget()))) throw invalid("待办归属或状态已变化");
        return t;
    }

    private static List<TaskInstance> active(String pid,String node) {
        List<TaskInstance> rows=SDK.getTaskQueryAPI().processInstId(pid).activityDefId(node).activeTask().filterTrash(true).listPage(0,101);
        if (rows==null || rows.size()>100) throw invalid("无法完整核对节点待办");
        return rows;
    }

    public static void requireReceived(TaskInstance task,UserTaskModel model) {
        if (task.getClaimType()!=0 && empty(task.getTarget())) throw invalid("请先认领共享任务");
        if (model!=null && model.isClaimTask() && model.getSequential()==1 && !received(task))
            throw new McpServiceException("TASK_RECEIVE_REQUIRED","未核实本人已抢先接收，请先核对接收状态");
    }
    private static boolean received(TaskInstance t) {
        List<HistoryTaskInstance> history=SDK.getHistoryTaskQueryAPI().processInstId(t.getProcessInstId())
                .orderByEndTime().desc().listPage(0,100);
        return history!=null && history.stream().anyMatch(h -> t.getActivityDefId().equals(h.getActivityDefId())
                && !empty(t.getParentTaskInstId()) && t.getParentTaskInstId().equals(h.getParentTaskInstId())
                && "delete".equals(h.getControlState()) && ("##ParallelReceiveTask##"+t.getTarget()).equals(h.getDelegateUser()));
    }
    private static boolean empty(String s) {return s==null || s.trim().isEmpty();}
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_TASK_CLAIM",message);}
}
