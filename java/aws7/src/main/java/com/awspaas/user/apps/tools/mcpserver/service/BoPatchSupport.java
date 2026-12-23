package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import java.util.*;
/** 平台保存是整表替换；MCP增量入口必须先补齐未提及的原生字段。 */
final class BoPatchSupport {
    static JSONArray preserve(JSONArray existing,JSONArray changes){
        Map<String,JSONObject> rows=new LinkedHashMap<>();
        for(Object value:existing){JSONObject row=(JSONObject)value;JSONObject copy=JSON.parseObject(row.toJSONString());copy.put("isSave",true);rows.put(row.getString("FIELD_NAME").toUpperCase(Locale.ROOT),copy);}
        for(Object value:changes){JSONObject row=(JSONObject)value;rows.put(row.getString("FIELD_NAME").toUpperCase(Locale.ROOT),row);}
        JSONArray result=new JSONArray();result.addAll(rows.values());return result;
    }
}
