package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

/** Defaults confirmed against this 7.1GA designer; explicit custom tracking settings are preserved. */
public final class ProcessModelDefaults {
    private ProcessModelDefaults() {}
    public static void apply(JSONObject define) {
        normalizeLabels(define);
        Object raw=define.get("processProperties");
        JSONObject properties=raw instanceof JSONObject object?object:JSON.parseObject(String.valueOf(raw));
        if(properties==null)properties=new JSONObject(true);
        fill(properties,"trackDiagramType","0");
        fill(properties,"wariningTimeDurationText","0Days,0Hours,0Minutes,0Seconds,0Milliseconds");
        if(!properties.containsKey("timeDurationText"))properties.put("timeDurationText","");
        define.put("processProperties",properties.toJSONString());
    }
    // Fallback event shapes can round-trip as w-20/2-60, which the 7.1 writer parses as a number.
    static void normalizeLabels(JSONObject define) {
        JSONObject elements=define.getJSONObject("elements");
        if (elements==null) return;
        for (Object entry:elements.values()) {
            if (!(entry instanceof JSONObject el) || !(el.get("textBlock") instanceof JSONObject block)) continue;
            if ("w/2-60".equals(block.get("x")) && "w-20".equals(block.get("w"))) {
                block.put("w",120);
                if ("h".equals(block.get("y")) && "h".equals(block.get("h"))) block.put("h",30);
            }
        }
    }
    /** The designer persists this JSON object as the .draw history entry. */
    static String history(String definitionId,String uid,String userName,String remark) {
        JSONObject entry=new JSONObject(true);
        entry.put("definitionId",definitionId);
        entry.put("chartId",definitionId);
        entry.put("versionId",definitionId);
        entry.put("userIds",java.util.List.of(uid));
        entry.put("userNames",userName==null?uid:userName);
        entry.put("messages",new com.alibaba.fastjson.JSONArray());
        entry.put("remark",remark);
        entry.put("updateTime",java.time.LocalDateTime.now().format(
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return entry.toJSONString();
    }
    private static void fill(JSONObject properties,String key,String fallback) {
        Object value=properties.get(key);
        if(value==null || String.valueOf(value).isBlank())properties.put(key,fallback);
    }
}
