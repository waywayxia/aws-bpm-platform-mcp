package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Native 7 event bindings. The patch path preserves unrelated definitions and binding metadata. */
final class FormScriptSupport {
    private static final Set<String> FORM = Set.of("formOnload", "beforeFormOnload", "beforeFormSave", "afterFormSave", "beforeFormChange");
    private static final Set<String> GRID = Set.of("tableBeforeLoad", "beforeLoadData", "tableAfterLoad", "createDataBefore", "editActived", "editClosed", "saveDataBefore", "saveDataAfter", "removeDataBefore", "removeDataAfter", "insertDataBefore", "insertDataAfter", "openRowData", "openRowDataAfter");
    private static final Set<String> READ_GRID = Set.of("tableBeforeLoad", "beforeLoadData", "tableAfterLoad", "removeDataBefore", "removeDataAfter", "insertDataBefore", "insertDataAfter", "openRowData", "openRowDataAfter");
    private static final Set<String> TYPES = Set.of("FORM", "FIELD", "GRID", "GRID_FIELD", "GRID_BUTTON");
    private static final JSONObject COMPONENT_EVENTS = loadRegistry();
    private FormScriptSupport() {}

    private static JSONObject loadRegistry() {
        try (InputStream in = FormScriptSupport.class.getClassLoader().getResourceAsStream("form-script-events-7.json")) {
            if (in == null) throw new IllegalStateException("missing form script event registry");
            return JSON.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getJSONObject("components");
        } catch (Exception e) { throw new IllegalStateException("cannot load form script event registry", e); }
    }

    static void validateInput(JSONObject input) {
        if (input.containsKey("scripts") && input.containsKey("scriptPatch")) throw error("INVALID_ARGUMENT", "scripts和scriptPatch不能同时提供");
        if (input.containsKey("scripts")) {
            if (!(input.get("scripts") instanceof JSONArray scripts)) throw error("INVALID_ARGUMENT", "scripts必须为数组，显式[]才清空");
            validateEntries(scripts, false);
        }
        if (input.containsKey("scriptPatch")) {
            if (!(input.get("scriptPatch") instanceof JSONObject patch)) throw error("INVALID_ARGUMENT", "scriptPatch必须为对象");
            for (String k : patch.keySet()) if (!Set.of("upsert", "removeIds").contains(k)) throw error("INVALID_ARGUMENT", "未知scriptPatch参数：" + k);
            JSONArray upsert = arrayOrEmpty(patch, "upsert"), remove = arrayOrEmpty(patch, "removeIds");
            validateEntries(upsert, true);
            Set<String> ids = new HashSet<>();
            for (Object value : remove) {
                if (!(value instanceof String id) || id.isBlank() || !ids.add(id)) throw error("INVALID_ARGUMENT", "removeIds必须为不重复的脚本ID");
            }
            for (Object value : upsert) if (ids.contains(((JSONObject) value).getString("id"))) throw error("INVALID_ARGUMENT", "同一脚本不能同时删除和更新");
        }
    }

    private static JSONArray arrayOrEmpty(JSONObject obj, String key) {
        if (!obj.containsKey(key)) return new JSONArray();
        if (!(obj.get(key) instanceof JSONArray a) || a.size() > 100) throw error("INVALID_ARGUMENT", key + "必须为最多100项的数组");
        return a;
    }

