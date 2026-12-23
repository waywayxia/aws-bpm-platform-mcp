package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Compile a per-node allowlist to native formSets[].boPropertys. */
final class FieldAccess7 {
    private FieldAccess7() {}

    static JSONArray forTask(String app, String formId, JSONObject task) {
        if (formId == null || formId.trim().isEmpty() || !(task.get("fieldAccess") instanceof JSONObject))
            throw invalid("fieldAccess 需要有效 formId 和权限对象");
        if (task.containsKey("fieldPermissions")) throw invalid("fieldAccess 与原生 fieldPermissions 互斥");
        FormModel form = com.actionsoft.bpms.form.design.cache.FormCache.getInstance().getModel(formId);
        if (form==null || form.isDeleted() || !form.getAppId().equals(app) || !com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy.isAppAllowed(app)) throw invalid("请选择同应用表单");
        if (form.getFormItems() == null) throw invalid("表单缺少 BO 绑定");
        Map<String,String> fields = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        int main = 0;
        for (FormItemModel item : form.getFormItems()) {
            if (item == null || item.getBoModelId() == null || item.getBoModelId().trim().isEmpty()) continue;
            String id = item.getBoModelId();
            BOModel bo = BOCache.getInstance().getModel(id);
            if (bo == null || !app.equals(bo.getAppId()) || bo.isDeleted() || bo.getBoItems() == null || !seen.add(id))
                throw invalid("BO 绑定缺失或重复，无法唯一确定权限对象");
            if (!item.isGrid()) main++;
            String prefix = item.isGrid() ? bo.getName().toUpperCase(Locale.ROOT) + "." : "";
            for (BOItemModel field : bo.getBoItems()) {
                if (field == null || field.isDeleted()) continue;
                String name = prefix + field.getName().toUpperCase(Locale.ROOT);
                if (fields.put(name, id) != null) throw invalid("字段重复：" + name);
            }
        }
        if (main != 1 || fields.isEmpty()) throw invalid("fieldAccess 需要一个主 BO 及可识别的字段");
        JSONObject ops = task.getJSONObject("formPermissions");
        return compile(fields, task.getJSONObject("fieldAccess"), ops != null && ops.getBooleanValue("readonly"));
    }

    static JSONArray compile(Map<String,String> fields, JSONObject spec, boolean readonly) {
        if (!Arrays.asList("editable", "hidden").containsAll(spec.keySet()) || !spec.containsKey("editable"))
            throw invalid("fieldAccess 需要 editable 数组，可选 hidden 数组");
        Set<String> editable = select(fields, spec, "editable");
        Set<String> hidden = select(fields, spec, "hidden");
        if (readonly && !editable.isEmpty()) throw invalid("整表只读与可编辑字段冲突");
        if (!Collections.disjoint(editable, hidden)) throw invalid("同一字段不能同时隐藏和可编辑");
        JSONArray result = new JSONArray();
        for (Map.Entry<String,String> item : fields.entrySet()) {
            String name = item.getKey();
            JSONObject p = new JSONObject(true);
            p.put("id", "obj_" + UUID.randomUUID().toString().replace("-", ""));
            p.put("boDefId", item.getValue());
            p.put("fieldName", name.substring(name.lastIndexOf('.') + 1));
            p.put("isDisplay", !hidden.contains(name)); p.put("display", p.get("isDisplay"));
            p.put("isModify", editable.contains(name)); p.put("modify", p.get("isModify"));
            p.put("isACSetting", false); p.put("aCSetting", false);
            result.add(p);
        }
        return result;
    }

    private static Set<String> select(Map<String,String> fields, JSONObject spec, String key) {
        Set<String> result = new HashSet<>();
        if (!spec.containsKey(key)) return result;
        if (!(spec.get(key) instanceof JSONArray)) throw invalid(key + " 必须是字段数组");
        for (Object value : spec.getJSONArray(key)) {
            if (!(value instanceof String)) throw invalid("字段名须为字符串");
            String name = ((String)value).trim().toUpperCase(Locale.ROOT);
            if (!fields.containsKey(name) || !result.add(name)) throw invalid("字段不存在或重复：" + name);
        }
        return result;
    }

    private static McpServiceException invalid(String msg) { return new McpServiceException("INVALID_FIELD_ACCESS", msg); }
}
