package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.sdk.local.api.TaskQueryAPI;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ListMyTasksHandler implements McpActionHandler {

    public static final String ACTION_CODE = "task.list.mine";

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        int page = intValue(payload.get("page"), 1, "page");
        int requestedPageSize = intValue(payload.get("pageSize"), 20, "pageSize");
        int pageSize = Math.min(requestedPageSize, capability.maxPageSize());
        if (page < 1 || pageSize < 1) {
            throw new McpServiceException("INVALID_ARGUMENT", "page 和 pageSize 必须大于 0");
        }
        // 按实例过滤：验证分支走向时只关心某个实例还停在哪几个节点上。
        String processInstanceId = text(payload.get("processInstanceId"));

        boolean claimable=Boolean.TRUE.equals(payload.get("includeClaimable"));
        boolean delegated=Boolean.TRUE.equals(payload.get("includeDelegated"));
        TaskQueryAPI countQuery = baseQuery(user.getUID(), processInstanceId,delegated,claimable);
        long total = countQuery.count();

        TaskQueryAPI pageQuery = baseQuery(user.getUID(), processInstanceId,delegated,claimable);
        List<TaskInstance> tasks = pageQuery
                .orderByBeginTime()
                .desc()
                .listPage((page - 1) * pageSize, pageSize);

        List<Map<String, Object>> items = new ArrayList<>();
        for (TaskInstance task : tasks) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskInstanceId", task.getId());
            item.put("state",task.getState());
            item.put("claimType",task.getClaimType());
            item.put("claimResourceId",task.getClaimResourceId());
            item.put("target",task.getTarget());item.put("owner",task.getOwner());
            item.put("delegateUser",task.getDelegateUser());item.put("activityType",task.getActivityType());
            item.put("controlState",task.getControlState());item.put("parentTaskInstanceId",task.getParentTaskInstId());
            item.put("processInstanceId", task.getProcessInstId());
            item.put("processDefinitionId", task.getProcessDefId());
            item.put("activityDefinitionId", task.getActivityDefId());
            item.put("title", task.getTitle());
            item.put("formSummary", task.getFormSummary());
            item.put("priority", task.getPriority());
            item.put("read", task.getReadState() == 1);
            item.put("beginTime", timestamp(task.getBeginTime()));
            item.put("dueTime", timestamp(task.getDueTime()));
            items.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("items", items);
        return result;
    }

    private TaskQueryAPI baseQuery(String uid, String processInstanceId, boolean delegated,boolean claimable) {
        TaskQueryAPI query = SDK.getTaskQueryAPI()
                .target(uid)
                .userTaskOfWorking()
                .activeTask()
                .filterTrash(true);
        if (delegated) query.supportDelegateTask();
        if (claimable) query.supportClaimTask(uid);
        if (!processInstanceId.isEmpty()) {
            query = query.processInstId(processInstanceId);
        }
        return query;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static int intValue(Object value, int defaultValue, String field) {
        if (value == null) {
            return defaultValue;
        }
        if ((value) instanceof Number) {
            Number number = (Number) (value);
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException exception) {
            throw new McpServiceException("INVALID_ARGUMENT", field + " 必须是整数");
        }
    }

    private static String timestamp(Timestamp value) {
        return value == null ? null : value.toInstant().toString();
    }
}