    private static void validateEntries(JSONArray scripts, boolean patch) {
        if (scripts.size() > 100) throw error("INVALID_ARGUMENT", "每次最多修改100个脚本");
        Set<String> ids = new HashSet<>();
        for (Object item : scripts) {
            if (!(item instanceof JSONObject script)) throw error("INVALID_ARGUMENT", "脚本条目必须为对象");
            for (String k : script.keySet()) if (!Set.of("id", "name", "action", "target", "code").contains(k)) throw error("INVALID_ARGUMENT", "未知脚本参数：" + k);
            String id = text(script.get("id"));
            if (id.isEmpty() || id.length() > 128 || !ids.add(id)) throw error("INVALID_ARGUMENT", "脚本需要唯一且不超过128字符的id");
            if (script.containsKey("code") && (!(script.get("code") instanceof String) || script.getString("code").length() > 30000)) throw error("INVALID_ARGUMENT", "脚本code必须为不超过30000字符的字符串");
            if (!patch && (!script.containsKey("code") || text(script.get("action")).isEmpty())) throw error("INVALID_ARGUMENT", "完整脚本需要action和code");
            if (script.containsKey("action") && text(script.get("action")).isEmpty()) throw error("INVALID_ARGUMENT", "action不能为空");
            if (script.containsKey("target")) {
                if (!(script.get("target") instanceof JSONObject target)) throw error("INVALID_ARGUMENT", "target必须为对象");
                for (String k : target.keySet()) if (!Set.of("type", "fieldName", "boName", "buttonId", "buttonName").contains(k)) throw error("INVALID_ARGUMENT", "未知脚本目标参数：" + k);
                String type = text(target.get("type"));
                if (!TYPES.contains(type)) throw error("INVALID_ARGUMENT", "target.type只支持FORM/FIELD/GRID/GRID_FIELD/GRID_BUTTON");
                if (Set.of("FIELD", "GRID_FIELD").contains(type) && text(target.get("fieldName")).isEmpty()) throw error("INVALID_ARGUMENT", type + "需要fieldName");
                if (type.startsWith("GRID") && text(target.get("boName")).isEmpty()) throw error("INVALID_ARGUMENT", type + "需要boName");
                if (type.equals("GRID_BUTTON") && (text(target.get("buttonId")).isEmpty() == text(target.get("buttonName")).isEmpty())) throw error("INVALID_ARGUMENT", "GRID_BUTTON需要且只需buttonId或buttonName之一");
                Set<String> allowed = new HashSet<>(Set.of("type"));
                if (type.startsWith("GRID")) allowed.add("boName");
                if (type.equals("FIELD") || type.equals("GRID_FIELD")) allowed.add("fieldName");
                if (type.equals("GRID_BUTTON")) allowed.addAll(Set.of("buttonId", "buttonName"));
                if (!allowed.containsAll(target.keySet())) throw error("INVALID_ARGUMENT", "目标类型不接受提供的字段定位参数");
            }
            // Reject unsupported names at plan time; component-specific checks run after target resolution.
            if (script.containsKey("action") && !knownAction(script.getString("action"))) throw error("UNSUPPORTED_FORM_EVENT", "未知或未适配的脚本事件：" + script.getString("action"));
        }
    }

    private static boolean knownAction(String action) {
        if (FORM.contains(action) || GRID.contains(action) || "grid_button_click".equals(action)) return true;
        for (Object value : COMPONENT_EVENTS.values()) if (value instanceof JSONArray a && a.contains(action)) return true;
        return false;
    }

    static void apply(JSONObject formConfig, JSONObject input) {
        validateInput(input);
        if (!input.containsKey("scripts") && !input.containsKey("scriptPatch")) return;
        JSONObject event = input.containsKey("scripts") ? emptyEvent() : copyEvent(formConfig.get("event"));
        JSONArray data = event.getJSONArray("data");
        JSONObject relation = event.getJSONObject("relation");
        assertUniqueDefinitions(data);
        if (input.containsKey("scripts")) {
            for (Object value : input.getJSONArray("scripts")) upsert(formConfig, data, relation, (JSONObject) value, false);
        } else {
            JSONObject patch = input.getJSONObject("scriptPatch");
            for (Object id : arrayOrEmpty(patch, "removeIds")) {
                removeDefinition(data, String.valueOf(id));
                removeBindings(relation, String.valueOf(id));
            }
            for (Object value : arrayOrEmpty(patch, "upsert")) upsert(formConfig, data, relation, (JSONObject) value, true);
        }
        // Commit only after every definition and target has passed; a bad second entry leaves the input intact.
        formConfig.put("event", event);
    }

