package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.constant.UserTaskRuntimeConst;
import com.actionsoft.bpms.bpmn.engine.model.def.UserTaskModel;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.org.model.UserModel;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.MultiApproval7;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.IOException;
import java.io.StringReader;
import java.util.*;

/** Native worklist collaboration, restricted to the current user's direct task. */
public final class TaskCollaborateHandler implements McpActionHandler {
    public static final String ACTION = "task.collaborate";
    private static final int NORMAL = UserTaskRuntimeConst.STATE_TYPE_TRANSACT;
    private static final int WAIT = UserTaskRuntimeConst.STATE_TYPE_WAIT;
    private static final int ADHOC = UserTaskRuntimeConst.STATE_TYPE_ADHOC;
    private static final Set<String> OPERATIONS = Set.of(
            "transfer", "addSign", "finishSign", "takeBackSign", "addParticipant", "removeParticipant");
    private static final String PREFIX = "CLIENT_BPM_TASK_";
    private final PlatformCmdClient platform = new PlatformCmdClient();

    @Override public String actionCode() { return ACTION; }

    @Override
    public Map<String, Object> execute(UserContext user, McpCapabilityDefinition capability, Map<String, Object> input) {
        String id = text(input.get("taskInstanceId")).trim();
        String operation = text(input.get("operation")).trim();
        String target = text(input.get("target")).trim();
        String comment = text(input.get("comment")).trim();
        validate(operation, id, target, comment, user.getUID());

        TaskInstance initial = ownedTask(user.getUID(), id);
        String processId = initial.getProcessInstId();
        String nodeId = initial.getActivityDefId();
        try (RuntimeWriteGuard ignored = RuntimeWriteGuard.enter(processId)) {
            TaskInstance task = ownedTask(user.getUID(), id);
            if (!processId.equals(task.getProcessInstId()) || !nodeId.equals(task.getActivityDefId())) throw stale();
            UserTaskModel model = SDK.getRepositoryAPI().getUserTaskModel(task.getProcessDefId(), nodeId);
            if (model == null) throw invalid("找不到当前人工节点");
            verifyNodeModel(task, model, operation);
            List<TaskInstance> before = active(processId, nodeId);
            Map<String, String> original = snapshot(before);
            if (before.stream().noneMatch(t -> id.equals(t.getId()))) throw stale();
            validateState(task, before, operation, target);
            if (!target.isEmpty()) validateTarget(user.getUID(), target);

            String command;
            Map<String, String> params = new LinkedHashMap<>();
            params.put("taskInstId", id);
            params.put("processInstId", processId);
            Map<String, String> pageParams = new LinkedHashMap<>(params);
            pageParams.put("appId", task.getAppId());
            Map<String, String> dialog = Map.of();

            switch (operation) {
                case "transfer" -> {
                    command = PREFIX + "DELEGATE_TASK";
                    dialog = readDialog(user, command + "_PAGE", pageParams, id, false);
                    params.put("participant", target);
                    params.put("opinion", comment);
                    params.put("commentId", dialog.get("commentId"));
                }
                case "addSign" -> {
                    command = PREFIX + "ADHOC_TASK";
                    pageParams.put("activeType", "2");
                    dialog = readDialog(user, command + "_PAGE", pageParams, id, true);
                    JSONObject commentInfo = commentInfo(comment, dialog, "");
                    params.put("participant", target);
                    params.put("title", dialog.get("title"));
                    params.put("type", "2");
                    params.put("commentInfo", commentInfo.toJSONString());
                }
                case "finishSign" -> {
                    command = PREFIX + "ADHOC_TASK_OK";
                    dialog = readDialog(user, command + "_PAGE", pageParams, id, false);
                    JSONObject commentInfo = commentInfo(comment, dialog,
                            blank(dialog.get("actionName")) ? "加签完毕" : dialog.get("actionName"));
                    params.put("commentInfo", commentInfo.toJSONString());
                }
                case "takeBackSign" -> command = PREFIX + "ADHOC_TASK_TAKEBACK";
                case "addParticipant", "removeParticipant" -> {
                    Map<String, String> query = Map.of("taskInstId", id);
                    JSONObject candidates = platform.call(user.getSessionId(), "CLIENT_BPM_MAIN_TASKINST_GETTARGET", query);
                    if ("removeParticipant".equals(operation) && !isRemovable(candidates, target))
                        throw invalid("目标不在平台允许移除的未办结办理人列表中");
                    params.remove("processInstId");
                    params.put("operate", "addParticipant".equals(operation) ? "add" : "delete");
                    params.put("targets", target);
                    params.put("commentMsg", comment);
                    command = "CLIENT_BPM_MAIN_TASKINST_CHANGETARGET";
                }
                default -> throw invalid("不支持此协作动作");
            }

            // Re-read both ownership and the complete same-node task set immediately before dispatch.
            TaskInstance preflight = ownedTask(user.getUID(), id);
            if (preflight.getState() != task.getState() || !original.equals(snapshot(active(processId, nodeId))))
                throw stale();

            List<TaskInstance> after;
            try {
                // From this point onward the native write may have landed. Never advise a blind retry.
                platform.callEnvelope(user.getSessionId(), command, params);
                after = active(processId, nodeId);
                verifyPostcondition(operation, task, target, before, after);
            } catch (RuntimeException e) {
                if (e instanceof McpServiceException m && "COLLABORATION_NOT_VERIFIED".equals(m.errorCode())) throw m;
                throw unverified(e);
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("verified", true);
            result.put("operation", operation);
            result.put("processInstanceId", processId);
            result.put("taskInstanceId", id);
            result.put("nodeTaskCount", after.size());
            result.put("tasks", after.stream().map(TaskCollaborateHandler::taskSummary).toList());
            return result;
        }
    }

    static void guardComplete(int state) {
        if (state == WAIT || state == ADHOC)
            throw new McpServiceException("TASK_COLLABORATION_PENDING", "加签人须使用 finishSign，等待中的原办理人须等待加签完成或使用 takeBackSign");
    }

    static void validate(String operation, String id, String target, String comment, String uid) {
        if (!OPERATIONS.contains(operation)) throw invalid("不支持的协作动作，请核对 operation 枚举");
        if (id.isBlank() || id.length() > 64) throw invalid("taskInstanceId 必须为 1–64 个字符");
        boolean needsTarget = Set.of("transfer", "addSign", "addParticipant", "removeParticipant").contains(operation);
        if (needsTarget != !target.isBlank()) throw invalid(needsTarget ? "此动作必须提供一个 target" : "此动作不接受 target");
        if (!target.isBlank() && (!target.matches("[\\p{L}\\p{N}_.@-]{1,64}") || target.equalsIgnoreCase(uid)))
            throw invalid("target 必须是一个不同于当前办理人的账号 ID");
        if (comment.isBlank() || comment.length() > 200 || comment.matches("(?s).*[<>\\p{Cntrl}].*"))
            throw invalid("comment 必须是 1–200 字的单行纯文本");
    }

    static Map<String, String> dialog(String html, String taskId, boolean requireSign) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (html == null || html.isBlank()) throw dialogFailure();
        try {
            new ParserDelegator().parse(new StringReader(html), new HTMLEditorKit.ParserCallback() {
                @Override public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attrs, int pos) {
                    capture(tag, attrs, fields);
                }
                @Override public void handleStartTag(HTML.Tag tag, MutableAttributeSet attrs, int pos) {
                    capture(tag, attrs, fields);
                }
            }, true);
        } catch (IOException e) {
            throw new McpServiceException("COLLABORATION_DIALOG_UNAVAILABLE", "无法读取平台协作页面", e);
        }
        if (!taskId.equals(fields.get("taskInstId")) || blank(fields.get("commentId"))
                || (requireSign && (!"2".equals(fields.get("sign")) || blank(fields.get("title")))))
            throw dialogFailure();
        return fields;
    }

    private static void capture(HTML.Tag tag, MutableAttributeSet attrs, Map<String, String> fields) {
        if (tag != HTML.Tag.INPUT) return;
        Object key = attrs.getAttribute(HTML.Attribute.NAME);
        Object value = attrs.getAttribute(HTML.Attribute.VALUE);
        if (key == null || value == null) return;
        String name = String.valueOf(key), text = String.valueOf(value);
        if (Set.of("taskInstId", "commentId", "isCreate", "title", "actionName").contains(name)) fields.put(name, text);
        if ("activeType".equals(name) && "2".equals(text) && attrs.isDefined(HTML.Attribute.CHECKED)) fields.put("sign", "2");
    }

    private static Map<String, String> readDialog(UserContext user, String command, Map<String, String> params,
                                                   String id, boolean requireSign) {
        try {
            return dialog(new PlatformCmdClient().callPage(user.getSessionId(), command, params), id, requireSign);
        } catch (McpServiceException e) {
            if ("COLLABORATION_DIALOG_UNAVAILABLE".equals(e.errorCode())) throw e;
            throw new McpServiceException("COLLABORATION_DIALOG_UNAVAILABLE", "平台未返回可验证的协作页面，请使用原生工作台", e);
        }
    }

    private static JSONObject commentInfo(String comment, Map<String, String> dialog, String option) {
        JSONObject info = new JSONObject(true);
        info.put("msg", comment);
        info.put("commentId", dialog.get("commentId"));
        info.put("isCommentCreate", text(dialog.get("isCreate")));
        info.put("hasFiles", false);
        if (!option.isEmpty()) info.put("commentOption", option);
        return info;
    }

    private static void verifyNodeModel(TaskInstance task, UserTaskModel model, String operation) {
        if (!"userTask".equals(task.getActivityType())) throw invalid("只支持人工待办");
        if (task.getClaimType() != 0 || model.isClaimTask()) throw invalid("角色共享或抢先接收任务暂不支持协作操作");
        if (!blank(task.getDelegateUser())) throw invalid("代理待办暂不支持协作操作");
        String address = model.getAddressConfig();
        boolean participantOperation = operation.endsWith("Participant");
        if (model.getSequential() != (participantOperation ? 1 : -1)) throw invalid("协作动作与节点审批方式不匹配");
        if (participantOperation && (model.getCompletionCondition() != 1.0
                || !"com.actionsoft.bpms.commons.performer.impl.user.FixUsers".equals(model.getRouteClazzName())
                || !("addParticipant".equals(operation) ? model.isAddUser() : model.isRemoveUser())))
            throw invalid("仅支持已开启对应增减人按钮的固定账号全员并签");
        if (!MultiApproval7.STANDARD_ADDRESS.equals(address)) throw invalid("空或自定义地址簿节点请使用原生工作台协作");
        if (Set.of("addSign", "finishSign", "takeBackSign").contains(operation) && !hasBehavior(model, "2"))
            throw invalid("当前节点未启用动态加签");
        if ("transfer".equals(operation) && !model.isDelegateTask()) throw invalid("当前节点未启用转办");
    }

    private static void validateState(TaskInstance task, List<TaskInstance> before, String operation, String target) {
        int expected = "finishSign".equals(operation) ? ADHOC : "takeBackSign".equals(operation) ? WAIT : NORMAL;
        if (task.getState() != expected) throw invalid("当前任务状态与协作动作不匹配");
        if (Set.of("transfer", "addSign", "addParticipant").contains(operation)
                && before.stream().anyMatch(t -> target.equals(t.getTarget()))) throw invalid("目标已在当前节点办理");
        if ("transfer".equals(operation) && before.size() != 1) throw invalid("并行节点转办暂不支持");
        if (operation.endsWith("Participant")) {
            if (before.size() < 2 || (before.size() >= 100 && "addParticipant".equals(operation))
                    || before.stream().anyMatch(t -> t.getState() != NORMAL || t.getClaimType() != 0
                        || blank(t.getTarget()) || !blank(t.getDelegateUser())
                        || !Objects.equals(t.getParentTaskInstId(), task.getParentTaskInstId())))
                throw invalid("增减办理人须为同一批普通并签待办，变更前后各保留 2 至 100 人");
            if ("removeParticipant".equals(operation) && (before.size() <= 2
                    || before.stream().filter(t -> target.equals(t.getTarget())).count() != 1))
                throw invalid("仅能移除另一名尚有活动待办的办理人，至少保留两人");
            var history = SDK.getHistoryTaskQueryAPI().processInstId(task.getProcessInstId()).userTask().listPage(0, 101);
            if (history == null || history.size() > 100 || history.stream().anyMatch(h ->
                    task.getActivityDefId().equals(h.getActivityDefId()) && !"delete".equals(h.getControlState())))
                throw invalid("该节点已有办理历史或历史无法完整核对，不允许增减人");
        }
        if ("addSign".equals(operation) && before.size() != 1) throw invalid("只支持单人待办动态加签");
        if ("finishSign".equals(operation)) {
            String parent = task.getParentTaskInstId();
            if (blank(parent) || before.size() != 2 || before.stream().noneMatch(t -> parent.equals(t.getId()) && t.getState() == WAIT))
                throw invalid("未找到对应的加签等待任务");
        }
        if ("takeBackSign".equals(operation)
                && (before.size() != 2 || before.stream().noneMatch(t -> task.getId().equals(t.getParentTaskInstId()) && t.getState() == ADHOC)))
            throw invalid("只支持收回一条仍活动的加签任务");
    }

    private static boolean isRemovable(JSONObject response, String target) {
        Object raw = response.get("targets");
        if (!(raw instanceof com.alibaba.fastjson.JSONArray rows)) return false;
        return rows.stream().anyMatch(row -> row instanceof JSONObject item && target.equals(item.getString("uid")));
    }

    private static void validateTarget(String actor, String target) {
        var org = SDK.getORGAPI();
        UserModel recipient = org.getUser(target);
        UserModel sender = org.getUser(actor);
        if (recipient == null || recipient.isClosed() || !target.equals(recipient.getUID()) || sender == null
                || blank(sender.getDepartmentId()) || blank(recipient.getDepartmentId())
                || SDK.getPermAPI().isSystemAdministrator(target))
            throw invalid("须指定同公司有效普通账号");
        var from = org.getDepartmentById(sender.getDepartmentId());
        var to = org.getDepartmentById(recipient.getDepartmentId());
        if (from == null || to == null || to.isClosed() || from.isClosed() || blank(from.getCompanyId())
                || !from.getCompanyId().equals(to.getCompanyId())) throw invalid("仅支持同公司有效部门间协作");
    }

    private static void verifyPostcondition(String operation, TaskInstance beforeTask, String target,
                                            List<TaskInstance> before, List<TaskInstance> after) {
        String id = beforeTask.getId();
        boolean valid = switch (operation) {
            case "transfer" -> after.size() == 1 && after.stream().anyMatch(t -> id.equals(t.getId())
                    && target.equals(t.getTarget()) && t.getState() == NORMAL);
            case "addParticipant" -> after.size() == before.size() + 1
                    && after.stream().anyMatch(t -> target.equals(t.getTarget()) && t.getState() == NORMAL)
                    && before.stream().allMatch(b -> after.stream().anyMatch(a -> b.getId().equals(a.getId()) && b.getTarget().equals(a.getTarget())));
            case "removeParticipant" -> after.size() == before.size() - 1
                    && after.stream().noneMatch(t -> target.equals(t.getTarget()))
                    && after.stream().allMatch(a -> before.stream().anyMatch(b -> a.getId().equals(b.getId()) && a.getTarget().equals(b.getTarget())));
            case "addSign" -> after.size() == 2 && after.stream().anyMatch(t -> id.equals(t.getId()) && beforeTask.getTarget().equals(t.getTarget()) && t.getState() == WAIT)
                    && after.stream().anyMatch(t -> t.getState() == ADHOC && target.equals(t.getTarget()) && id.equals(t.getParentTaskInstId()));
            case "finishSign" -> after.size() == 1 && after.stream().anyMatch(t -> beforeTask.getParentTaskInstId().equals(t.getId())
                    && t.getState() == NORMAL && before.stream().anyMatch(p -> p.getId().equals(t.getId())
                    && Objects.equals(p.getTarget(), t.getTarget())));
            case "takeBackSign" -> after.size() == 1 && after.stream().anyMatch(t -> id.equals(t.getId()) && beforeTask.getTarget().equals(t.getTarget()) && t.getState() == NORMAL);
            default -> false;
        };
        if (!valid) throw unverified(null);
    }

    private static List<TaskInstance> active(String processId, String nodeId) {
        List<TaskInstance> rows = SDK.getTaskQueryAPI().processInstId(processId).activityDefId(nodeId)
                .activeTask().filterTrash(true).listPage(0, 101);
        if (rows == null || rows.isEmpty() || rows.size() > 100) throw stale();
        return rows;
    }

    private static TaskInstance ownedTask(String uid, String id) {
        List<TaskInstance> rows = SDK.getTaskQueryAPI().target(uid).ids(Collections.singletonList(id))
                .userTaskOfWorking().activeTask().filterTrash(true).listPage(0, 2);
        if (rows == null || rows.size() != 1 || !id.equals(rows.get(0).getId())
                || !uid.equals(rows.get(0).getTarget()) || !blank(rows.get(0).getDelegateUser()))
            throw new McpServiceException("TASK_NOT_MINE", "只允许操作本人直接待办");
        return rows.get(0);
    }

    private static Map<String, String> snapshot(List<TaskInstance> tasks) {
        Map<String, String> result = new TreeMap<>();
        for (TaskInstance task : tasks) result.put(task.getId(), task.getTarget() + ":" + task.getState() + ":" + task.getParentTaskInstId());
        return result;
    }

    private static Map<String, Object> taskSummary(TaskInstance task) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("taskInstanceId", task.getId());
        row.put("state", task.getState());
        row.put("target", task.getTarget());
        row.put("parentTaskInstanceId", task.getParentTaskInstId());
        return row;
    }

    private static boolean hasBehavior(UserTaskModel model, String behavior) {
        String value = text(model.getDynamicBehaviorType()).trim();
        return Arrays.asList(value.split("\\s+")).contains(behavior);
    }

    private static McpServiceException dialogFailure() {
        return new McpServiceException("COLLABORATION_DIALOG_UNAVAILABLE", "原生协作页面缺少当前任务或意见配置，未执行写操作");
    }
    private static McpServiceException invalid(String message) { return new McpServiceException("INVALID_COLLABORATION", message); }
    private static McpServiceException stale() { return new McpServiceException("STALE_COLLABORATION", "待办状态或归属已变化，请刷新后重试"); }
    private static McpServiceException unverified(Throwable cause) {
        return new McpServiceException("COLLABORATION_NOT_VERIFIED", "原生协作请求已发出但回读未确认，请先查当前待办和任务历史，勿盲目重试", cause);
    }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value); }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
