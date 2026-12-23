package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.JSONArray;
import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import java.util.*;

/** Read the requested concrete definition, even if a newer draft exists. */
public final class ProcessDescribe63 implements McpActionHandler {
    @Override public String actionCode() { return "process.describe"; }

    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> args) {
        String id=ModelPlanService.requiredText(args,"processDefId");
        ProcessDefinition def=ProcessVersions63.requireTarget(user,id);
        int limit=32;
        if (args.containsKey("maxPaths")) {
            try { limit=Integer.parseInt(String.valueOf(args.get("maxPaths"))); }
            catch (NumberFormatException e) { limit=0; }
            if (limit<1 || limit>128) throw new McpServiceException("INVALID_ARGUMENT","maxPaths 须为 1 到 128 的整数");
        }
        ModelSnapshot snapshot=new ModelSnapshotService().discover("PROCESS",id,user.getSessionId());
        JSONObject graph=(JSONObject)snapshot.content();
        JSONObject meta=graph.getJSONObject("processProperties");
        JSONObject versions=new ProcessVersions63(false).list(user,def);
        JSONObject selected=null;
        for (Object item:versions.getJSONArray("versions")) {
            JSONObject row=(JSONObject)item;
            if (id.equals(row.getString("processDefId"))) selected=row;
        }
        if (selected==null || meta==null || !def.getVersionId().equals(meta.getString("versionId"))
                || !def.getProcessGroupId().equals(meta.getString("processGroupId"))
                || !selected.getInteger("versionNo").equals(meta.getInteger("versionNo"))
                || !selected.getInteger("versionStatus").equals(meta.getInteger("versionStatus")))
            throw new McpServiceException("PROCESS_VERSION_CONFLICT","版本表和设计图不一致，请重新读取");
        JSONObject result;
        try { result=ProcessGraph63.describe(graph,limit); }
        catch (com.alibaba.fastjson.JSONException | ClassCastException | NumberFormatException ex) {
            throw new McpServiceException("INVALID_MODEL_FORMAT","流程业务属性格式异常，请用 model.discover 核对原图",ex);
        }
        result.put("formCatalog",catalog(result));
        result.putAll(selected);result.put("appId",def.getAppId());result.put("versionId",def.getVersionId());
        result.put("processGroupId",def.getProcessGroupId());result.put("runningProcessDefId",versions.getString("runningProcessDefId"));
        result.put("checksum",snapshot.checksum());
        return result;
    }

    // Resolve only IDs actually bound by a form. Never fetch templates or business rows.
    private static JSONArray catalog(JSONObject result) {
        JSONArray forms=new JSONArray();Set<String> seen=new HashSet<>();
        for (Object raw:result.getJSONArray("nodes")) {
            JSONObject node=(JSONObject)raw;
            if (!node.containsKey("forms")) continue;
            for (Object binding:node.getJSONArray("forms")) {
                String fid=((JSONObject)binding).getString("formId");
                if (!seen.add(fid)) continue;
                JSONObject description=new JSONObject(true);description.put("formId",fid);forms.add(description);
                try {
                    FormModel model=FormSourceService.FormCacheHolder.model(fid);
                    if (model==null || !ApplyPolicy.isAppAllowed(model.getAppId())) {
                        unresolved(result,fid); continue;
                    }
                    description.put("title",model.getTitle());JSONArray tables=new JSONArray();description.put("tables",tables);
                    if (model.getFormItems()==null) {unresolved(result,fid);continue;}
                    for (FormItemModel item:model.getFormItems()) {
                        if (item==null || item.getBoModelId()==null || item.getBoModelId().isEmpty()) continue;
                        BOModel bo=BOCache.getInstance().getModel(item.getBoModelId());
                        if (bo==null || bo.isDeleted() || !ApplyPolicy.isAppAllowed(bo.getAppId())) {unresolved(result,fid);continue;}
                        JSONObject table=new JSONObject(true);table.put("itemId",item.getId());table.put("grid",item.isGrid());
                        table.put("boDefId",bo.getId());table.put("boName",bo.getName());table.put("title",bo.getTitle());
                        JSONObject fields=new JSONObject(true);
                        if (bo.getBoItems()!=null) for (BOItemModel field:bo.getBoItems())
                            if (field!=null && !field.isDeleted()) fields.put(field.getName(),field.getTitle());
                        table.put("fieldTitles",fields);tables.add(table);
                    }
                } catch (McpServiceException e) { unresolved(result,fid); }
            }
        }
        return forms;
    }
    private static void unresolved(JSONObject result,String id) {
        JSONObject issue=new JSONObject(true);issue.put("elementId",id);issue.put("code","UNRESOLVED_FORM");
        issue.put("message","表单或 BO 元数据不可用，请核对模型绑定和范围");result.getJSONArray("issues").add(issue);
    }
}
