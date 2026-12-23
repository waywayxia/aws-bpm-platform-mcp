package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.bpms.bpmn.engine.model.run.TaskCommentModel;
import java.util.List;
import java.util.ArrayList;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;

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
        result.put("activeTaskCount", SDK.getProcessAPI()
                .getCountOfActiveTaskById(process.getId(), false));
        var definition=SDK.getRepositoryAPI().getProcessDefinition(process.getProcessDefId());
        result.put("trackDiagramType",definition==null?null:definition.getTrackDiagramType());
        result.put("tasks",InstanceRuntimeSupport.currentTasks(process.getId()));
        if(payload.get("variableNames") instanceof List<?> names) {
            if(names.size()>20)throw new McpServiceException("INVALID_ARGUMENT","一次最多回读20个明确指定的变量");
            Map<String,Object> variables=new LinkedHashMap<>();
            for(Object key:names) {
                if(!(key instanceof String name) || name.isBlank())throw new McpServiceException("INVALID_ARGUMENT","variableNames只能包含非空变量名");
                variables.put(name,SDK.getProcessAPI().getVariable(process,name));
            }
            result.put("variables",variables);
        }
        if (Boolean.TRUE.equals(payload.get("includeMyTaskHistory"))) {
            var history=SDK.getHistoryTaskQueryAPI().processInstId(processInstanceId).target(user.getUID()).userTask()
                    .orderByEndTime().desc().listPage(0,51);
            List<Map<String,Object>> mine=new ArrayList<>();
            if (history!=null) for (var task:history) {
                if (mine.size()==50) break;
                if (!user.getUID().equals(task.getTarget())) continue;
                Map<String,Object> item=new LinkedHashMap<>();
                item.put("taskInstanceId",task.getId());item.put("activityDefinitionId",task.getActivityDefId());
                item.put("controlState",task.getControlState());item.put("endTime",timestamp(task.getEndTime()));
                item.put("undoFlag",task.isUndo());  // Flag only; native eligibility is rechecked on write.
                mine.add(item);
            }
            result.put("myTaskHistory",mine);result.put("myTaskHistoryTruncated",history!=null && history.size()>50);
        }
        if(Boolean.TRUE.equals(payload.get("includeComments"))) {
            List<TaskCommentModel> comments=SDK.getProcessAPI().getCommentsById(process.getId());
            List<Map<String,Object>> records=new ArrayList<>();
            int total=comments==null?0:comments.size();
            if(comments!=null)for(TaskCommentModel comment:comments) {
                if(records.size()>=100)break;
                Map<String,Object> record=new LinkedHashMap<>();
                record.put("taskInstanceId",comment.getTaskInstId());record.put("actionName",comment.getActionName());
                record.put("message",comment.getMsg());record.put("createUser",comment.getCreateUser());
                record.put("activityName",comment.getActivityName());records.add(record);
            }
            result.put("commentCount",total);result.put("comments",records);result.put("commentsTruncated",total>records.size());
        }
        return result;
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
