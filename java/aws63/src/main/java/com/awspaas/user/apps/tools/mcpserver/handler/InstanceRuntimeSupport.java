package com.awspaas.user.apps.tools.mcpserver.handler;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.sdk.local.api.TaskQueryAPI;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 运行态 Handler 共用的读取逻辑。 */
final class InstanceRuntimeSupport {

    private InstanceRuntimeSupport() {
    }

    /**
     * 读某实例当前的活动任务。
     *
     * <p>{@code activeTask()} 只取未办结的任务；{@code filterTrash(true)}
     * 排除已删除的。按开始时间升序，便于观察流转顺序。
     */
    static List<Map<String, Object>> currentTasks(String processInstId) {
        if (processInstId == null || processInstId.isEmpty()) {
            return Compat.listOf();
        }
        TaskQueryAPI query = SDK.getTaskQueryAPI()
                .processInstId(processInstId)
                .activeTask()
                .filterTrash(true);
        List<TaskInstance> tasks = query.orderByBeginTime().asc().list();
        List<Map<String, Object>> items = new ArrayList<>();
        if (tasks == null) {
            return items;
        }
        for (TaskInstance task : tasks) {
            if (task == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskInstanceId", task.getId());
            item.put("activityDefinitionId", task.getActivityDefId());
            item.put("title", task.getTitle());
            item.put("target", task.getTarget());
            item.put("state", task.getState());
            item.put("beginTime", timestamp(task.getBeginTime()));
            items.add(item);
        }
        return items;
    }

    static String timestamp(Timestamp value) {
        return value == null ? null : value.toInstant().toString();
    }
}
