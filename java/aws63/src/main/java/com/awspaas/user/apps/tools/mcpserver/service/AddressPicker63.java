package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Native 6.3 PC address book. Field mapping belongs to the BO, not the HTML template. */
final class AddressPicker63 {
    static final String COMPONENT = "AWSUI.Address";
    private AddressPicker63() {}

    static JSONArray prepare(JSONArray fields, JSONObject base) {
        if (fields == null || fields.stream().noneMatch(v -> v instanceof JSONObject && ((JSONObject)v).containsKey("addressPicker"))) return fields;
        JSONArray copy = JSON.parseArray(fields.toJSONString());
        Map<String,JSONObject> previous = new LinkedHashMap<>();
        if (base != null && base.getJSONArray("items") != null) {
            for (Object v : base.getJSONArray("items")) {
                JSONObject old = (JSONObject)v;
                previous.put(key(old.getString("name")), old);
            }
        }
        Map<String,String> types = new LinkedHashMap<>();
        Set<String> nonTextTargets = new HashSet<>();
        for (Map.Entry<String,JSONObject> e : previous.entrySet()) {
            JSONObject item = e.getValue();
            if (item.getBooleanValue("fileStorage") || !"AWSUI.Text".equals(item.getString("componentId"))) nonTextTargets.add(e.getKey());
        }
        for (Map.Entry<String,JSONObject> e : previous.entrySet()) types.put(e.getKey(),e.getValue().getString("columnType"));
        Set<String> controls = new HashSet<>(), targets = new HashSet<>();
        for (Object v : copy) {
            if (!(v instanceof JSONObject)) throw invalid("字段须为对象");
            JSONObject field = (JSONObject)v;
            String name = key(field.getString("name"));
            String type = field.getString("type");
            if (type == null) type = field.getString("columnType");
            if (field.containsKey("componentId") && !"AWSUI.Text".equals(field.get("componentId"))) nonTextTargets.add(name);
            if (field.containsKey("addressPicker")) {
                controls.add(name);
                if (type == null && !previous.containsKey(name)) { type = "TEXT"; field.put("type",type); }
            }
            if (type != null) types.put(name,BoItemBuilder.canonicalType(type));
        }
        for (Object v : copy) {
            JSONObject field = (JSONObject)v;
            if (!field.containsKey("addressPicker")) continue;
            String name = key(field.getString("name"));
            if (!"TEXT".equals(types.get(name)) || !(field.get("addressPicker") instanceof JSONObject))
                throw invalid("地址簿需要 TEXT 字段和 addressPicker 对象");
            if (field.containsKey("componentId") || field.containsKey("componentSetting")) throw invalid("addressPicker 与手写组件配置互斥");
            JSONObject old = previous.get(name);
            if (old != null && (!"TEXT".equals(old.getString("columnType")) || old.getBooleanValue("fileStorage")
                    || !Arrays.asList("AWSUI.Text",COMPONENT).contains(old.getString("componentId"))))
                throw invalid("仅支持将文本或地址簿字段配置为选择器");
            JSONObject spec = field.getJSONObject("addressPicker");
            if (old != null && COMPONENT.equals(old.getString("componentId"))) {
                String raw = old.getString("componentSetting");
                if (raw != null && !raw.trim().isEmpty()) {
                    JSONObject prior = JSON.parseObject(raw);
                    JSONObject options = prior.getJSONObject("addressSetting");
                    if (!ModelPlanService.text(prior.get("companyList")).isEmpty()
                            || (options != null && (!ModelPlanService.text(options.get("rootDetpId")).isEmpty()
                            || !ModelPlanService.text(options.get("filterClass")).isEmpty()
                            || !ModelPlanService.text(options.get("sourceDataClass")).isEmpty()))) {
                        throw invalid("已有组织范围或自定义数据源，请在设计器保留原有过滤配置");
                    }
                    if (!Objects.equals(spec.getString("type"),prior.getString("addressType")))
                        throw invalid("已有人员和部门选择器不可互换，请另设业务字段");
                }
            }
            JSONObject setting = settings(name,spec);
            boolean user = "user".equals(spec.getString("type"));
            for (String target : setting.getString(user ? "targetField" : "deptTargetField").split(",")) {
                if (!"TEXT".equals(types.get(target)) || (!name.equals(target) && (controls.contains(target) || nonTextTargets.contains(target))) || !targets.add(target))
                    throw invalid("回填目标缺失、非文本、指向其他选择器或重复："+target);
            }
            if (spec.containsKey("current")) {
                if (field.containsKey("defaultValue")) throw invalid("current 和 defaultValue 不可同时指定");
                field.put("defaultValue",spec.getBooleanValue("current") ? (user ? "@uid" : "@departmentId()") : "");
            }
            if (old == null && !field.containsKey("length")) field.put("length",spec.getBooleanValue("multiple") ? "512" : "128");
            field.put("componentId", COMPONENT);
            field.put("componentSetting", setting.toJSONString());
        }
        return copy;
    }

