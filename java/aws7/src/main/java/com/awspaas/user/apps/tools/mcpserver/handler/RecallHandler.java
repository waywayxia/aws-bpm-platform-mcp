package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.HistoryTaskInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.exception.AWSForbiddenException;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;
import java.util.List;
import java.util.Map;

/** Only native worklist operations, on behalf of the calling user. */
public final class RecallHandler implements McpActionHandler {
    public static final String UNDO = "task.undo", REVOKE = "process.revoke";
    private final boolean revoke;
    public RecallHandler(String action) {
        if (!UNDO.equals(action) && !REVOKE.equals(action)) throw new IllegalArgumentException("unknown recall action");
        revoke = REVOKE.equals(action);
    }
    @Override public String actionCode() { return revoke ? REVOKE : UNDO; }

    @Override public Map<String,Object> execute(UserContext user, McpCapabilityDefinition capability, Map<String,Object> args) {
        String reason = reason(args.get("reason"));
        String expected = required(args,"expectedActiveTaskId");
        String oldId = revoke ? null : required(args,"taskInstanceId");
        String id = revoke ? required(args,"processInstanceId") : owned(user.getUID(),oldId,null).getProcessInstId();
        try (RuntimeWriteGuard ignored = RuntimeWriteGuard.enter(id)) {
            ProcessInstance p = SDK.getProcessAPI().getInstanceById(id);
            if (p == null || (revoke && !user.getUID().equals(p.getCreateUser()))) throw denied();
            if (!active(p) || p.isSubProcess() || p.isExistSubProcess())
                throw new McpServiceException("PROCESS_NOT_ACTIVE", "只支持运行中的独立流程实例");
            var def = SDK.getRepositoryAPI().getProcessDefinition(p.getProcessDefId());
            if (def == null || !(revoke ? def.isCancelProcess() : def.isCancelTask())) throw denied();
            current(p, expected,revoke);
            PlatformCmdClient nativeApi = new PlatformCmdClient();
            String command;
            Map<String,String> params;
            String prevActivity;
            if (revoke) {
                var check = nativeApi.callEnvelope(user.getSessionId(),"CLIENT_BPM_TASK_CHECK_OPERATION",
                        Map.of("processInstId",id,"taskInstId","","op","REVOCATION"));
                if (!"ok".equalsIgnoreCase(check.getString("result"))) throw denied();
                command = "CLIENT_BPM_WORKLIST_PROCESS_REVOCATION";
                params = Map.of("processInstId",id,"revocationReason",reason);
                prevActivity = null;
            } else {
                HistoryTaskInstance old = owned(user.getUID(),oldId,id);
                if (!old.isUndo() || !canUndo(oldId))
                    throw new McpServiceException("UNDO_NOT_ALLOWED", "平台不允许收回该已办任务，请核对后续办理状态");
                command = "CLIENT_BPM_WORKLIST_TASK_UNDO";
                params = Map.of("taskInstId",oldId,"undoReason",reason);
                prevActivity = old.getActivityDefId();
            }
            current(SDK.getProcessAPI().getInstanceById(id), expected,revoke);
            try {
                // No retry after dispatch, even if the native response or subsequent read fails.
                nativeApi.callEnvelope(user.getSessionId(), command, params);
                ProcessInstance after = SDK.getProcessAPI().getInstanceById(id);
                TaskInstance next = single(after);
                if (!user.getUID().equals(next.getTarget()) || expected.equals(next.getId())
                        || (prevActivity != null && !prevActivity.equals(next.getActivityDefId()))
                        || !p.getProcessDefId().equals(after.getProcessDefId())
                        || !java.util.Objects.equals(p.getProcessBusinessKey(),after.getProcessBusinessKey()))
                    throw unverified(null);
                return Map.of("verified",true,"processInstanceId",id,"previousActiveTaskId",expected,
                        "taskInstanceId",next.getId(),"activityDefinitionId",next.getActivityDefId());
            } catch (RuntimeException ex) { throw unverified(ex); }
        }
    }
    private static boolean active(ProcessInstance p) {
        return p != null && !p.isEnd() && "active".equals(p.getControlState());
    }
    private static TaskInstance single(ProcessInstance p) {
        if (!active(p)) throw stale();
        String id = p.getId();
        List<TaskInstance> rows = SDK.getTaskQueryAPI().processInstId(id).activeTask().filterTrash(true).listPage(0,2);
        if (rows == null || rows.size() != 1 || SDK.getProcessAPI().getCountOfActiveTaskById(id,false) != 1) throw stale();
        TaskInstance t = rows.get(0);
        if (!"userTask".equals(t.getActivityType()) || t.getEndTime()!=null
                || t.getState()!=com.actionsoft.bpms.bpmn.constant.UserTaskRuntimeConst.STATE_TYPE_TRANSACT
                || t.getClaimType()!=0 || t.getTarget()==null || t.getTarget().isBlank()
                || (t.getDelegateUser()!=null && !t.getDelegateUser().isBlank())) throw stale();
        // A multi-instance node with one remaining reviewer is still a multi-instance node.
        var model=SDK.getRepositoryAPI().getUserTaskModel(t.getProcessDefId(),t.getActivityDefId());
        if (model==null || model.getSequential()!=-1 || model.isClaimTask()) throw stale();
        return t;
    }
    private static void current(ProcessInstance p,String expected,boolean revoke) {
        if (revoke && active(p)) {
            var tasks=SDK.getTaskQueryAPI().processInstId(p.getId()).activeTask().listPage(0,2);
            if (tasks!=null && tasks.size()==1) {
                TaskInstance t=tasks.get(0);
                if (expected.equals(t.getId()) && "catchEvent".equals(t.getActivityType()) && "signal".equals(t.getExt1())
                        && p.getId().equals(t.getExt3()) && t.getExt2()!=null && !t.getExt2().isBlank() && t.getEndTime()==null) return;
            }
        }
        if (!expected.equals(single(p).getId())) throw stale();
    }
    private static boolean canUndo(String id) {
        try { return SDK.getTaskAPI().isUndoTask(id); }
        catch (RuntimeException ex) {
            for (Throwable cause=ex; cause!=null; cause=cause.getCause()) {
                if (cause instanceof AWSForbiddenException) return false;
            }
            throw new McpServiceException("UNDO_CHECK_FAILED", "无法确认平台收回资格，请先回读",ex);
        }
    }
    private static HistoryTaskInstance owned(String uid,String id,String instanceId) {
        HistoryTaskInstance h = SDK.getHistoryTaskQueryAPI().detailById(id);
        if (h == null || !uid.equals(h.getTarget()) || (instanceId!=null && !instanceId.equals(h.getProcessInstId()))
                || !"userTask".equals(h.getActivityType()) || !"complete".equals(h.getControlState())) throw denied();
        // Delegated handling is not part of this contract. The original handler must be certain.
        if (h.getDelegateUser()!=null && !h.getDelegateUser().isBlank()) throw denied();
        return h;
    }
    static String reason(Object value) {
        if (!(value instanceof String text) || text.isBlank() || text.length()>200 || text.matches("(?s).*[<>&\\p{Cntrl}].*"))
            throw new McpServiceException("INVALID_ARGUMENT","原因须为不超过 200 字的单行纯文本");
        return text.strip();
    }
    private static String required(Map<String,Object> args,String key) {
        if (!(args.get(key) instanceof String text) || text.isBlank() || text.length()>64)
            throw new McpServiceException("INVALID_ARGUMENT", key + " 无效");
        return text.strip();
    }
    private static McpServiceException denied() { return new McpServiceException("RECALL_FORBIDDEN","请核对操作人、流程开关和原已办任务"); }
    private static McpServiceException stale() { return new McpServiceException("STALE_ACTIVE_TASK","待办已变化或不是唯一普通人工待办，请重新查询"); }
    private static McpServiceException unverified(RuntimeException cause) {
        return new McpServiceException("RECALL_NOT_VERIFIED","已尝试原生操作，但未确认新待办。先回读实例和正式记录，勿自动重试",cause);
    }
}