    private static JSONObject copyEvent(Object raw) {
        if (raw == null) return emptyEvent();
        if (!(raw instanceof JSONObject)) throw error("INVALID_FORM_EVENTS", "已有event不是对象，不能安全合并");
        JSONObject event = JSON.parseObject(JSON.toJSONString(raw));
        if (event.isEmpty()) return emptyEvent();
        if (!(event.get("data") instanceof JSONArray) || !(event.get("relation") instanceof JSONObject)) throw error("INVALID_FORM_EVENTS", "已有event缺少data/relation，不能安全合并");
        return event;
    }

    private static JSONObject emptyEvent() {
        JSONObject event = new JSONObject(true);event.put("data",new JSONArray());event.put("relation",new JSONObject(true));return event;
    }

    private static void assertUniqueDefinitions(JSONArray data) {
        Set<String> ids = new HashSet<>();
        for (Object v : data) if (!(v instanceof JSONObject d) || text(d.get("id")).isEmpty() || !ids.add(d.getString("id"))) throw error("INVALID_FORM_EVENTS", "已有脚本ID缺失或重复，不能安全修改");
    }

    private static void upsert(JSONObject fc, JSONArray data, JSONObject relations, JSONObject script, boolean patch) {
        String id = script.getString("id");JSONObject old = null;
        for (Object v : data) if (id.equals(((JSONObject)v).getString("id"))) old = (JSONObject)v;
        if (old == null && (!script.containsKey("code") || text(script.get("action")).isEmpty())) throw error("INVALID_ARGUMENT", "新增脚本需要action和code：" + id);
        JSONObject entry = old == null ? new JSONObject(true) : JSON.parseObject(old.toJSONString());
        entry.put("id",id);
        if (script.containsKey("code")) entry.put("code",script.getString("code"));
        if (script.containsKey("name")) entry.put("name",script.getString("name"));
        entry.putIfAbsent("name",id);
        boolean rebind = old == null || script.containsKey("action") || script.containsKey("target");
        if (rebind) {
            if (old != null && text(script.get("action")).isEmpty()) throw error("INVALID_ARGUMENT", "变更事件目标时需明确action：" + id);
            Binding binding = resolve(fc, script);
            removeBindings(relations,id);
            JSONObject group = relations.getJSONObject(binding.boId());
            if (group == null) {group = new JSONObject(true);relations.put(binding.boId(),group);}
            Object raw = group.get(binding.key());
            if (raw != null && !(raw instanceof JSONArray)) throw error("INVALID_FORM_EVENTS", "原绑定路径不是数组，不能覆盖");
            JSONArray actions = raw == null ? new JSONArray() : (JSONArray)raw;
            JSONObject action = new JSONObject(true);action.put("eventId",id);action.put("actionId",script.getString("action"));actions.add(action);group.put(binding.key(),actions);
        } else if (!hasBinding(relations,id)) throw error("INVALID_FORM_EVENTS", "脚本没有有效绑定，请明确action和target：" + id);
        if (old == null) data.add(entry); else data.set(data.indexOf(old),entry);
    }

    private record Binding(String boId, String key) {}

