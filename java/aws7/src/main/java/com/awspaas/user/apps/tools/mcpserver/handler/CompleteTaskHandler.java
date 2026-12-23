package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.service.TaskCommentSupport;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.LinkedHashMap;
import java.util.Map;

/** 仅办理本人活动任务。退回上一步和终止必须显式匹配模型菜单并提供意见。 */
public final class CompleteTaskHandler implements McpActionHandler {

    public static final String ACTION_CODE = "task.complete";

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        String taskInstanceId = text(payload.get("taskInstanceId"));
        if (taskInstanceId.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "缺少 taskInstanceId");
        }
        TaskInstance target=SDK.getTaskQueryAPI().detailById(taskInstanceId);
        if(target==null || target.getProcessInstId()==null)
            throw new McpServiceException("TASK_NOT_FOUND","任务不存在");
        String instanceId=target.getProcessInstId();
        try (RuntimeWriteGuard ignored = RuntimeWriteGuard.enter(instanceId)) {
            return complete(user,payload,taskInstanceId,instanceId);
        }
    }

    private static Map<String,Object> complete(UserContext user,Map<String,Object> payload,String taskInstanceId,String instanceId) {
        TaskInstance task=SDK.getTaskQueryAPI().detailById(taskInstanceId);
        if(task==null || !instanceId.equals(task.getProcessInstId()) || task.isHistoryTask() || task.getEndTime()!=null)throw new McpServiceException("TASK_NOT_FOUND","任务不存在或已办结");
        // Check ownership before setComment, not only inside the subsequent completeTask call.
        boolean assigned=SDK.getTaskQueryAPI().processInstId(task.getProcessInstId()).target(user.getUID()).activeTask().list()
                .stream().anyMatch(candidate->taskInstanceId.equals(candidate.getId()));
        if(!assigned)throw new McpServiceException("FORBIDDEN","只能办理当前账号的活动任务");
        java.util.List<TaskCommentSupport.Action> actions=java.util.List.of();
        if("userTask".equals(task.getActivityType())) {
            TaskCollaborateHandler.guardComplete(task.getState());
            var model=SDK.getRepositoryAPI().getUserTaskModel(task.getProcessDefId(),task.getActivityDefId());
            if(model!=null) TaskClaimHandler.receiveGuard(task,model);
            if(model!=null && model.getCommentModels()!=null)actions=model.getCommentModels().stream()
                    .map(action->new TaskCommentSupport.Action(action.getActionName(),action.getActionType(),action.isDefault(),action.getTargetDefId())).toList();
        }
        String outcome=TaskCommentSupport.complete(SDK.getTaskAPI(),task,user,actions,payload);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("taskInstanceId", taskInstanceId);
        result.put("outcome", outcome);
        // 回读：办理后实例到了哪一步
        String processInstId = task.getProcessInstId();
        result.put("processInstanceId", processInstId);
        ProcessInstance instance = processInstId == null
                ? null : SDK.getProcessQueryAPI().detailById(processInstId);
        result.put("state", instance == null ? null : instance.getControlState());
        result.put("tasks", InstanceRuntimeSupport.currentTasks(processInstId));
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
