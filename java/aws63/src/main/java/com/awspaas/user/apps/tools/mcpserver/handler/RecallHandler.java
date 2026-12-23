package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.HistoryTaskInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.exception.AWSForbiddenException;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.ApplyLocks;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;
import java.util.*;
import java.util.concurrent.Semaphore;

/** 6.3 worklist operations, scoped to a single current task and the original actor. */
public final class RecallHandler implements McpActionHandler {
    public static final String UNDO="task.undo", REVOKE="process.revoke";
    private final boolean revoke;
    public RecallHandler(String action) {
        if (!UNDO.equals(action) && !REVOKE.equals(action)) throw new IllegalArgumentException("unknown action");
        revoke=REVOKE.equals(action);
    }
    @Override public String actionCode() {return revoke?REVOKE:UNDO;}

    @Override public Map<String,Object> execute(UserContext user, McpCapabilityDefinition capability, Map<String,Object> args) {
        String reason=required(args,"reason");
        if (reason.length()>200 || reason.matches("(?s).*[<>\\p{Cntrl}].*"))
            throw new McpServiceException("INVALID_ARGUMENT","请提供不超过200字的单行纯文本原因");
        String oldId=revoke?null:required(args,"taskInstanceId");
        HistoryTaskInstance old=revoke?null:owned(user,oldId,null);
        String id=revoke?required(args,"processInstanceId"):old.getProcessInstId();
        String expected=required(args,"expectedActiveTaskId");
        String key="recall:"+id;
        Semaphore lock=ApplyLocks.acquire(key);
        try {
            ProcessInstance p=SDK.getProcessAPI().getInstanceById(id);
            if (p==null || (revoke && !user.getUID().equals(p.getCreateUser()))) throw denied();
            if (p.isEnd() || !"active".equals(p.getControlState()) || p.isSubProcess() || p.isExistSubProcess())
                throw new McpServiceException("PROCESS_NOT_ACTIVE","仅支持运行中的独立单实例流程");
            ProcessDefinition def=SDK.getRepositoryAPI().getProcessDefinition(p.getProcessDefId());
            if (def==null || !(revoke?def.isCancelProcess():def.isCancelTask())) throw denied();
            verifyCurrent(id,expected);
            PlatformCmdClient api=new PlatformCmdClient();
            Map<String,String> params=new LinkedHashMap<>();
            String command;
            if (revoke) {
                params.put("processInstId",id);params.put("taskInstId","");params.put("op","REVOCATION");
                api.callEnvelope(user.getSessionId(),"CLIENT_BPM_TASK_CHECK_OPERATION",params);
                params.clear();params.put("processInstId",id);params.put("revocationReason",reason);
                command="CLIENT_BPM_WORKLIST_PROCESS_REVOCATION";
            } else {
                String rejection=undoRejection(owned(user,oldId,id),p);
                if (rejection!=null) throw new McpServiceException("UNDO_NOT_ALLOWED",rejection);
                params.put("taskInstId",oldId);params.put("undoReason",reason);
                command="CLIENT_BPM_WORKLIST_TASK_UNDO";
            }
            verifyCurrent(id,expected);
            api.callEnvelope(user.getSessionId(),command,params);
            List<Map<String,Object>> tasks=InstanceRuntimeSupport.currentTasks(id);
            if (tasks.size()!=1 || expected.equals(tasks.get(0).get("taskInstanceId"))
                    || (!revoke && !old.getActivityDefId().equals(tasks.get(0).get("activityDefinitionId")))
                    || !user.getUID().equals(tasks.get(0).get("target")))
                throw new McpServiceException("RECALL_NOT_VERIFIED","请求已发送，新待办未能确认，请先回读实例，勿重复操作");
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("processInstanceId",id);result.put("previousActiveTaskId",expected);
            result.put("taskInstanceId",tasks.get(0).get("taskInstanceId"));
            result.put("activityDefinitionId",tasks.get(0).get("activityDefinitionId"));
            return result;
        } finally {ApplyLocks.release(key,lock);}
    }
    private void verifyCurrent(String id,String expected) {
        List<TaskInstance> active=SDK.getTaskQueryAPI().processInstId(id).activeTask().filterTrash(true).listPage(0,2);
        boolean human=active!=null && active.size()==1 && expected.equals(active.get(0).getId())
                && "userTask".equals(active.get(0).getActivityType());
        boolean signal=false;
        if (revoke && !human) {
            List<TaskInstance> waits=SDK.getTaskQueryAPI().processInstId(id).activityType("catchEvent")
                    .ext1("signal").ext3(id).activeTask().listPage(0,2);
            signal=waits!=null && waits.size()==1 && expected.equals(waits.get(0).getId());
        }
        if ((!human && !signal) || SDK.getProcessAPI().getCountOfActiveTaskById(id,false)!=1)
            throw new McpServiceException("STALE_ACTIVE_TASK","当前待办已变化或存在并行任务，请重新核对");
    }
    static HistoryTaskInstance owned(UserContext user,String taskId,String processId) {
        HistoryTaskInstance h=SDK.getHistoryTaskQueryAPI().detailById(taskId);
        if (h==null || (processId!=null && !processId.equals(h.getProcessInstId())) || !user.getUID().equals(h.getTarget())
                || !"userTask".equals(h.getActivityType()) || !"complete".equals(h.getControlState())) throw denied();
        return h;
    }
    static String undoRejection(HistoryTaskInstance h,ProcessInstance p) {
        if (p.isEnd()) return "流程已结束";
        if (!h.isUndo()) return "当前已办任务不可收回，后续节点可能已办理";
        try {return SDK.getTaskAPI().isUndoTask(h.getId()) ? null : "平台不允许收回该任务";}
        catch (RuntimeException ex) {
            for (Throwable cause=ex;cause!=null;cause=cause.getCause()) {
                if (cause instanceof AWSForbiddenException) return "平台不允许收回，请核对后续任务状态与流程属性";
            }
            throw new McpServiceException("UNDO_CHECK_FAILED","收回资格检查失败，请核对历史任务和平台日志",ex);
        }
    }
    static String required(Map<String,Object> args,String key) {
        Object v=args.get(key);
        if (!(v instanceof String) || v.toString().trim().isEmpty()) throw new McpServiceException("INVALID_ARGUMENT",key+" 不能为空");
        return v.toString().trim();
    }
    private static McpServiceException denied() {return new McpServiceException("RECALL_FORBIDDEN","请核对操作人、流程开关和原已办任务");}
}
