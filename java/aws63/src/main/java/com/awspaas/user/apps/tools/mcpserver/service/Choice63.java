package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** 6.3 PC choice fields. Generate classic settings, never accept SQL fragments. */
final class Choice63 {
    private Choice63() {}
    private static final String COMBO = "AWSUI.ComboBox";
    private static final String RADIO = "AWSUI.RadioGroups";
    private static final String CHECK = "AWSUI.CheckboxGroups";
    private static final List<String> SOURCES = Arrays.asList("options", "dictKey", "sourceBo");

    static JSONArray prepare(JSONArray fields, JSONObject base, String appId) {
        if (fields == null || fields.stream().noneMatch(v -> v instanceof JSONObject && ((JSONObject)v).containsKey("choice"))) return fields;
        JSONArray copy = JSON.parseArray(JSON.toJSONString(fields, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue));
        Set<String> checkedDicts = new HashSet<>();
        Map<String,JSONObject> old = new LinkedHashMap<>(), available = new LinkedHashMap<>();
        if (base != null && base.getJSONArray("items") != null) {
            for (Object v : base.getJSONArray("items")) {
                JSONObject item = (JSONObject)v;
                old.put(item.getString("name").toUpperCase(Locale.ROOT), item);
            }
            appId = base.getString("appId");
        }
        available.putAll(old);
        for (Object value : copy) {
            if (!(value instanceof JSONObject)) throw invalid("fields 中每项须为对象");
            JSONObject field = (JSONObject)value;
            String name = id(field.get("name"));
            if (!field.containsKey("choice")) {
                if (field.containsKey("componentId") || field.containsKey("attachment") || field.containsKey("addressPicker")) available.remove(name);
                continue;
            }
            if (!(field.get("choice") instanceof JSONObject)) throw invalid("choice 必须是对象");
            for (String key : Arrays.asList("addressPicker","attachment","componentSetting","componentId","fileStorage"))
                if (field.containsKey(key)) throw invalid("choice 与 "+key+" 互斥");
            for (String key : Arrays.asList("type","columnType"))
                if (field.containsKey(key) && !"TEXT".equals(BoItemBuilder.canonicalType(field.getString(key)))) throw invalid("选项列使用 TEXT");
            JSONObject prior = old.get(name);
            if (prior != null && (!"TEXT".equals(prior.getString("columnType")) || prior.getBooleanValue("fileStorage")
                    || !Arrays.asList("AWSUI.Text",COMBO,RADIO,CHECK).contains(prior.getString("componentId"))))
                throw invalid("不能覆盖其他控件或非文本字段："+name);
            JSONObject spec = field.getJSONObject("choice");
            String kind = spec.containsKey("type") ? spec.getString("type") : "select";
            if (!Arrays.asList("select","radio","checkbox").contains(kind)) throw invalid("type 只支持 select、radio、checkbox");
            field.put("componentId", "radio".equals(kind) ? RADIO : "checkbox".equals(kind) ? CHECK : COMBO);
            field.put("type", "TEXT");
            if (prior==null && !field.containsKey("length")) field.put("length", "select".equals(kind)||"radio".equals(kind)?"128":"512");
            JSONObject config = settings(spec, kind, appId);
            if (prior != null && !"AWSUI.Text".equals(prior.getString("componentId"))) {
                if (!field.getString("componentId").equals(prior.getString("componentId")))
                    throw invalid("既有选项控件不允许直接换型："+name);
                JSONObject saved = JSON.parseObject(prior.getString("componentSetting"));
                if (saved == null || !config.keySet().containsAll(saved.keySet()) ||
                        !config.getString("dataType").equals(saved.getString("dataType")))
                    throw invalid("先核对既有数据源及自定义配置："+name);
                for (String key : saved.keySet()) {
                    if (!Arrays.asList("data","mapping","display","dictKey").contains(key)
                            && !Objects.equals(config.get(key), saved.get(key)))
                        throw invalid("不能覆盖既有选项设置："+name+"."+key);
                }
            }
            if (spec.containsKey("options")) checkStatic(field, prior, spec.getJSONArray("options"), "checkbox".equals(kind));
            if (appId != null && spec.containsKey("dictKey") && checkedDicts.add(config.getString("dictKey")))
                checkDictionary(appId, config.getString("dictKey"));
            field.put("componentSetting", config.toJSONString());
            available.put(name,field);
        }
        for (Object value : copy) {
            JSONObject field = (JSONObject)value;
            if (!field.containsKey("choice")) continue;
            String name = id(field.get("name"));
            JSONObject spec = field.getJSONObject("choice");
            if (spec.containsKey("parent")) {
                String parent = id(spec.get("parent"));
                JSONObject p = available.get(parent);
                if (name.equals(parent) || p==null || !COMBO.equals(p.getString("componentId"))) throw invalid("parent 须指向同一 BO 的其他单选下拉字段");
                JSONObject settings = JSON.parseObject(p.getString("componentSetting"));
                if (settings==null || settings.getBooleanValue("multiple") || !Arrays.asList("sampleText","dictKey").contains(settings.getString("dataType")))
                    throw invalid("本版级联父项须为静态或基础字典单选下拉");
            }
        }
        return copy;
    }

    private static void checkDictionary(String appId, String key) {
        JSONArray items;
        try {
            items = SDK.getDictAPI().queryValue(appId,key);
        } catch (RuntimeException ex) {
            throw invalid("无法读取字典 "+key+"，检查 "+appId+" 对 com.actionsoft.apps.dict 的依赖及字典状态");
        }
        if (items == null || items.isEmpty())
            throw invalid("字典没有可读取的选项："+key+"，检查启用项与应用依赖");
    }

