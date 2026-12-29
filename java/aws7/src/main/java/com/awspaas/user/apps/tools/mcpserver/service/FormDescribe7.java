package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.util.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph7.*;

/** Read a PC form from the 7 native designer and metadata. Never render the page or run its providers. */
public final class FormDescribe7 implements McpActionHandler {
    @Override public String actionCode() {return "form.describe";}

    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> args) {
        if (user==null || !com.actionsoft.sdk.local.SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN","读取表单设计配置需要系统管理员");
        try { return read(user,capability,args); }
        catch (com.alibaba.fastjson.JSONException | ClassCastException | NumberFormatException ex) {
            throw new McpServiceException("INVALID_MODEL_FORMAT","表单原生配置格式异常，请核对设计器",ex);
        }
    }
    private static JSONObject read(UserContext user,McpCapabilityDefinition capability,Map<String,Object> args) {
        String fid=ModelPlanService.text(args.get("formDefId")), pid=ModelPlanService.text(args.get("processDefId"));
        JSONObject process=null;
        if (!pid.isEmpty()) {
            Map<String,Object> query=new LinkedHashMap<>();query.put("processDefId",pid);query.put("maxPaths",1);
            process=(JSONObject)new ProcessDescribe7().execute(user,capability,query);
        }
        fid=resolve(fid,process);
        ModelSnapshotService snapshots=new ModelSnapshotService();
        ModelSnapshot form=snapshots.discover("FORM",fid,user.getSessionId());
        JSONObject model=(JSONObject)form.content();String app=text(model,"appId");allowed(app);
        JSONArray items=model.getJSONArray("items");
        if (items==null || items.isEmpty()) throw new McpServiceException("INVALID_MODEL_FORMAT","表单没有数据源");
        Map<String,JSONObject> bos=new LinkedHashMap<>();JSONObject hashes=new JSONObject(true);
        if (items.size()>100) throw new McpServiceException("FORM_TOO_LARGE","表单项超过 100 个");
        for (Object raw:items) {
            String bid=text((JSONObject)raw,"boModelId");
            if (bid.isEmpty() || bos.containsKey(bid)) continue;
            try {
                ModelSnapshot snapshot=snapshots.discover("BO",bid,user.getSessionId());
                JSONObject bo=(JSONObject)snapshot.content();allowed(text(bo,"appId"));
                bos.put(bid,bo);hashes.put(bid,snapshot.checksum());
            } catch (McpServiceException ex) {
                if (!"MODEL_NOT_FOUND".equals(ex.errorCode())) throw ex;
            }
        }
        PlatformCmdClient platform=new PlatformCmdClient();
        JSONObject fc=designer(user.getSessionId(),app,fid,model,platform);
        JSONObject result=project(user.getSessionId(),app,fc,bos,platform);
        result.putAll(pick(model,"title","categoryName","appId","versionNo","designVersion"));
        result.put("formDefId",fid);result.put("clientType","pc");
        result.put("checksum",form.checksum());result.put("boChecksums",hashes);
        if (process!=null) result.put("process",permissions(process,fid,result.getJSONArray("tables"),result.getJSONArray("issues")));
        return result;
    }

    // Only refine a failed designer read. Never mutate a cached model during inspection.
    static McpServiceException designerFailure(JSONObject model, McpServiceException failure) {
        if (!"500".equals(failure.errorCode()) || !(model.get("items") instanceof JSONArray items))
            return failure;
        for (Object raw : items) {
            if (!(raw instanceof JSONObject item) || !Boolean.TRUE.equals(item.get("grid"))) continue;
            Object rules=item.get("ruleControl");
            if ((rules instanceof String text && text.strip().matches("\\[\\s*\\]"))
                    || (rules instanceof JSONArray list && list.isEmpty()))
                return new McpServiceException("FORM_GRID_EMPTY_RULE_ARRAY",
                        "设计器读取失败，发现子表 ruleControl 为空数组，请核对日志并备份模型后修复",failure);
        }
        return failure;
    }

    static JSONObject designer(String sid,String app,String fid,JSONObject model,PlatformCmdClient platform) {
        Map<String,String> params=new LinkedHashMap<>();
        params.put("appId",app);params.put("categoryName",text(model,"categoryName"));params.put("formDefId",fid);
        for(String key:List.of("formTitle","templateId","formDataSource","formItemId","extParam")) params.put(key,"");
        JSONObject response;
        try {
            response=platform.call(sid,"CONSOLE_M_FORM_DESIGNER_PLUS_GETJSON",params);
        } catch (McpServiceException failure) {
            throw designerFailure(model,failure);
        }
        JSONObject context=response.getJSONObject("formContext");
        if (context==null) context=response.getJSONObject("formDesignContext");
        JSONObject fc=context==null?null:context.getJSONObject("formConfig");
        if (fc==null || !fid.equals(fc.getString("id")))
            throw new McpServiceException("FORM_BASELINE_UNAVAILABLE","未读取到匹配的 7 设计器表单配置");
        return fc;
    }

    static JSONObject project(String sid,String app,JSONObject fc,Map<String,JSONObject> bos,PlatformCmdClient platform) {
        return project(sid,app,fc,bos,platform,null);
    }
    static JSONObject project(String sid,String app,JSONObject fc,Map<String,JSONObject> bos,PlatformCmdClient platform,ImpactReferences7 match) {
        return new FormDesign7(bos,(source,name)->{
            allowed(source);
            return platform.call(sid,"CONSOLE_M_XMLDICT_MAIN_PAGE_JSON",
                    Map.of("appId",source,"type","dic","dictName",name,"isCreateNotSaveModel","false"));
        },match).describe(fc,app);
    }

    private static void allowed(String app) {
        if (app.isEmpty() || !ApplyPolicy.isAppAllowed(app)) throw new McpServiceException("FORBIDDEN","表单或绑定 BO 超出应用范围");
    }
    static String resolve(String requested,JSONObject process) {
        if (process==null) {
            if (requested.isEmpty()) throw new McpServiceException("INVALID_ARGUMENT","请提供 formDefId 或 processDefId");
            return requested;
        }
        Set<String> forms=new LinkedHashSet<>();
        for (Object n:process.getJSONArray("nodes")) for (Object raw:array((JSONObject)n,"forms")) {
            String f=text((JSONObject)raw,"formId");if (!f.isEmpty()) forms.add(f);
        }
        if (!requested.isEmpty() && !forms.contains(requested)) throw new McpServiceException("FORM_NOT_BOUND","指定流程版本未绑定该表单");
        if (!requested.isEmpty()) return requested;
        if (forms.isEmpty()) throw new McpServiceException("FORM_NOT_BOUND","指定流程版本没有绑定表单");
        if (forms.size()!=1) throw new McpServiceException("AMBIGUOUS_FORM","该版本有多张表单，请从 process.describe 的 formCatalog 选择 formDefId");
        return forms.iterator().next();
    }

    static JSONObject permissions(JSONObject process,String fid,JSONArray tables,JSONArray issues) {
        JSONObject ctx=pick(process,"processDefId","processName","versionId","versionNo","minorVersion","versionStatus","runningProcessDefId","checksum");
        JSONArray nodes=new JSONArray(),differences=new JSONArray();
        Map<String,Map<String,String>> matrix=new LinkedHashMap<>();
        Map<String,String> references=new LinkedHashMap<>();
        Set<String> mainFields=new HashSet<>();
        Map<String,String> gridNames=new LinkedHashMap<>();
        for (Object t:tables) {
            JSONObject table=(JSONObject)t;
            if (table.getBooleanValue("grid")) gridNames.put(text(table,"itemId"),text(table,"boName"));
            for(Object f:array(table,"fields")) {
                String key=text(table,"boDefId")+"."+text((JSONObject)f,"name");
                references.put(key,text(table,"boName")+"."+text((JSONObject)f,"name"));
                if (!table.getBooleanValue("grid")) mainFields.add(key);
            }
        }
        for (Object n:process.getJSONArray("nodes")) {
            JSONObject task=(JSONObject)n;
            for (Object raw:array(task,"forms")) {
                JSONObject form=(JSONObject)raw;if (!fid.equals(form.get("formId"))) continue;
                String id=text(task,"id");JSONObject row=pick(task,"id","title");
                row.put("events",array(task,"events"));
                row.put("access",text(form,"access"));
                if (form.containsKey("operations")) row.put("operations",pick(form.getJSONObject("operations"),
                        "isFormDataAdd","isFormDataModify","isFormDataRemove","isSaveRequired"));
                JSONArray grids=new JSONArray();row.put("grids",grids);
                for (Object value:array(form,"grids")) {
                    JSONObject grid=pick((JSONObject)value,"itemId","isFormDataAdd","isFormDataRemove","isFIRefBtn","isFISaveMainWhenAdded");
                    String key=text(grid,"itemId");
                    if (gridNames.containsKey(key)) grid.put("boName",gridNames.get(key));
                    else issue(issues,"UNKNOWN_PERMISSION_GRID",id,"子表操作权限未匹配表单项");
                    grids.add(grid);
                }
                if (form.containsKey("exchangeActions")) row.put("exchangeActions",array(form,"exchangeActions"));
                Map<String,String> modes=new HashMap<>();
                for (Object f:array(form,"fields")) {
                    JSONObject field=(JSONObject)f;String key=text(field,"boDefId")+"."+text(field,"fieldName");
                    if (!references.containsKey(key)) issue(issues,"UNKNOWN_PERMISSION_FIELD",id,"节点字段权限引用未匹配当前 BO 的字段 "+text(field,"fieldName"));
                    if (modes.put(key,text(field,"access"))!=null) issue(issues,"DUPLICATE_PERMISSION",id,"字段权限重复");
                }
                JSONObject grouped=new JSONObject(true);
                for (Map.Entry<String,String> entry:references.entrySet()) {
                    String mode=modes.getOrDefault(entry.getKey(),"unlisted");
                    grouped.computeIfAbsent(mode,k->new JSONArray());grouped.getJSONArray(mode).add(entry.getValue());
                    matrix.computeIfAbsent(entry.getValue(),k->new LinkedHashMap<>()).put(id,mode);
                }
                // Missing grid columns are common. Only flag partial main-table lists, not platform defaults.
                Set<String> listed=new HashSet<>(modes.keySet());listed.retainAll(mainFields);
                if (!listed.isEmpty() && listed.size()<mainFields.size())
                    issue(issues,"MAIN_PERMISSION_GAP",id,"主表权限清单未覆盖当前全部字段，核对 unlisted 与版本差异");
                row.put("fields",grouped);nodes.add(row);
            }
        }
        matrix.forEach((field,modes)->{
            if (new HashSet<>(modes.values()).size()>1) {
                JSONObject diff=new JSONObject(true);diff.put("field",field);diff.put("byTaskId",modes);differences.add(diff);
            }
        });
        Set<String> access=new LinkedHashSet<>();
        for (Object node:nodes) access.add(text((JSONObject)node,"access"));
        ctx.put("accessVaries",access.size()>1);
        ctx.put("issues",array(process,"issues"));
        ctx.put("nodes",nodes);ctx.put("fieldDifferences",differences);return ctx;
    }
    static void issue(JSONArray issues,String code,String target,String message) {
        JSONObject info=new JSONObject(true);info.put("code",code);info.put("target",target);info.put("message",message);issues.add(info);
    }
}
