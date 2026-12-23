package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.Locale;

/** Narrow 7 route validation for testable role-claim and first-receive nodes. */
public final class MultiApproval7 {
    private MultiApproval7() {}
    public static boolean role(JSONObject route) { return route != null && "claimRole".equals(route.getString("type")); }
    // 7 设计器的通用地址簿和各动作设置。仅接受本模板，避免绕过定制选人范围。
    private static final String SIGN_ADDRESS = """
            {"filter":{"readonly":false,"addressSetting":{"layerTo":"","isDepartment":true,"filterClass":"","isRole":true,"range":"department|role|team","isPosition":false,"isDisplayMap":true,"sourceDataClass":"","isDisplayOtherMap":false,"isTeam":true,"rootDetpId":"","layerFrom":""}}}
            """.strip();
    public static final String STANDARD_ADDRESS = java.util.Base64.getEncoder().encodeToString("""
            {"filter":{"addressSetting":{"rootDetpId":"","range":"department|role|team","layerFrom":"","layerTo":"","isDisplayMap":false,"isDisplayOtherMap":false,"isDepartment":true,"isRole":true,"isTeam":true,"isPosition":false,"filterClass":"","sourceDataClass":""}},"forRange":"adr_cc|adr_del|adr_sign|adr_team","delAdrSetting":{"filter":{"readonly":false,"addressSetting":{"layerTo":"","filterClass":"","range":"department|position|role|team","isDisplayMap":false,"sourceDataClass":"","rootDetpId":"","layerFrom":""}}},"signAdrSetting":%1$s,"teamAdrSetting":%1$s,"reissueAdrSetting":%1$s,"ccAdrSetting":%1$s,"deptSignAdrSetting":%1$s,"complexSignAdrSetting":%1$s}
            """.strip().formatted(SIGN_ADDRESS).getBytes(java.nio.charset.StandardCharsets.UTF_8));

    public static void validateCollaboration(JSONObject task) {
        if (!task.containsKey("collaboration")) return;
        Object raw = task.get("collaboration");
        if (!(raw instanceof JSONObject spec) || spec.isEmpty()
                || !java.util.Set.of("transfer", "addSign", "manageParticipants").containsAll(spec.keySet()))
            throw invalid("collaboration 仅支持 transfer/addSign/manageParticipants 布尔开关");
        for (String key : spec.keySet()) if (!(spec.get(key) instanceof Boolean))
            throw invalid("collaboration." + key + " 必须为布尔值");
        if (task.containsKey("dynamicBehaviorType")) throw invalid("collaboration 与 dynamicBehaviorType 不能同时设置");
        if (task.containsKey("branch") || task.containsKey("signalWait") || task.getBooleanValue("firstReceive")
                || role(task.getJSONObject("route")) || task.containsKey("completionCondition")
                || task.containsKey("parallelReturn") || task.containsKey("returnAction"))
            throw invalid("协作开关不能与角色认领、抢先接收、比例/分支、等待或退回动作混用");
        String sign = ModelPlanService.text(task.get("sign")).toLowerCase(Locale.ROOT);
        JSONObject route = task.getJSONObject("route");
        if (spec.getBooleanValue("manageParticipants")) {
            if (!"parallel".equals(sign) || route == null || !"fixedUsers".equals(route.getString("type"))
                    || !(route.get("users") instanceof JSONArray users) || users.size() < 2 || users.size() > 100
                    || spec.getBooleanValue("transfer") || spec.getBooleanValue("addSign")
                    || users.stream().anyMatch(u -> !(u instanceof String id) || !id.matches("[\\p{L}\\p{N}_.@-]{1,64}"))
                    || users.stream().map(u -> ((String)u).toLowerCase(Locale.ROOT)).distinct().count() != users.size())
                throw invalid("增减人仅支持 2 至 100 个不同固定账号的全员并签，不混用转办或动态加签");
            if (task.containsKey("loopCardinality") && (!(task.get("loopCardinality") instanceof Number n)
                    || n.doubleValue() != users.size())) throw invalid("并签初始人数须等于固定账号数");
        } else if ((!sign.isBlank() && !Arrays.asList("single", "单人").contains(sign))
                || (route != null && "fixedUsers".equals(route.getString("type"))
                    && (!(route.get("users") instanceof JSONArray users) || users.size() != 1))) {
            throw invalid("转办或动态加签仅支持单人任务");
        }
    }