    private static Binding resolve(JSONObject fc, JSONObject script) {
        JSONObject target = script.getJSONObject("target");String type = target == null ? "FORM" : target.getString("type");
        String action = script.getString("action"), boId = text(fc.get("boDefId")), key = "actions";
        if (boId.isEmpty()) throw error("INVALID_FORM_EVENTS", "表单缺少主BO定义ID");
        if ("FORM".equals(type)) {if (!FORM.contains(action)) throw unsupported(type,action);return new Binding(boId,key);}
        if ("FIELD".equals(type)) {
            JSONObject field = unique(array(fc,"fields"),"fieldName",target.getString("fieldName"));
            requireComponentEvent(field.getString("componentId"),action);key = identity(field,"id");
        } else {
            List<JSONObject> grids = new ArrayList<>();collectGrids(fc,grids);
            JSONObject grid = unique(new JSONArray(new ArrayList<>(grids)),"boDefName",target.getString("boName"));
            boId = identity(grid,"boDefId");
            if ("GRID_FIELD".equals(type)) {
                if (!"AWSUI.AjaxTable".equals(component(grid))) throw error("UNSUPPORTED_SCRIPT_TARGET", "当前子表列事件仅适配PC AjaxTable");
                JSONObject field = unique(array(grid,"columnModel"),"fieldName",target.getString("fieldName"));
                requireComponentEvent(field.getString("componentId"),action);key = identity(field,"id");
            } else if ("GRID_BUTTON".equals(type)) {
                if (!"grid_button_click".equals(action)) throw unsupported(type,action);
                JSONObject setting = grid.getJSONObject("gridSetting");
                JSONArray buttons = setting == null ? new JSONArray() : array(setting,"customButtons");
                JSONObject button = unique(buttons,target.containsKey("buttonId")?"id":"btnName",target.getString(target.containsKey("buttonId")?"buttonId":"buttonName"));
                key = "actions__button__" + identity(button,"id");
            } else {
                String comp = component(grid);
                if (!("AWSUI.AjaxTable".equals(comp) ? GRID : Set.of("AWSUI.CommonTable","AWSUI.TreeTable","AWSUI.GanttTable","AWSUI.MultiColumnTable").contains(comp) ? READ_GRID : Set.<String>of()).contains(action)) throw unsupported(comp,action);
            }
        }
        return new Binding(boId,key);
    }

    private static String component(JSONObject grid) {JSONObject setting=grid.getJSONObject("gridSetting");return setting==null?"":text(setting.get("componentId"));}
    private static void requireComponentEvent(String component, String action) {
        JSONArray events = COMPONENT_EVENTS.getJSONArray(component);
        if (events == null || !events.contains(action)) throw unsupported(component,action);
    }
    private static void collectGrids(JSONObject fc,List<JSONObject> out) {
        for (Object v : array(fc,"grids")) if (v instanceof JSONObject grid) out.add(grid);
        JSONObject nested=fc.getJSONObject("fieldGrids");if(nested!=null)for(Object v:nested.values())if(v instanceof JSONObject grid)out.add(grid);
    }
    private static JSONObject unique(JSONArray values,String key,String requested) {
        JSONObject found=null;
        for(Object v:values)if(v instanceof JSONObject obj && text(obj.get(key)).equalsIgnoreCase(text(requested))) {
            if(found!=null)throw error("AMBIGUOUS_SCRIPT_TARGET","目标不唯一："+requested);found=obj;
        }
        if(found==null)throw error("SCRIPT_TARGET_NOT_FOUND","找不到脚本目标："+requested);return found;
    }
    private static String identity(JSONObject value,String key) {String id=text(value.get(key));if(id.isEmpty())throw error("INVALID_FORM_EVENTS","脚本目标缺少原生标识："+key);return id;}
    private static JSONArray array(JSONObject obj,String key) {Object v=obj.get(key);return v instanceof JSONArray a?a:new JSONArray();}
    private static void removeDefinition(JSONArray data,String id) {data.removeIf(v->v instanceof JSONObject d && id.equals(d.getString("id")));}
    private static void removeBindings(Object node,String id) {
        if(node instanceof JSONObject obj)for(Object v:obj.values())removeBindings(v,id);
        else if(node instanceof JSONArray a) {a.removeIf(v->v instanceof JSONObject obj && id.equals(obj.getString("eventId")));for(Object v:a)removeBindings(v,id);}
    }
    private static boolean hasBinding(Object node,String id) {
        if(node instanceof JSONObject obj) {if(id.equals(obj.getString("eventId")))return true;for(Object v:obj.values())if(hasBinding(v,id))return true;}
        else if(node instanceof JSONArray a)for(Object v:a)if(hasBinding(v,id))return true;
        return false;
    }
    private static String text(Object v){return v==null?"":v.toString().trim();}
    private static McpServiceException unsupported(String component,String action){return error("UNSUPPORTED_FORM_EVENT",component+"不支持或尚未适配事件："+action);}
    private static McpServiceException error(String code,String message){return new McpServiceException(code,message);}
}
