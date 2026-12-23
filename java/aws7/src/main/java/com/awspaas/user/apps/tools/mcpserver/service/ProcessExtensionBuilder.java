package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;

/** 7平台可视化局部事件和按本实例关联的中间信号捕获节点。 */
final class ProcessExtensionBuilder {
    static JSONArray signalAttributes(String id, String modelId, JSONObject task, int no) {
        JSONObject wait = task.getJSONObject("signalWait");
        String name = wait == null ? "" : wait.getString("name");
        if (name == null || !name.matches("[A-Za-z][A-Za-z0-9_.-]{0,99}"))
            throw new McpServiceException("INVALID_ARGUMENT", "signalWait.name须为稳定信号编码");
        if (task.containsKey("branch") || task.containsKey("sign") || task.containsKey("route") || task.containsKey("formId"))
            throw new McpServiceException("INVALID_ARGUMENT", "信号等待不能配置用户任务的分支、会签、路由或表单");
        if (!Set.of("name").containsAll(wait.keySet()))
            throw new McpServiceException("INVALID_ARGUMENT", "signalWait仅支持name，关联范围固定为当前流程实例");
        JSONObject extension = new JSONObject(new LinkedHashMap<>());
        extension.put("name", name); extension.put("isUseRule", true);
        extension.put("range", "processInstId"); extension.put("meAt", "");
        extension.put("fromCorelation", ""); extension.put("fromAt", "");
        extension.put("cancelActivityck", false); extension.put("inMapping", "[]");
        JSONObject properties = new JSONObject(new LinkedHashMap<>());
        properties.put("id", id); properties.put("name", task.getString("title"));
        properties.put("processDefId", modelId); properties.put("processElemenetType", "catchEvent");
        properties.put("no", no); properties.put("incoming", new JSONArray()); properties.put("outgoing", new JSONArray());
        properties.put("eventDefinitions", List.of(Map.of("extension", extension)));
        properties.put("branchGatewayType", "Parallel"); properties.put("incomingGatewayType", "Parallel");
        properties.put("processDefinition", new JSONObject());
        properties.put("executionListeners", listeners(task.get("executionListeners"), false));
        return ProcessDefineBuilder.attrs(ProcessDefineBuilder.escapeJson(properties.toJSONString()));
    }

    static JSONArray listeners(Object value, boolean process) {
        JSONArray result = new JSONArray();
        if (value == null) return result;
        if (!(value instanceof List<?> list) || list.size() > 20)
            throw new McpServiceException("INVALID_ARGUMENT", "executionListeners须为最多20项的数组");
        Set<String> seen = new HashSet<>();
        for (Object item : list) {
            if (!(item instanceof Map<?,?> row) || row.size()!=2)
                throw new McpServiceException("INVALID_ARGUMENT", "事件注册每项仅含event和clazz");
            String event = Objects.toString(row.get("event"), "");
            String clazz = Objects.toString(row.get("clazz"), "");
            if (!event.matches(process ? "PROCESS_[A-Z_]+" : "(TASK|ACTIVITY|FORM)_[A-Z_]+")
                    || !clazz.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
                throw new McpServiceException("INVALID_ARGUMENT", "事件类型/类名不符合局部挂载位置");
            if (!seen.add(event+":"+clazz)) throw new McpServiceException("INVALID_ARGUMENT", "重复事件注册");
            result.add(new JSONObject(Map.of("event", event, "clazz", clazz)));
        }
        return result;
    }

    static void fitSignalNode(JSONObject node) {
        if (!"signalIntermediateCatchEvent".equals(node.getString("name"))) return;
        JSONObject pos=node.getJSONObject("props");
        pos.put("x",pos.getIntValue("x")+(pos.getIntValue("w")-40)/2);
        pos.put("y",pos.getIntValue("y")+(pos.getIntValue("h")-40)/2);
        pos.put("w",40);pos.put("h",40);
    }

    static void finish(JSONObject define, JSONObject minimal) {
        JSONObject properties = JSON.parseObject(define.getString("processProperties"));
        if (minimal.containsKey("executionListeners")) properties.put("executionListeners", listeners(minimal.get("executionListeners"), true));
        Set<String> names = new LinkedHashSet<>();
        JSONObject elements = define.getJSONObject("elements");
        for (String id : elements.keySet()) {
            JSONObject node=elements.getJSONObject(id);
            if (!"signalIntermediateCatchEvent".equals(node.getString("name"))) continue;
            JSONArray attrs=node.getJSONArray("dataAttributes");
            JSONObject p=null;
            for(Object a:attrs) { JSONObject row=(JSONObject)a; if("AWSProperties".equals(row.getString("name")))p=JSON.parseObject(ProcessDefineBuilder.urlDecode(row.getString("value"))); }
            if(p==null)throw new McpServiceException("INVALID_ARGUMENT","等待节点缺少属性");
            names.add(p.getJSONArray("eventDefinitions").getJSONObject(0).getJSONObject("extension").getString("name"));

        }
        if (!names.isEmpty()) {
            JSONArray signals=properties.getJSONArray("signals");if(signals==null) signals=new JSONArray();
            for(String name:names) {
                boolean found=false;for(Object entry:signals) if(entry instanceof JSONObject obj && name.equals(obj.getString("name")))found=true;
                if(!found)signals.add(new JSONObject(Map.of("name",name)));
            }
            properties.put("signals",signals);
        }
        if (!names.isEmpty() || minimal.containsKey("executionListeners"))
            define.put("processProperties",properties.toJSONString());
    }
}
