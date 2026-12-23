package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Native 6.3 user task toolbar and fixed-account routing. */
final class Collaboration63 {
    private Collaboration63() {}
    private static final String ADDRESS=Base64.getEncoder().encodeToString((
        "{\"filter\":{\"readonly\":true,\"addressSetting\":{\"rootDetpId\":\"\",\"layerFrom\":\"\",\"layerTo\":\"\","
        +"\"isDisplayMap\":false,\"range\":\"department|role|team\",\"filterClass\":\"\"}},"
        +"\"forRange\":\"adr_cc|adr_del|adr_sign|adr_team\"}").getBytes(StandardCharsets.UTF_8));

    static boolean standardAddress(String value) {return ADDRESS.equals(value);}
    static void validate(JSONObject task) {
        if (!task.containsKey("collaboration")) return;
        if (!(task.get("collaboration") instanceof JSONObject) || task.containsKey("dynamicBehaviorType")
                || task.containsKey("branch") || task.containsKey("signalWait")) throw invalid("协办参数仅用于人工任务，不能混用 dynamicBehaviorType");
        JSONObject spec=task.getJSONObject("collaboration");
        if (spec.isEmpty() || !Arrays.asList("transfer","addSign","manageParticipants").containsAll(spec.keySet()))
            throw invalid("请明确 transfer、addSign 或 manageParticipants");
        for(Object value:spec.values()) if(!(value instanceof Boolean)) throw invalid("协办开关须为布尔值");
        if (spec.getBooleanValue("manageParticipants") && !"parallel".equals(task.getString("sign")))
            throw invalid("增减办理人快捷参数仅支持 sign=parallel 的并签节点");
    }
    static void apply(JSONObject task,JSONObject p) {
        validate(task);
        // Even an otherwise default transfer dialog decodes this object before rendering.
        p.put("addressConfig",ADDRESS);
        if(!task.containsKey("collaboration")) return;
        JSONObject spec=task.getJSONObject("collaboration");
        boolean transfer=spec.getBooleanValue("transfer"), manage=spec.getBooleanValue("manageParticipants");
        p.put("delegateTask",transfer);p.put("isDelegateTask",transfer);
        p.put("dynamicBehaviorType",spec.getBooleanValue("addSign")?" 2":"");
        p.put("addUser",manage);p.put("isAddUser",manage);
        p.put("removeUser",manage);p.put("isRemoveUser",manage);
    }
    static String fixedUsers(JSONObject route) {
        if (!(route.get("users") instanceof JSONArray) || route.getJSONArray("users").isEmpty())
            throw invalid("fixedUsers 需要非空 users 数组");
        Set<String> seen=new LinkedHashSet<>();
        for(Object item:route.getJSONArray("users")) {
            if (!(item instanceof String) || !((String)item).matches("[\\p{L}\\p{N}_.@-]+") || !seen.add((String)item))
                throw invalid("固定人员须为独立且不重复的账户 ID");
        }
        return String.join(" ",seen);
    }
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_COLLABORATION",message);}
}