    static JSONObject settings(String name, JSONObject spec) {
        if (!Arrays.asList("type","multiple","current","nameField","deptIdField","deptNameField").containsAll(spec.keySet()))
            throw invalid("未知 addressPicker 参数");
        boolean user = "user".equals(spec.get("type"));
        if (!user && !"dept".equals(spec.get("type"))) throw invalid("type 只支持 user 或 dept");
        for (String flag : Arrays.asList("multiple","current"))
            if (spec.containsKey(flag) && !(spec.get(flag) instanceof Boolean)) throw invalid(flag+" 必须是布尔值");
        if (!user && (spec.containsKey("deptIdField") || spec.containsKey("deptNameField"))) throw invalid("部门选择器用 nameField 回填部门名称");
        boolean multi = spec.getBooleanValue("multiple");
        JSONObject config = new JSONObject(true), options = new JSONObject(true);
        config.put("placeholder", ""); config.put("addressType", user ? "user" : "dept");config.put("isLiveSearch",true);
        config.put("addressSetting",options);
        options.put("delimiter", user ? " " : ","); options.put("choiceType", multi ? "multiple" : "single");
        options.put("leafType",user ? "user" : "dept");
        List<String> source = new ArrayList<>(), target = new ArrayList<>();
        source.add(user ? "UID" : "DEPTID");target.add(key(name));
        append(spec,"nameField",user ? "USERNAME" : "DEPTNAME",source,target);
        if (user) {
            config.put("isAdvMode",true);config.put("companyList","");
            options.put("rootDetpId","");options.put("teamId","");options.put("isDisplayMap",false);
            options.put("isMapFormat",false);options.put("hideSubDeptAsCompany",false);
            options.put("layerFrom","");options.put("layerTo","");options.put("range","department|team");
            options.put("itemDisplayType","all");options.put("filterClass","");options.put("sourceDataClass","");
            append(spec,"deptIdField","DEPTID",source,target);append(spec,"deptNameField","DEPTNAME",source,target);
        } else {
            config.put("range","all");config.put("isFullDeptPath",false);
        }
        config.put(user ? "sourceField" : "deptSourceField",String.join(",",source));
        config.put(user ? "targetField" : "deptTargetField",String.join(",",target));
        return config;
    }

    private static void append(JSONObject spec,String option,String column,List<String> source,List<String> target) {
        if (!spec.containsKey(option)) return;
        if (!(spec.get(option) instanceof String)) throw invalid(option+" 需要文本字段名");
        source.add(column);target.add(key(spec.getString(option)));
    }

    static String route(String formId, JSONObject route) {
        if (!Arrays.asList("type","field").containsAll(route.keySet()) || !(route.get("field") instanceof String))
            throw invalid("formUser 只需 field 指定主表人员字段");
        String name = key(route.getString("field"));
        FormModel form = FormSourceService.FormCacheHolder.model(formId);
        if (form == null || form.getFormItems() == null) throw invalid("formUser 需要节点绑定表单");
        BOModel bo = null;
        for (FormItemModel item : form.getFormItems()) {
            if (item == null || item.isGrid() || ModelPlanService.text(item.getBoModelId()).isEmpty()) continue;
            if (bo != null) throw invalid("formUser 只支持一个主 BO");
            bo = BOCache.getInstance().getModel(item.getBoModelId());
        }
        BOItemModel field = BoDisplay63.find(bo,name);
        if (!COMPONENT.equals(field.getComponentId())) throw invalid("formUser 需要主表单选人员地址簿");
        checkRoute(name,JSON.parseObject(field.getComponentSetting()));
        return bo.getName()+"."+name;
    }

    static void checkRoute(String name, JSONObject config) {
        if (config == null || !"user".equals(config.getString("addressType")) || config.getJSONObject("addressSetting")==null
                || !"single".equals(config.getJSONObject("addressSetting").getString("choiceType"))
                || !"UID".equals(config.getString("sourceField")==null ? "" : config.getString("sourceField").split(",",-1)[0])
                || !name.equals(config.getString("targetField")==null ? "" : config.getString("targetField").split(",",-1)[0]))
            throw invalid("formUser 要求将 UID 写入本字段的单选人员地址簿");
    }

    private static String key(String value) {
        String s = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!s.matches("[A-Z_][A-Z0-9_]{0,127}")) throw invalid("字段名不合法");
        return s;
    }
    private static McpServiceException invalid(String reason) {return new McpServiceException("INVALID_ADDRESS_PICKER",reason);}
}
