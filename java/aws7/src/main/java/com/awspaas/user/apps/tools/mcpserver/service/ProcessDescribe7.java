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
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.bpms.form.design.cache.FormCache;

/** Read the requested concrete definition, even if a newer draft exists. */
public final class ProcessDescribe7 implements McpActionHandler {
    @Override public String actionCode() { return "process.describe"; }

    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> args) {
        if (user==null || !SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN","流程说明需要系统管理员权限");
        String id=ModelPlanService.requiredText(args,"processDefId");
        try { return describe(user,id,args); }
        catch (com.actionsoft.exception.BPMNDefException ex) { throw invalidDefinition(ex); }
    }
    static McpServiceException invalidDefinition(RuntimeException ex) {
        return new McpServiceException("INVALID_MODEL_FORMAT","平台无法加载流程定义，请核对原设计图和定义版本，勿按不存在重建",ex);
    }
    private static JSONObject describe(UserContext user,String id,Map<String,Object> args) {
        ProcessDefinition def;
        try {def=SDK.getRepositoryAPI().getProcessDefinition(id);}
        catch (com.actionsoft.exception.AWSObjectNotFindException ex) {
            throw new McpServiceException("MODEL_NOT_FOUND","未找到指定流程定义",ex);
        }
        if (def==null || !id.equals(def.getId())) throw new McpServiceException("MODEL_NOT_FOUND","须指定具体流程定义 ID");
        if (!ApplyPolicy.isAppAllowed(def.getAppId())) throw new McpServiceException("FORBIDDEN","不允许读取该应用");
        int limit=32;
        if (args.containsKey("maxPaths")) {
            try { limit=Integer.parseInt(String.valueOf(args.get("maxPaths"))); }
            catch (NumberFormatException e) { limit=0; }
            if (limit<1 || limit>128) throw new McpServiceException("INVALID_ARGUMENT","maxPaths 须为 1 到 128 的整数");
        }
        ModelSnapshot snapshot=new ModelSnapshotService().discover("PROCESS",id,user.getSessionId());
        JSONObject graph=(JSONObject)snapshot.content();
        JSONObject result;
        String running;
        try {
            JSONObject meta=ProcessGraph7.object(graph.get("processProperties"));
            if (meta==null || def.getVersionId()==null || def.getProcessGroupId()==null
                    || !def.getVersionId().equals(meta.getString("versionId"))
                    || !def.getProcessGroupId().equals(meta.getString("processGroupId"))
                    || !Objects.equals(def.getVersionNo(),meta.getInteger("versionNo"))
                    || !Objects.equals(def.getVersionStatus(),meta.getInteger("versionStatus"))) throw conflict();
            JSONObject versions=new PlatformCmdClient().call(user.getSessionId(),"CONSOLE_M_PROCESS_VERSION_MANAGER_DATA_JSON",
                    Map.of("appId",def.getAppId(),"processDefId",id,"groupId",def.getProcessGroupId()));
            running=checkVersions(versions,id,def.getVersionNo(),def.getMinorVersion(),def.getVersionStatus());
            result=ProcessGraph7.describe(graph,limit);
        } catch (com.alibaba.fastjson.JSONException | ClassCastException | NumberFormatException ex) {
            throw new McpServiceException("INVALID_MODEL_FORMAT","流程业务属性格式异常，请用 model.discover 核对原图",ex);
        }
        result.put("formCatalog",catalog(result));
        result.put("processDefId",id);result.put("appId",def.getAppId());result.put("versionId",def.getVersionId());
        result.put("versionNo",def.getVersionNo());result.put("minorVersion",def.getMinorVersion());
        result.put("versionStatus",def.getVersionStatus());result.put("processGroupId",def.getProcessGroupId());
        result.put("runningProcessDefId",running);result.put("checksum",snapshot.checksum());
        return result;
    }

    // Version manager uses "1.0"; compare components, never parse a version as a float.
    static String checkVersions(JSONObject data,String id,int major,int minor,int status) {
        JSONArray rows=data.getJSONArray("data");
        if (rows==null || rows.isEmpty() || (data.containsKey("totalRecords") && data.getIntValue("totalRecords")!=rows.size()))
            throw conflict();
        String running="";
        Set<String> seen=new HashSet<>();
        for (int i=0;i<rows.size();i++) {
            JSONObject row=rows.getJSONObject(i);
            String key=row.getString("ID");Integer state=row.getInteger("versionStatus");
            if (key==null || key.isBlank() || !seen.add(key) || state==null) throw conflict();
            if (state==1) {
                if (!running.isEmpty()) throw conflict();
                running=key;
            }
            if (id.equals(key)) {
                String version=row.getString("versionNo");
                if (status!=state || (!(major+"."+minor).equals(version) && !(minor==0 && String.valueOf(major).equals(version)))) throw conflict();
            }
        }
        if (!seen.contains(id)) throw conflict();
        return running;
    }
    private static McpServiceException conflict() {
        return new McpServiceException("PROCESS_VERSION_CONFLICT","版本列表不完整或与流程定义不一致，请核对具体版本");
    }

    // Resolve only IDs actually bound by a form. Never fetch templates or business rows.
    private static JSONArray catalog(JSONObject result) {
        JSONArray forms=new JSONArray();Set<String> seen=new HashSet<>();
        for (Object raw:result.getJSONArray("nodes")) {
            JSONObject node=(JSONObject)raw;
            if (!node.containsKey("forms")) continue;
            for (Object binding:node.getJSONArray("forms")) {
                String fid=((JSONObject)binding).getString("formId");
                if (fid==null || fid.isBlank()) { unresolved(result,"process"); continue; }
                if (!seen.add(fid)) continue;
                JSONObject description=new JSONObject(true);description.put("formId",fid);forms.add(description);
                try {
                    FormModel model=FormCache.getInstance().getModel(fid);
                    if (model==null || model.isDeleted() || !ApplyPolicy.isAppAllowed(model.getAppId())) {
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
