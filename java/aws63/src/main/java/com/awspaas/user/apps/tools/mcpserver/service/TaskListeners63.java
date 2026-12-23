package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.regex.Pattern;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Compile only tested user-task events. Full native defines use the existing model path. */
final class TaskListeners63 {
    private static final Pattern CLASS_NAME = Pattern.compile("(?:[A-Za-z_$][A-Za-z0-9_$]*\\.)+[A-Za-z_$][A-Za-z0-9_$]*");
    private TaskListeners63() {}

    static void validate(UserContext user, JSONObject input) {
        if (input.containsKey("executionListeners") || input.containsKey("listeners")) {
            throw invalid("最小参数请使用 tasks[].executionListeners，流程级事件请用 processListeners 或完整 define");
        }
        SignalWait63.validate(input);
        ParallelBranch63.validate(input);
        MultiApproval63.validateScope(input);
        FlowControl63.apply(input,new JSONObject(true));
        if ((walk(input.getJSONArray("tasks")) || input.containsKey("processListeners")) && !SDK.getPermAPI().isSystemAdministrator(user.getUID())) {
            throw new McpServiceException("FORBIDDEN", "配置节点或流程 Java 事件需要系统管理员权限");
        }
    }

    private static boolean walk(JSONArray tasks) {
        boolean used = false;
        if (tasks == null) return false;
        for (Object value : tasks) {
            if (!(value instanceof JSONObject)) throw invalid("tasks 每项须为对象");
            JSONObject task = (JSONObject)value;
            FlowControl63.validateMenu(task);
            Collaboration63.validate(task);
            MultiApproval63.validate(task,true);
            if (task.get("route") instanceof JSONObject && "fixedUsers".equals(task.getJSONObject("route").getString("type"))) {
                JSONObject route=task.getJSONObject("route");
                Collaboration63.fixedUsers(route);
                for (Object id:route.getJSONArray("users")) {
                    com.actionsoft.bpms.org.model.UserModel account=SDK.getORGAPI().getUser((String)id);
                    if (account==null || account.isClosed()) throw invalid("固定参与者不存在或已关闭："+id);
                }
            }
            if (task.containsKey("listeners")) throw invalid("请使用 executionListeners");
            if (task.containsKey("executionListeners")) {
                compile(task);
                used = true;
            }
            JSONObject branch = task.getJSONObject("branch");
            if (branch == null || branch.getJSONArray("paths") == null) continue;
            for (Object path : branch.getJSONArray("paths")) {
                if (!(path instanceof JSONObject)) throw invalid("分支路径须为对象");
                used |= walk(((JSONObject)path).getJSONArray("tasks"));
            }
        }
        return used;
    }

    static JSONArray compile(JSONObject task) {
        JSONArray result = new JSONArray();
        if (!task.containsKey("executionListeners")) return result;
        if (task.containsKey("signalWait") || !(task.get("executionListeners") instanceof JSONArray)) {
            throw invalid("仅人工节点支持 executionListeners 数组");
        }
        // 本机用户任务属性页按事件类型去重。
        Set<String> seen = new HashSet<>();
        for (Object value : task.getJSONArray("executionListeners")) {
            if (!(value instanceof JSONObject)) throw invalid("监听器必须是对象");
            JSONObject item = (JSONObject)value;
            if (item.size() != 2 || !Arrays.asList("TASK_BEFORE_COMPLETE", "FORM_GRID_FILTER", "FORM_BEFORE_SAVE", "TASK_AFTER_UNDO", "TASK_AFTER_COMPLETE").contains(item.get("event")) || !(item.get("clazz") instanceof String)) {
                throw invalid("需要受支持的 event 与 clazz 两项");
            }
            if (!seen.add(item.getString("event"))) throw invalid("同一节点不能重复注册同一事件类型");
            String name = item.getString("clazz");
            if (!CLASS_NAME.matcher(name).matches()) throw invalid("监听器完整类名无效");
            result.add(item);
        }
        return result;
    }

    static boolean validClass(String name) {return CLASS_NAME.matcher(name).matches();}
    private static McpServiceException invalid(String message) {
        return new McpServiceException("INVALID_ARGUMENT", message);
    }
}
