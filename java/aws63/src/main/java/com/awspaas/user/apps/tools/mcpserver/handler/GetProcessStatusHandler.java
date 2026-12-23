package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.HistoryTaskInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.TaskCommentModel;

public final class GetProcessStatusHandler implements McpActionHandler {

    public static final String ACTION_CODE = "process.status.get";

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        String processInstanceId = required(payload.get("processInstanceId"));
        ProcessInstance process = SDK.getProcessAPI().getInstanceById(processInstanceId);
        if (process == null) {
            throw new McpServiceException("NOT_FOUND", "流程实例不存在");
        }
        if (!canRead(user, process)) {
            // 不向无权限调用方泄露实例是否存在及其字段。
            throw new McpServiceException("FORBIDDEN", "无权访问该流程实例");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("processInstanceId", process.getId());
        result.put("processDefinitionId", process.getProcessDefId());
        result.put("processDefinitionVersionId", process.getProcessDefVerId());
        result.put("businessKey", process.getProcessBusinessKey());
        result.put("title", process.getTitle());
        result.put("controlState", process.getControlState());
        result.put("started", process.isStart());
        result.put("ended", process.isEnd());
        result.put("exception", process.isException());
        result.put("overtime", process.isOvertime());
        result.put("createTime", timestamp(process.getCreateTime()));
        result.put("startTime", timestamp(process.getStartTime()));
        result.put("endTime", timestamp(process.getEndTime()));
        if (Boolean.TRUE.equals(payload.get("includeComments"))) {
            // The SDK returns the full history without the form's per-node display filter.
            if (!SDK.getPermAPI().isSystemAdministrator(user.getUID()))
                throw new McpServiceException("FORBIDDEN", "完整正式意见回读仅供有实例访问权的系统管理员核验");
            appendComments(result, SDK.getProcessAPI().getCommentsById(processInstanceId));
        }
        if (Boolean.TRUE.equals(payload.get("includeTaskHistory"))) {
            if (!SDK.getPermAPI().isSystemAdministrator(user.getUID()))
                throw new McpServiceException("FORBIDDEN", "历史任务回读仅供有实例访问权的系统管理员核验");
            List<HistoryTaskInstance> history=SDK.getHistoryTaskQueryAPI().processInstId(processInstanceId)
                    .orderByEndTime().desc().listPage(0,101);
            List<Map<String,Object>> tasks=new ArrayList<>();
            if (history!=null) for (HistoryTaskInstance h : history) {
                if (tasks.size()==100) break;
                Map<String,Object> item=new LinkedHashMap<>();
                item.put("taskInstanceId",h.getId()); item.put("activityDefinitionId",h.getActivityDefId());
                item.put("target",h.getTarget());item.put("owner",h.getOwner());
                item.put("delegateUser",h.getDelegateUser());item.put("activityType",h.getActivityType());
                item.put("parentTaskInstanceId",h.getParentTaskInstId());
                item.put("controlState",h.getControlState()); item.put("state",h.getState());
                item.put("readTime",timestamp(h.getReadTime())); item.put("endTime",timestamp(h.getEndTime()));
                tasks.add(item);
            }
            result.put("taskHistory",tasks);
            List<Map<String,Object>> active=new ArrayList<>();
            // 6.3 filters out some engine subscriptions with filterTrash(true). Query only these separately.
            Map<String,TaskInstance> rows=new LinkedHashMap<>();
            List<TaskInstance> visible=SDK.getTaskQueryAPI().processInstId(processInstanceId)
                    .activeTask().filterTrash(true).listPage(0,101);
            if (visible!=null) for (TaskInstance t:visible) rows.put(t.getId(),t);
            if (!process.isEnd() && rows.size()<101) {
                List<TaskInstance> signals=SDK.getTaskQueryAPI().processInstId(processInstanceId).activeTask()
                        .activityType("catchEvent").ext1("signal").listPage(0,101);
                if (signals!=null) for (TaskInstance t:signals) rows.put(t.getId(),t);
            }
            for (TaskInstance row:rows.values()) {
                if (active.size()==100) break;
                Map<String,Object> item=new LinkedHashMap<>();
                item.put("taskInstanceId",row.getId());item.put("activityDefinitionId",row.getActivityDefId());
                item.put("target",row.getTarget());item.put("claimType",row.getClaimType());
                item.put("activityType",row.getActivityType());
                if ("catchEvent".equals(row.getActivityType()) && "signal".equals(row.getExt1())) {
                    item.put("signalName",row.getExt2());
                    item.put("correlatedToInstance",processInstanceId.equals(row.getExt3()));
                }
                item.put("claimResourceId",row.getClaimResourceId());item.put("state",row.getState());
                active.add(item);
            }
            result.put("activeTasks",active);
            result.put("activeTasksTruncated",rows.size()>100);
            result.put("taskHistoryTruncated",history!=null && history.size()>100);
        }
        if (payload.containsKey("undoTaskId")) {
            String id=String.valueOf(payload.get("undoTaskId")).trim();
            HistoryTaskInstance history=RecallHandler.owned(user,id,processInstanceId);
            String rejection=RecallHandler.undoRejection(history,process);
            result.put("undoAllowed",rejection==null);
            if (rejection!=null) result.put("undoReason",rejection);
        }
        result.put("activeTaskCount", SDK.getProcessAPI()
                .getCountOfActiveTaskById(process.getId(), false));
        // 流程跟踪页打不开时，根因几乎总是「运行时缓存里的 trackDiagramType 与 bpmn 文件里写的
        // 不一致」：TrackWebFactory 取到空值就会转去自定义跟踪分支，报
        // `参数[流程跟踪实现类]是必须的`。光看磁盘上的 bpmn 会误判（文件里明明是 "0"），
        // 所以这里把缓存里的真实值透出来，作为可判定的诊断信息。
        result.put("trackDiagramType", cachedTrackDiagramType(process.getProcessDefId()));
        result.put("cachedDefinition", cachedDefinitionProbe(process.getProcessDefId()));
        return result;
    }

