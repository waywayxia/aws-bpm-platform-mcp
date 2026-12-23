package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把表单绑定到流程的用户任务节点（6.3GA 的 {@code aws:formSet}）。
 *
 * <h2>表示的两层差异</h2>
 *
 * <p>同一个绑定在磁盘 bpmn 与设计器 define 里键名不同，改定义时容易踩：</p>
 *
 * <table border="1">
 *   <tr><th>位置</th><th>BO 引用键名</th></tr>
 *   <tr><td>磁盘 bpmn：{@code <aws:boProperty boId="...">}</td><td><b>boId</b></td></tr>
 *   <tr><td>define JSON：{@code boPropertys[].boDefId}</td><td><b>boDefId</b></td></tr>
 * </table>
 *
 * <p>本类按 <b>define</b> 的表示生成（{@code boDefId}），因为写入走
 * {@code CONSOLE_M_PROCESS_DESIGNER_SAVE}，平台会自己转成 bpmn 的 {@code boId}。</p>
 *
 * <h2>formSets 结构（实测）</h2>
 *
 * <pre>
 * [{"formId":"&lt;表单 id&gt;","orderIndex":0,"copyConfig":"","historyConfig":"",
 *   "boPropertys":[{"id":"obj_...","fieldName":"TITLE",
 *                   "boDefId":"&lt;BO id&gt;","isDisplay":true,"isModify":true,
 *                   "display":true,"modify":true,"isACSetting":false,"aCSetting":false}]}]
 * </pre>
 */
public final class ProcessFormService {

    /**
     * 为流程的指定用户任务生成 {@code formSets} 数组。
     *
     * <p>字段清单从表单绑定的主表 BO 读取——与平台自动生成的一致，
     * 全字段 {@code isDisplay/isModify=true}。</p>
     */
    public JSONArray buildFormSets(String formDefId) {
        FormModel form = FormCache.getInstance().getModel(formDefId);
        if (form == null || form.isDeleted()) {
            throw new McpServiceException("MODEL_NOT_FOUND", "表单不存在: " + formDefId);
        }
        String boDefId = "";
        List<FormItemModel> items = form.getFormItems();
        if (items != null) {
            for (FormItemModel item : items) {
                if (item == null || item.isGrid()) {
                    continue;
                }
                String candidate = text(item.getBoModelId());
                if (!candidate.isEmpty()) {
                    boDefId = candidate;
                    break;
                }
            }
        }
        if (boDefId.isEmpty()) {
            throw new McpServiceException(
                    "FORM_NOT_BOUND",
                    "表单未绑定主表 BO，无法生成表单字段授权: " + formDefId);
        }

        JSONArray boPropertys = new JSONArray();
        com.actionsoft.bpms.bo.design.model.BOModel bo =
                com.actionsoft.bpms.bo.design.cache.BOCache.getInstance().getModel(boDefId);
        // 实测参考流程：业务字段全部绑定（不过滤系统字段）。
        // 6.3 的 BOItemModel 没有 isSystemField()，按 getBoItems() 全量生成。
        if (bo != null && bo.getBoItems() != null) {
            for (com.actionsoft.bpms.bo.design.model.BOItemModel field : bo.getBoItems()) {
                if (field == null || Compat.isBlank(field.getName())) {
                    continue;
                }
                JSONObject p = new JSONObject(true);
                p.put("id", objId());
                p.put("fieldName", text(field.getName()));
                // 🔴 define 里是 boDefId（bpmn 里是 boId）
                p.put("boDefId", boDefId);
                p.put("isDisplay", true);
                p.put("isModify", true);
                p.put("display", true);
                p.put("modify", true);
                p.put("isACSetting", false);
                p.put("aCSetting", false);
                boPropertys.add(p);
            }
        }

        JSONObject formSet = new JSONObject(true);
        formSet.put("formId", formDefId);
        formSet.put("orderIndex", 0);
        formSet.put("copyConfig", "");
        formSet.put("historyConfig", "");
        formSet.put("boPropertys", boPropertys);

        JSONArray sets = new JSONArray();
        sets.add(formSet);
        return sets;
    }

    /** 摘要，便于调用方确认绑了哪些字段。 */
    public Map<String, Object> describe(JSONArray formSets) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        if (formSets == null || formSets.isEmpty()) {
            result.put("bound", false);
            return result;
        }
        JSONObject first = formSets.getJSONObject(0);
        JSONArray props = first.getJSONArray("boPropertys");
        result.put("bound", true);
        result.put("formId", first.getString("formId"));
        result.put("formTitle", first.getString("formTitle"));
        result.put("fieldCount", props == null ? 0 : props.size());
        return result;
    }

    private static String objId() {
        String hex = java.util.UUID.randomUUID().toString().replace("-", "");
        return "obj_" + hex;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