    private static void checkStatic(JSONObject field, JSONObject prior, JSONArray options, boolean multiple) {
        Set<String> codes = new LinkedHashSet<>();
        int width = 0;
        for (Object option : options) {
            String code = string(((JSONObject)option).get("code"));
            codes.add(code);
            width = Math.max(width,code.length());
        }
        if (multiple) width = String.join(",",codes).length();
        JSONObject size = field.containsKey("length") ? field : prior;
        if (size != null && size.containsKey("length") && size.getIntValue("length") < width)
            throw invalid("字段长度不足以保存选项编码，至少需要 "+width);
        JSONObject defaults = field.containsKey("defaultValue") ? field : prior;
        String value = defaults == null ? null : defaults.getString("defaultValue");
        if (value == null || value.isEmpty()) return;
        Set<String> used = new HashSet<>();
        for (String code : value.split(",",-1)) {
            if (!codes.contains(code) || !used.add(code) || (!multiple && used.size()>1))
                throw invalid("静态默认值须使用有效且不重复的选项编码");
        }
    }

    private static JSONObject settings(JSONObject spec,String kind,String appId) {
        if (SOURCES.stream().filter(spec::containsKey).count()!=1) throw invalid("options、dictKey、sourceBo 必须且只能指定一项");
        JSONObject config=new JSONObject(true);
        config.put("exportDataValidity",true);
        if ("select".equals(kind)) {
            config.put("isAdvance",false);config.put("mode","common");config.put("placeholder","");config.put("setunival",false);
            JSONObject url=new JSONObject(true);url.put("hrefSelVal","nothing");config.put("boUrlFormData",url);
        } else {
            config.put("num","5");config.put("readonlyDisplayAll",false);
            if ("checkbox".equals(kind)) {config.put("separator",",");config.put("multiple",true);}
        }
        if (spec.containsKey("options")) {
            keys(spec,"type","options");
            if (!(spec.get("options") instanceof JSONArray) || spec.getJSONArray("options").isEmpty()) throw invalid("options 须为非空数组");
            Set<String> seen=new HashSet<>();List<String> pairs=new ArrayList<>();
            for (Object value : spec.getJSONArray("options")) {
                if (!(value instanceof JSONObject)) throw invalid("选项须为 code/label 对象");
                JSONObject item=(JSONObject)value;keys(item,"code","label");
                String code=string(item.get("code")),label=string(item.get("label"));
                if (!code.matches("[A-Za-z0-9_.-]+") || !seen.add(code) || label.matches("(?s).*[|:<>\\p{Cntrl}].*"))
                    throw invalid("选项编码无效或重复，名称不可包含控制字符、冒号、竖线或尖括号");
                pairs.add(code+":"+label);
            }
            config.put("dataType","sampleText");config.put("data",String.join("|",pairs));
        } else if (spec.containsKey("dictKey")) {
            keys(spec,"type","dictKey");
            String key=string(spec.get("dictKey"));
            if (!key.matches("[A-Za-z0-9_.-]{1,128}")) throw invalid("基础字典标识无效");
            config.put("dataType","dictKey");config.put("dictKey",key);config.put("dictkeyField","");
            config.put("dkFieldS","");config.put("dkFieldValue","");
        } else {
            keys(spec,"type","sourceBo","codeField","labelField","parent","parentField");
            if (!"select".equals(kind)) throw invalid("本地 BO 取数仅支持 select");
            String name=id(spec.get("sourceBo")),code=id(spec.get("codeField")),label=id(spec.get("labelField"));
            if (!name.startsWith("BO_EU_") || code.equals(label) || spec.containsKey("parent")!=spec.containsKey("parentField"))
                throw invalid("请提供本地业务 BO、不同的编码和名称列、成对的 parent 与 parentField");
            BOModel model=BOCache.getInstance().getModelByEntityName(name);
            if (model==null || model.isDeleted() || appId==null || !appId.equals(model.getAppId()) || !"TABLE".equals(model.getEntityType())
                    || !ModelPlanService.text(model.getTarget()).isEmpty()) throw invalid("来源必须为同应用的本地业务表");
            checkColumn(model,code);checkColumn(model,label);
            String sql="SELECT "+code+", "+label+" FROM "+name;
            if (spec.containsKey("parent")) {
                String parentColumn=id(spec.get("parentField"));checkColumn(model,parentColumn);
                sql+=" WHERE "+parentColumn+" = '$"+id(spec.get("parent"))+"'";
            }
            JSONObject data=new JSONObject(true);data.put("sql",sql+" ORDER BY "+code);
            JSONObject mapping=new JSONObject(true);mapping.put("source",code);mapping.put("target","this");
            config.put("dataType","localJDBC");config.put("data",data);config.put("mapping",mapping);
            config.put("display",label);config.put("valueTrans","");
        }
        return config;
    }
    private static void checkColumn(BOModel bo,String fieldName) {
        BOItemModel field=BoDisplay63.find(bo,fieldName);
        if (!"TEXT".equals(field.getColumnType()) || !"AWSUI.Text".equals(field.getComponentId()) || field.isFileStorage())
            throw invalid("目录列须为普通文本："+fieldName);
    }
    private static String string(Object value) {
        if (!(value instanceof String) || value.toString().trim().isEmpty()) throw invalid("缺少非空字符串参数");
        return value.toString().trim();
    }
    private static String id(Object value) {
        String name=string(value).toUpperCase(Locale.ROOT);
        if (!name.matches("[A-Z_][A-Z0-9_]{0,127}")) throw invalid("无效的 BO 或字段标识");
        return name;
    }
    private static void keys(JSONObject spec,String... names) {
        if (!Arrays.asList(names).containsAll(spec.keySet())) throw invalid("存在不适用的 choice 参数");
    }
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_CHOICE",message);}
}
