package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.def.UserTaskModel;
import com.actionsoft.bpms.bpmn.engine.model.def.ext.CommentModel;
import com.actionsoft.bpms.bpmn.engine.model.run.TaskCommentTempModel;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.util.Html;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.sdk.local.api.TaskAPI;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.ApplyLocks;
import com.awspaas.user.apps.tools.mcpserver.service.TaskClaim63;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Collections;
import com.actionsoft.bpms.bpmn.constant.UserTaskRuntimeConst;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 暂存审核菜单动作和留言后办理。6.3 引擎识别菜单配置的退回、跳转或终止，办理后须回读实际待办。
 * 本入口不接受任意运行时跳转目标，不处理撤回、加签或转办。
 */
public final class CompleteTaskHandler implements McpActionHandler {

    public static final String ACTION_CODE = "task.complete";
    private static final String LEGACY_DEFAULT_OUTCOME = "同意";
    private static final Set<String> COMPLETING_TASKS = ConcurrentHashMap.newKeySet();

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
        if (!COMPLETING_TASKS.add(taskInstanceId)) {
            throw new McpServiceException("TASK_BUSY", "任务正在办理: " + taskInstanceId);
        }
        try {
            TaskInstance current=SDK.getTaskQueryAPI().detailById(taskInstanceId);
            if (current==null || current.isHistoryTask() || current.getEndTime()!=null)
                throw new McpServiceException("TASK_NOT_FOUND", "任务不存在或已办结: " + taskInstanceId);
            String key="collaboration:"+current.getProcessInstId();
            java.util.concurrent.Semaphore lock=ApplyLocks.acquire(key);
            try { return complete(user, taskInstanceId, payload); }
            finally { ApplyLocks.release(key,lock); }
        } finally {
            COMPLETING_TASKS.remove(taskInstanceId);
        }
    }

    private static Map<String, Object> complete(
            UserContext user, String taskInstanceId, Map<String, Object> payload) {
        TaskInstance task = SDK.getTaskQueryAPI().detailById(taskInstanceId);
        if (task == null || task.isHistoryTask() || task.getEndTime() != null) {
            throw new McpServiceException(
                    "TASK_NOT_FOUND", "任务不存在或已办结: " + taskInstanceId);
        }
        TaskAPI taskApi = SDK.getTaskAPI();
        String outcome = text(payload.get("outcome"));
        if ("userTask".equals(task.getActivityType())) {
            // Verify current ownership or an active platform delegation before staging any comment.
            List<TaskInstance> visible=SDK.getTaskQueryAPI().target(user.getUID()).supportDelegateTask()
                    .processInstId(task.getProcessInstId()).ids(Collections.singletonList(taskInstanceId))
                    .activeTask().userTaskOfWorking().filterTrash(true).listPage(0,2);
            if (visible==null || visible.size()!=1 || !taskInstanceId.equals(visible.get(0).getId()))
                throw new McpServiceException("TASK_NOT_MINE","当前账号没有此直接或代理待办");
            if (task.getState()==UserTaskRuntimeConst.STATE_TYPE_WAIT || task.getState()==UserTaskRuntimeConst.STATE_TYPE_ADHOC)
                throw new McpServiceException("TASK_COLLABORATION_PENDING","等待中或沟通任务请先使用对应的协办动作");
            outcome = stageComment(taskApi, task, outcome, payload);
        } else if (outcome.isEmpty()) {
            outcome = LEGACY_DEFAULT_OUTCOME;
        }
        try {
            taskApi.completeTask(task, user);
        } catch (Exception e) {
            throw new McpServiceException(
                    "TASK_COMPLETE_FAILED", "办理任务失败: " + e.getMessage(), e);
        }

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

    private static String stageComment(
            TaskAPI taskApi, TaskInstance task, String requestedOutcome, Map<String, Object> payload) {
        try {
            TaskCommentTempModel draft = taskApi.getCommentOfTemp(task.getId());
            boolean hasComment = payload.containsKey("comment");
            UserTaskModel model = SDK.getRepositoryAPI().getUserTaskModel(
                    task.getProcessDefId(), task.getActivityDefId());
            TaskClaim63.requireReceived(task,model);
            String draftAction = draft == null ? null : text(draft.getActionName());
            String outcome = choose(model == null ? null : model.getCommentModels(), requestedOutcome,
                    draftAction, text(payload.get("comment")));
            if (draft != null && requestedOutcome.isEmpty() && !hasComment) return outcome;
            String comment = hasComment ? Html.escape(text(payload.get("comment")))
                    : draft == null ? "" : text(draft.getMsg());
            taskApi.setComment(task, outcome, comment);
            return outcome;
        } catch (McpServiceException e) {
            throw e;
        } catch (Exception e) {
            throw new McpServiceException(
                    "TASK_COMMENT_FAILED", "暂存审批意见失败: " + e.getMessage(), e);
        }
    }

    static String choose(List<CommentModel> menus, String requested, String draft, String comment) {
        String defaultName = "";
        boolean hasSpecial = false;
        if (menus != null) for (CommentModel menu : menus) {
            if (menu.isDefault()) defaultName = text(menu.getActionName());
            if (isReturn(menu) || isTerminate(menu)) hasSpecial = true;
        }
        String selected = requested.isEmpty() ? (draft == null ? defaultName : draft) : requested;
        CommentModel found = null;
        if (menus != null) for (CommentModel menu : menus) {
            if (!selected.isEmpty() && selected.equals(text(menu.getActionName()))) {
                if (hasSpecial && found != null) throw new McpServiceException("AMBIGUOUS_TASK_ACTION", "审核菜单名称重复，请核对节点配置");
                found = menu;
            }
        }
        if (found == null && LEGACY_DEFAULT_OUTCOME.equals(requested)) {
            selected = defaultName;
            if (menus != null) for (CommentModel menu : menus) if (menu.isDefault()) found = menu;
        }
        if (hasSpecial && found == null && !selected.isEmpty())
            throw new McpServiceException("INVALID_TASK_ACTION", "该节点含退回或终止动作，outcome 须与审核菜单名称一致");
        if (found!=null && isTerminate(found) && (!selected.equals(requested) || requested.isEmpty() || comment.trim().isEmpty()))
            throw new McpServiceException("TERMINATE_COMMENT_REQUIRED", "终止请显式传审核菜单名 outcome 和非空 comment");
        if (found != null && isReturn(found)) {
            if (!selected.equals(requested) || requested.isEmpty() || comment.trim().isEmpty())
                throw new McpServiceException("RETURN_COMMENT_REQUIRED", "退回请显式传审核菜单名 outcome 和非空 comment");
        }
        return selected;
    }

    private static boolean isTerminate(CommentModel menu) {
        return "TERMINATE_EVENT".equals(text(menu.getActionType()));
    }

    private static boolean isReturn(CommentModel menu) {
        String type = text(menu.getActionType());
        return "JUMP_TO_USERSTART".equals(type) || "BACK_TO_PRE_USERTASK".equals(type) || "JUMP_TO_SPECIFY_USERTASK".equals(type)
                || "JUMP_TO_USERTASK".equals(type);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
