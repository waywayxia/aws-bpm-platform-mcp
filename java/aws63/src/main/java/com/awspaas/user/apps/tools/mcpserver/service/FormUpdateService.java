package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.ModelChange;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Plans presentation changes against the existing 6.3 template and its model binding. */
final class FormUpdateService {
    private static final List<String> KEYS = Arrays.asList(
            "addFields", "behaviorPatch", "rulePatch", "fields", "layoutColumns", "layoutRows", "scripts", "scriptPatch", "clientType", "appId", "categoryName", "title", "boName", "boModelId");

    private FormUpdateService() {
    }

    static boolean supportedControl(String component,String type,String settings) {
        if ("AWSUI.Text".equals(component) || "AWSUI.Number".equals(component)) return true;
        if (!"AWSUI.ComboBox".equals(component) || !"TEXT".equals(type)) return false;
        try {
            JSONObject config=JSON.parseObject(settings);
            return config!=null && "dictKey".equals(config.get("dataType")) && !config.getBooleanValue("multiple")
                    && ModelPlanService.text(config.get("dictKey")).matches("[A-Za-z0-9_.-]{1,128}");
        } catch (RuntimeException ex) { return false; }
    }

    static boolean isUpdate(String modelType, String operation) {
        return ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType) && ModelBoFields.OP_UPDATE.equals(operation);
    }

    static JSONObject plan(ModelSnapshot model, Object requested) {
        JSONObject request = requestOf(requested);
        String client = clientOf(request);
        return prepare(model, request, client, FormSourceService.requireTemplate(model.modelId(), client)).spec;
    }

    static Prepared checked(ModelSnapshot model, JSONObject stored, String desiredChecksum) {
        JSONObject spec = stored == null ? null : stored.getJSONObject("desired");
        if (spec == null || !spec.containsKey("baseTemplateChecksum")) {
            throw new McpServiceException("INVALID_PLAN_CONTENT", "请用当前版本重新生成表单更新计划");
        }
        if (!ModelSnapshotService.checksum(spec).equals(desiredChecksum)) {
            throw checksumMismatch();
        }
        JSONObject request = requestOf(stored.get("requested"));
        String client = clientOf(request);
        String before = FormSourceService.requireTemplate(model.modelId(), client);
        if (!ModelSnapshotService.checksum(before).equals(spec.getString("baseTemplateChecksum"))) {
            throw new McpServiceException("STALE_BASELINE", "表单模板已变化，请重新生成计划");
        }
        Prepared prepared = prepare(model, request, client, before);
        if (!ModelSnapshotService.checksum(prepared.spec).equals(desiredChecksum)) {
            throw checksumMismatch();
        }
        return prepared;
    }

    static List<ModelChange> changes(JSONObject spec) {
        List<ModelChange> changes=new java.util.ArrayList<>();
        JSONObject patch=spec.getJSONObject("rulePatch");
        if (patch!=null && patch.getIntValue("added")>0)
            changes.add(new ModelChange("/items/"+patch.getString("itemId")+"/ruleControl",
                    ModelChange.OP_REPLACE,patch.getString("before"),patch.getString("after"),
                    patch.getString("boName")+" 新增原生规则 "+patch.getIntValue("added")+" 条"));
        String before=spec.getString("baseTemplateChecksum"),after=spec.getString("templateChecksum");
        if(!before.equals(after))changes.add(new ModelChange("/template/"+spec.getString("clientType"),
                ModelChange.OP_REPLACE,before,after,"更新已有表单模板中的标签、行布局或受管脚本"));
        return changes;
    }

    private static Prepared prepare(ModelSnapshot model, JSONObject request, String client, String before) {
        JSONObject content = (JSONObject) model.content();
        for (String key : Arrays.asList("appId", "categoryName", "title")) {
            if (request.containsKey(key) && !ModelPlanService.text(request.get(key))
                    .equals(ModelPlanService.text(content.get(key)))) {
                throw unsupported("表单更新中的 " + key + " 须与现有模型一致");
            }
        }
        if (request.containsKey("boName") || request.containsKey("boModelId")) {
            String boId = content.getJSONArray("items").getJSONObject(0).getString("boModelId");
            String boName = request.getString("boName");
            BOModel resolved = boName == null ? null : BOCache.getInstance().getModelByEntityName(boName.trim());
            if ((request.containsKey("boName") && (resolved == null || !resolved.getId().equals(boId)))
                    || (request.containsKey("boModelId") && !ModelPlanService.text(request.get("boModelId")).equals(boId))) {
                throw unsupported("表单已绑定主 BO，更新时须沿用现有 BO");
            }
        }
        if (request.containsKey("behaviorPatch")) {
            if (!"pc".equals(client) || !Arrays.asList("behaviorPatch","clientType","appId","categoryName","title","boName","boModelId").containsAll(request.keySet())
                    || !(request.get("behaviorPatch") instanceof JSONObject))
                throw unsupported("条件联动请单独使用 PC FORM UPDATE");
            return FormBehavior63.prepare(FormRules63.bindings(content,before),request.getJSONObject("behaviorPatch"),before);
        }
        if (request.containsKey("rulePatch")) {
            if (!"pc".equals(client) || !Arrays.asList("rulePatch","clientType","appId","categoryName","title","boName","boModelId").containsAll(request.keySet()))
                throw unsupported("原生规则请单独使用 PC FORM UPDATE，布局与脚本另行计划");
            JSONObject spec=new JSONObject(true);
            spec.put("clientType",client);
            spec.put("baseTemplateChecksum",ModelSnapshotService.checksum(before));
            spec.put("templateChecksum",spec.get("baseTemplateChecksum"));
            spec.put("rulePatch",FormRules63.prepare(content,request.get("rulePatch"),before));
            return new Prepared(spec,before,before);
        }
        Map<String, String> labels = new LinkedHashMap<>();
        if (request.containsKey("fields")) {
            if (!(request.get("fields") instanceof JSONArray)) {
                throw invalid("fields 必须是字段数组");
            }
            for (Object value : request.getJSONArray("fields")) {
                if (!(value instanceof JSONObject)) {
                    throw invalid("fields 中每项须提供 name 和 title");
                }
                JSONObject field = (JSONObject) value;
                if (!field.keySet().stream().allMatch(key -> "name".equals(key) || "title".equals(key))) {
                    throw unsupported("6.3GA FORM UPDATE 的 fields 仅修改显示标题，BO 字段结构使用 BO 建模工具");
                }
                String name = ModelPlanService.text(field.get("name")).toUpperCase(Locale.ROOT);
                String title = ModelPlanService.text(field.get("title"));
                if (!name.matches("[A-Z_][A-Z0-9_]*") || title.isEmpty() || labels.putIfAbsent(name, title) != null) {
                    throw invalid("字段名须有效且不能重复，字段标题不能为空: " + name);
                }
            }
        }
        Integer columns = null;
        if (request.containsKey("layoutColumns")) {
            String value = ModelPlanService.text(request.get("layoutColumns"));
            if (!value.matches("[123]")) {
                throw invalid("layoutColumns 只接受 1、2 或 3");
            }
            if (!"pc".equals(client)) {
                throw unsupported("layoutColumns 用于 PC 标准模板");
            }
            columns = Integer.valueOf(value);
        }
        Map<String,String> additions=new LinkedHashMap<>();
        if (request.containsKey("addFields")) {
            if (!request.containsKey("layoutRows") || !(request.get("addFields") instanceof JSONArray)
                    || request.getJSONArray("addFields").isEmpty() || request.getJSONArray("addFields").size()>40)
                throw invalid("addFields 需要 1 至 40 个已建主表字段名，须同时给出完整 layoutRows");
            JSONObject main=null;
            for(Object v:content.getJSONArray("items")) {
                JSONObject item=(JSONObject)v;
                if(item.getBooleanValue("grid")) continue;
                if(main!=null)throw unsupported("需要唯一主表绑定");
                main=item;
            }
            BOModel bo=main==null?null:BOCache.getInstance().getModel(main.getString("boModelId"));
            if(bo==null || bo.isDeleted() || !content.getString("appId").equals(bo.getAppId())
                    || !"TABLE".equals(bo.getEntityType()) || !ModelPlanService.text(bo.getTarget()).isEmpty())
                throw unsupported("addFields 只支持同应用本地主表");
            for(Object v:request.getJSONArray("addFields")) {
                if(!(v instanceof String)) throw invalid("addFields 只接受主表字段名");
                String name=v.toString().trim().toUpperCase(Locale.ROOT);
                if(labels.containsKey(name) || additions.containsKey(name))throw invalid("新增字段重复或与标签修改重叠："+name);
                BOItemModel col=bo.getBoItems().stream().filter(f->f!=null && !f.isDeleted() && name.equals(f.getName())).findFirst().orElse(null);
                if(col==null || !col.isDisplay() || col.isFileStorage() || !"ENTITY".equals(String.valueOf(col.getPersistenceType()))
                        || !supportedControl(col.getComponentId(),col.getColumnType(),col.getComponentSetting())
                        || !Arrays.asList("TEXT","NUMBER","MONEY").contains(col.getColumnType()))
                    throw invalid("需要已建、可显示的文本、数值或基础字典单选字段："+name);
                additions.put(name,col.getTitle());
            }
        }
        boolean scripts = request.containsKey("scripts") || request.containsKey("scriptPatch");
        boolean rows = request.containsKey("layoutRows");
        if ((rows || scripts) && !"pc".equals(client)) throw unsupported("脚本和行布局仅适配6.3GA PC模板");
        if (rows && columns != null) throw invalid("layoutRows与layoutColumns互斥");
        if (labels.isEmpty() && columns == null && !rows && !scripts) throw invalid("需要字段标题、布局或脚本变更");
        String after = FormTemplateEditor.update(before, labels, columns);
        JSONObject spec = new JSONObject(true);
        if (rows) {
            if (!(request.get("layoutRows") instanceof JSONArray)) throw invalid("layoutRows必须是数组");
            after = FormTemplateEditor.withRows(after,request.getJSONArray("layoutRows"),additions);
            if (!additions.isEmpty()) spec.put("addFields",request.getJSONArray("addFields"));
            spec.put("layoutRows", JSON.parseArray(request.getJSONArray("layoutRows").toJSONString()));
        }
        if (scripts) after = FormScripts63.patch(after, request, FormScripts63.Targets.from(content), spec);
        spec.put("clientType", client);
        spec.put("baseTemplateChecksum", ModelSnapshotService.checksum(before));
        spec.put("templateChecksum", ModelSnapshotService.checksum(after));
        if (!labels.isEmpty()) {
            spec.put("fields", request.getJSONArray("fields"));
        }
        if (columns != null) {
            spec.put("layoutColumns", columns);
        }
        return new Prepared(spec, before, after);
    }

    private static JSONObject requestOf(Object requested) {
        if (!(requested instanceof Map)) {
            throw invalid("表单更新 desiredContent 必须是对象");
        }
        JSONObject request = JSON.parseObject(JSON.toJSONString(requested));
        for (String key : request.keySet()) {
            if (!KEYS.contains(key)) {
                throw unsupported("6.3GA FORM UPDATE 不支持参数 " + key);
            }
        }
        return request;
    }

    private static String clientOf(JSONObject request) {
        String client = ModelPlanService.optionalText(request, "clientType", "pc").toLowerCase(Locale.ROOT);
        if (request.containsKey("addFields") && !"pc".equals(client)) throw unsupported("addFields 只支持 PC 标准表单");
        if ((request.containsKey("rulePatch") || request.containsKey("behaviorPatch")) && !"pc".equals(client))
            throw unsupported("6.3GA 原生规则和条件联动仅支持 PC 表单更新");
        if (!"pc".equals(client) && !"mobile".equals(client)) {
            throw invalid("clientType 只接受 pc 或 mobile");
        }
        return client;
    }

    private static McpServiceException checksumMismatch() {
        return new McpServiceException("DESIRED_CHECKSUM_MISMATCH", "表单模板目标与计划不一致");
    }

    private static McpServiceException unsupported(String message) {
        return new McpServiceException("FORM_UPDATE_UNSUPPORTED", message);
    }

    private static McpServiceException invalid(String message) {
        return new McpServiceException("INVALID_ARGUMENT", message);
    }

    static final class Prepared {
        final JSONObject spec;
        final String before;
        final String after;

        Prepared(JSONObject spec, String before, String after) {
            this.spec = spec;
            this.before = before;
            this.after = after;
        }
    }
}