    /**
     * 诊断：把运行时缓存里 ProcessDefinition 的一批 extendProcess 字段透出来。
     *
     * <p>用于判断「只有 trackDiagramType 为空」还是「整个 extendProcess 块都没被解析」——
     * 前者指向单个属性，后者指向 XML 解析/校验整体失败，两者的修法完全不同。
     */
    private static Map<String, Object> cachedDefinitionProbe(String processDefId) {
        Map<String, Object> probe = new LinkedHashMap<>();
        try {
            com.actionsoft.bpms.commons.xmetadata.XCacheModel model =
                    com.actionsoft.bpms.bpmn.engine.cache.ProcessDefCache.getInstance()
                            .getModel(processDefId);
            if (!(model instanceof com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition)) {
                probe.put("__type__", String.valueOf(model));
                return probe;
            }
            com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition def =
                    (com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition) model;
            probe.put("name", def.getName());
            probe.put("appId", def.getAppId());
            probe.put("versionId", def.getVersionId());
            probe.put("processGroupId", def.getProcessGroupId());
            probe.put("categoryName", def.getCategoryName());
            probe.put("defaultInstanceTitle", def.getDefaultInstanceTitle());
            probe.put("engineType", def.getEngineType());
            probe.put("processLevelType", def.getProcessLevelType());
            probe.put("trackDiagramType", def.getTrackDiagramType());
            probe.put("taskOpenType", def.getTaskOpenType());
            probe.put("wariningTimeDurationText", def.getWariningTimeDurationText());
            probe.put("timeDurationText", def.getTimeDurationText());
            probe.put("extendProperty", def.getExtendProperty());
            probe.put("isTrackForm", def.isTrackForm());
            probe.put("userTaskCount", def.getUserTaskList() == null
                    ? -1 : def.getUserTaskList().size());
            probe.put("taskCount", def.getTasks() == null ? -1 : def.getTasks().size());
        } catch (RuntimeException e) {
            probe.put("__error__", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return probe;
    }

    /**
     * 读运行时 {@code ProcessDefCache} 里该流程的 trackDiagramType。
     *
     * <p>读不到时返回 null（不报错）——诊断信息缺失不应让整个状态查询失败。
     */
    private static String cachedTrackDiagramType(String processDefId) {
        try {
            com.actionsoft.bpms.commons.xmetadata.XCacheModel model =
                    com.actionsoft.bpms.bpmn.engine.cache.ProcessDefCache.getInstance()
                            .getModel(processDefId);
            if (model instanceof com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition) {
                return ((com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition) model)
                        .getTrackDiagramType();
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    static void appendComments(Map<String,Object> result, List<TaskCommentModel> comments) {
        List<Map<String,Object>> rows = new ArrayList<>();
        int total = comments == null ? 0 : comments.size();
        if (comments != null) for (TaskCommentModel comment : comments) {
            if (rows.size() == 100) break;
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("taskInstanceId",comment.getTaskInstId());
            item.put("activityName",comment.getActivityName());
            item.put("actionName",comment.getActionName());
            item.put("message",comment.getMsg());
            item.put("createUser",comment.getCreateUser());
            item.put("departmentName",comment.getDepartmentName());
            item.put("createDate",timestamp(comment.getCreateDate()));
            rows.add(item);
        }
        result.put("comments",rows);
        result.put("commentCount",total);
        result.put("commentsTruncated",total > rows.size());
    }

    private boolean canRead(UserContext user, ProcessInstance process) {
        if (user.getUID().equals(process.getCreateUser())) {
            return true;
        }
        boolean hasActiveTask = SDK.getTaskQueryAPI()
                .processInstId(process.getId())
                .target(user.getUID())
                .listPage(0, 1)
                .size() == 1;
        if (hasActiveTask) {
            return true;
        }
        return SDK.getHistoryTaskQueryAPI()
                .processInstId(process.getId())
                .target(user.getUID())
                .listPage(0, 1)
                .size() == 1;
    }

    private static String required(Object value) {
        String text = value == null ? "" : String.valueOf(value).trim();
        if (text.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "processInstanceId 不能为空");
        }
        return text;
    }

    private static String timestamp(Timestamp value) {
        return value == null ? null : value.toInstant().toString();
    }
}
