package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** 6.3 classic BO file control. Limits are per field and per file, respectively. */
final class Attachment63 {
    static final String COMPONENT = "AWSUI.File";
    private Attachment63() {}

    static JSONArray prepare(JSONArray fields, JSONObject base) {
        if (fields == null || fields.stream().noneMatch(v -> v instanceof JSONObject && ((JSONObject)v).containsKey("attachment"))) return fields;
        JSONArray copy = JSON.parseArray(fields.toJSONString());
        Map<String, JSONObject> existing = new HashMap<>();
        if (base != null && base.getJSONArray("items") != null) {
            for (Object value : base.getJSONArray("items")) {
                JSONObject item = (JSONObject)value;
                existing.put(item.getString("name").toUpperCase(Locale.ROOT), item);
            }
        }
        for (Object v : copy) {
            if (!(v instanceof JSONObject)) throw invalid("fields 每项须为对象");
            JSONObject f = (JSONObject)v;
            if (!f.containsKey("attachment")) continue;
            if (!(f.get("attachment") instanceof JSONObject)) throw invalid("attachment 必须是对象");
            for (String key : Arrays.asList("componentId", "componentSetting", "addressPicker", "defaultValue", "fileStorage"))
                if (f.containsKey(key)) throw invalid("attachment 不可同时指定 " + key);
            String name = ModelPlanService.text(f.get("name")).toUpperCase(Locale.ROOT);
            JSONObject old = existing.get(name);
            if (old != null && !COMPONENT.equals(old.getString("componentId")))
                throw invalid("请新增独立附件列，不能覆盖已有普通字段：" + name);
            for (String key : Arrays.asList("type", "columnType"))
                if (f.containsKey(key) && !"TEXT".equals(BoItemBuilder.canonicalType(f.getString(key)))) throw invalid("附件字段只支持 TEXT");
            if (old != null && !"TEXT".equals(old.getString("columnType"))) throw invalid("已有附件列不是 TEXT");
            f.put("type", "TEXT");
            if (old == null && !f.containsKey("length")) f.put("length", "512");
            JSONObject prior = null;
            if (old != null) {
                try { prior = JSON.parseObject(old.getString("componentSetting")); }
                catch (RuntimeException ex) { throw invalid("无法解析已有附件配置，请先核对设计器：" + name); }
                if (prior == null || prior.isEmpty()) throw invalid("已有附件配置为空，请先核对设计器：" + name);
            }
            f.put("componentId", COMPONENT);
            f.put("componentSetting", settings(f.getJSONObject("attachment"), prior).toJSONString());
        }
        return copy;
    }

    static JSONObject settings(JSONObject spec, JSONObject prior) {
        if (!Arrays.asList("maxFiles", "maxSizeMB", "extensions").containsAll(spec.keySet())) throw invalid("附件参数只支持 maxFiles、maxSizeMB 和 extensions");
        JSONObject config;
        if (prior == null || prior.isEmpty()) {
            config = new JSONObject(true);
            config.put("isEncrypt", true);config.put("manualSort", false);config.put("fileClassificationList", "");
            config.put("sortField", "CREATEDATE");config.put("sortType", "asc");config.put("compressFlag", "");
            config.put("waterMarkFlag", "");config.put("waterMarkPosition", "");config.put("waterMarkFontColor", "");
            config.put("waterMarkFontSize", 30);config.put("canPreviewOfficeFlag", "0");
            config.put("uploadField", "上传人|CREATEUSER||false,上传时间|CREATEDATE||false,大小|FILESIZE||false,授权|AUTHORIZATION||false,预览|PREVIEW||false");
            config.put("anyFile", true);config.put("fileCount", "1");config.put("fileMaxSize", "10");
            JSONObject ui = new JSONObject(true);ui.put("anyFileExtList", "");config.put("uiSetting", ui);
        } else {
            if (!Boolean.TRUE.equals(prior.get("anyFile")) || !(prior.get("uiSetting") instanceof JSONObject))
                throw invalid("已有附件使用其他模式，请保留原配置并在设计器中修改");
            config = JSON.parseObject(prior.toJSONString());
        }
        for (String key : Arrays.asList("maxFiles", "maxSizeMB")) {
            if (!spec.containsKey(key)) continue;
            Object n = spec.get(key);
            if (!(n instanceof Number) || !n.toString().matches("[1-9][0-9]{0,8}")) throw invalid(key + " 需要正整数");
            config.put("maxFiles".equals(key) ? "fileCount" : "fileMaxSize", n.toString());
        }
        if (spec.containsKey("extensions")) {
            if (!(spec.get("extensions") instanceof JSONArray) || spec.getJSONArray("extensions").isEmpty())
                throw invalid("extensions 需要非空扩展名数组");
            Set<String> extensions = new LinkedHashSet<>();
            for (Object value : spec.getJSONArray("extensions")) {
                if (!(value instanceof String) || !value.toString().matches("[A-Za-z0-9]{1,24}")
                        || !extensions.add(value.toString().toLowerCase(Locale.ROOT))) throw invalid("扩展名须为不带点的字母数字且不能重复");
            }
            config.getJSONObject("uiSetting").put("anyFileExtList", String.join(",", extensions));
        }
        return config;
    }
    private static McpServiceException invalid(String message) { return new McpServiceException("INVALID_ATTACHMENT", message); }
}