    public static void validate(JSONObject task, boolean lookup) {
        JSONObject route=task.getJSONObject("route");
        String sign=ModelPlanService.text(task.get("sign")).toLowerCase(Locale.ROOT);
        boolean parallel=Arrays.asList("parallel","并签","会签").contains(sign);
        if (task.containsKey("firstReceive") && !(task.get("firstReceive") instanceof Boolean))throw invalid("firstReceive须为布尔值");
        boolean first=task.getBooleanValue("firstReceive");
        if(first && (!parallel||route==null||!"fixedUsers".equals(route.getString("type"))||
                !(route.get("users") instanceof JSONArray)||route.getJSONArray("users").size()<2||
                (task.containsKey("completionCondition") && (!(task.get("completionCondition") instanceof Number n) || n.doubleValue()!=1)) ||
                task.containsKey("collaboration") ||
                task.containsKey("branch")||task.containsKey("signalWait")||task.containsKey("returnAction")||task.containsKey("parallelReturn")))
            throw invalid("firstReceive仅支持至少两名固定人员的全员并签");
        if(first) {
            JSONArray users=route.getJSONArray("users");
            if(users.size()>100 || users.stream().anyMatch(u -> !(u instanceof String id) || !id.matches("[\\p{L}\\p{N}_.@-]{1,64}"))
                    || users.stream().map(u -> ((String)u).toLowerCase(Locale.ROOT)).distinct().count()!=users.size())
                throw invalid("抢先接收须提供2至100个互不重复的固定账号");
            if(task.containsKey("loopCardinality")) {
                Object value=task.get("loopCardinality");
                try {
                    if(!(value instanceof Number)) throw invalid("抢先接收人数上限须为整数");
                    int limit=new java.math.BigDecimal(value.toString()).intValueExact();
                    if(limit!=-1 && (limit<2||limit>100)) throw invalid("抢先接收人数上限须为-1或2至100");
                } catch(ArithmeticException|NumberFormatException e) {throw invalid("抢先接收人数上限须为整数");}
            }
        }
        if(route!=null&&ModelPlanService.text(route.get("type")).toLowerCase(Locale.ROOT).startsWith("claim")&&!role(route))
            throw invalid("共享认领仅支持claimRole路由");
        if(role(route)) {
            String id=ModelPlanService.text(route.get("roleId"));
            if(!(route.get("roleId") instanceof String)||!id.matches("[A-Za-z0-9_-]{1,128}")||route.size()!=2||
                    !sign.isEmpty()||task.containsKey("loopCardinality")||task.containsKey("completionCondition")||first||task.containsKey("branch")||task.containsKey("signalWait"))
                throw invalid("claimRole须提供静态roleId且使用单人节点");
            if(lookup&&SDK.getORGAPI().getRoleById(id)==null)throw invalid("认领角色不存在");
        }
    }
    public static void validateScope(JSONObject input) {
        JSONArray tasks=input.getJSONArray("tasks");if(tasks==null)return;
        ConditionalBranch7.validateTasks(tasks,0,false);
        validateRoutes(tasks);
    }
    private static void validateRoutes(JSONArray tasks) {
        for(Object raw:tasks) {
            JSONObject task=(JSONObject)raw;
            validate(task,true);
            validateCollaboration(task);
            JSONObject branch=task.getJSONObject("branch");
            if(branch!=null) for(Object path:branch.getJSONArray("paths"))
                validateRoutes(((JSONObject)path).getJSONArray("tasks"));
        }
    }
    private static McpServiceException invalid(String message){return new McpServiceException("INVALID_TASK_ROUTING",message);}
}
