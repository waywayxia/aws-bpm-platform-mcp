package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;

/** Explicit form events and native declarative rules; omitted values are retained on UPDATE. */
final class FormBehaviorSupport {
    private FormBehaviorSupport(){}
    static void apply(JSONObject define,JSONObject input) {
        JSONObject fc=define.getJSONObject("formConfig");
        if(input.containsKey("rules")) {
            if(!(input.get("rules") instanceof JSONObject rules))throw new McpServiceException("INVALID_ARGUMENT","rules必须为对象，显式{}才清空");
            for(String key:rules.keySet())if(!Set.of("displayRule","modifyRule","requiredRule","submitRule","calcRule").contains(key) || !(rules.get(key) instanceof JSONArray))throw new McpServiceException("INVALID_ARGUMENT","rules只支持5类数组规则");
            JSONObject normalized = JSON.parseObject(rules.toJSONString());
            for (String key : List.of("displayRule", "modifyRule", "requiredRule", "submitRule", "calcRule")) {
                normalized.putIfAbsent(key, new JSONArray());
                if (key.equals("calcRule")) continue;
                for (Object value : normalized.getJSONArray(key)) {
                    if (!(value instanceof JSONObject group) || !(group.get("expressions") instanceof JSONArray expressions))
                        throw new McpServiceException("INVALID_ARGUMENT", "规则组需要expressions数组");
                    Set<String> dependencies = new LinkedHashSet<>();
                    for (Object expression : expressions) {
                        if (!(expression instanceof JSONObject condition))
                            throw new McpServiceException("INVALID_ARGUMENT", "规则条件必须是对象");
                        condition.putIfAbsent("fields", new JSONArray());
                        if ("field".equals(condition.getString("type"))) {
                            String field = condition.getString("expression");
                            if (field == null || !field.contains("."))
                                throw new McpServiceException("INVALID_ARGUMENT", "规则字段使用BO表名.字段名");
                            dependencies.add(field);
                        }
                        for (Object dependency : condition.getJSONArray("fields")) dependencies.add(String.valueOf(dependency));
                    }
                    group.put("fields", new JSONArray(new ArrayList<>(dependencies)));
                    group.putIfAbsent("discontentReverse", true);
                    if (key.equals("requiredRule") || key.equals("modifyRule")) {
                        if (!(group.get("rules") instanceof JSONArray results))
                            throw new McpServiceException("INVALID_ARGUMENT", "规则组需要rules数组");
                        JSONArray targets = new JSONArray();
                        for (Object result : results) {
                            if (!(result instanceof JSONObject target))
                                throw new McpServiceException("INVALID_ARGUMENT", "规则结果必须是对象");
                            if (key.equals("modifyRule") || "grid".equals(target.getString("domType"))) {
                                Object dom = target.get("dom");
                                if (dom instanceof JSONArray values) targets.addAll(values);
                                else if (dom != null) targets.add(dom);
                            }
                        }
                        group.put(key.equals("requiredRule") ? "ruleGrids" : "ruleFields", targets);
                    }
                }
            }
            fc.put("rules", normalized);
        }
        FormScriptSupport.apply(fc,input);
    }
}
