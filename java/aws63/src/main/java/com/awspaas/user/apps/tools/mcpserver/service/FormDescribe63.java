package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.util.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph63.*;

/** Read a PC form from its exact template and design metadata. Never render the page or run its providers. */
public final class FormDescribe63 implements McpActionHandler {
    @Override public String actionCode() {return "form.describe";}

    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> args) {
        if (!com.actionsoft.sdk.local.SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN","读取表单设计配置需要系统管理员");
        String fid=ModelPlanService.text(args.get("formDefId")), pid=ModelPlanService.text(args.get("processDefId"));
        JSONObject process=null;
        if (!pid.isEmpty()) {
            Map<String,Object> query=new LinkedHashMap<>();query.put("processDefId",pid);query.put("maxPaths",1);
            process=(JSONObject)new ProcessDescribe63().execute(user,capability,query);
        }
        fid=resolve(fid,process);
        ModelSnapshotService snapshots=new ModelSnapshotService();
        ModelSnapshot form=snapshots.discover("FORM",fid,user.getSessionId());
        JSONObject model=(JSONObject)form.content();String app=text(model,"appId");allowed(app);
        JSONArray items=model.getJSONArray("items");
        if (items==null || items.isEmpty()) throw new McpServiceException("INVALID_MODEL_FORMAT","表单没有数据源");
        Map<String,JSONObject> bos=new LinkedHashMap<>();JSONObject hashes=new JSONObject(true);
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
        String html=FormSourceService.requireTemplate(fid,"pc");
        if (html.length()>2097152) throw new McpServiceException("FORM_TOO_LARGE","模板超过 2 Mi 字符，请单独检查源码");
        FormComponents63 components=new FormComponents63(user.getSessionId(),app);
        JSONObject result=describe(fid,model,html,bos,process,components);
        result.put("checksum",form.checksum());result.put("boChecksums",hashes);
        return result;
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

    static JSONObject describe(String fid,JSONObject model,String html,Map<String,JSONObject> bos,JSONObject process,FormComponents63 components) {
        JSONObject result=pick(model,"title","categoryName","appId");
        result.put("formDefId",fid);result.put("clientType","pc");result.put("templateChecksum",ModelSnapshotService.checksum(html));
        JSONArray issues=new JSONArray(),tables=new JSONArray(),rules=new JSONArray();
        Map<String,Set<String>> names=new LinkedHashMap<>();Set<String> main=new LinkedHashSet<>();
        List<String> grids=new ArrayList<>();int mains=0;
        for (Object raw:model.getJSONArray("items")) {
            JSONObject item=(JSONObject)raw;String bid=text(item,"boModelId");boolean grid=item.getBooleanValue("grid");
            JSONObject bo=bos.get(bid);String name=text(bo,"name");
            JSONObject table=new JSONObject(true);tables.add(table);table.put("itemId",item.getString("id"));
            table.put("boDefId",bid);table.put("boName",name);table.put("grid",grid);
            if (grid) {
                grids.add(name);table.put("slot","Grid"+grids.size());
                JSONObject settings=config(item,"gridSetting",issues,bid);
                table.put("renderType",text(settings,"renderType"));
                table.putAll(pick(item,"hiddenAddBtn","hiddenHead","pageLimit","hiddenFields"));
                table.put("gridOptions",pick(settings,"displayTitle","freezeCols","grouping","wrap","gridStyle"));
            } else mains++;
            if (bo==null) { issue(issues,"MISSING_BO",bid,"表单项未找到绑定 BO");continue; }
            table.put("title",bo.getString("title"));
            Set<String> columns=new LinkedHashSet<>();
            if (names.put(name,columns)!=null) issue(issues,"DUPLICATE_BO",name,"同一 BO 重复绑定，按表单项 ID 确认");
            for (Object f:array(bo,"items")) columns.add(text((JSONObject)f,"name"));
            if (!grid) main.addAll(columns);
        }
        if (mains!=1) issue(issues,"MAIN_BINDING",fid,"主表数量不为一，请检查数据源和模板");
        JSONArray layout=FormLayout63.parse(html,main,grids,issues);
        JSONObject scripts=FormHooks63.inspect(html,names,main,grids,layout,issues);
        for (int i=0;i<tables.size();i++) {
            JSONObject table=tables.getJSONObject(i),item=model.getJSONArray("items").getJSONObject(i);
            JSONObject bo=bos.get(text(table,"boDefId"));if (bo==null) continue;
            String name=text(table,"boName");JSONArray fields=new JSONArray();table.put("fields",fields);
            for (Object raw:array(bo,"items")) {
                JSONObject col=(JSONObject)raw;
                JSONObject field=pick(col,"name","title","columnType","length","nullable","display","componentId","persistenceType","fileStorage");
                for (String prop:Arrays.asList("calcFormula","displayRule","validateRule")) {
                    if (!text(col,prop).isEmpty()) field.put(prop+"Configured",true);
                }
                JSONObject config=components.component(col,name,names,scripts.getJSONObject("multiMappings"),issues);
                if (!config.isEmpty()) field.put("component",config);
                fields.add(field);
            }
            FormHooks63.rules(item,name,names,rules,issues);
        }
        scripts.remove("multiMappings");
        if (!text(model,"jsEvent").isEmpty() || !text(model,"fieldShowMap").isEmpty())
            issue(issues,"EXTRA_FORM_SETTINGS",fid,"表单有额外事件或显示配置，请查原始模型");
        result.put("layout",layout);result.put("tables",tables);result.put("scripts",scripts);result.put("rules",rules);
        if (process!=null) result.put("process",permissions(process,fid,tables,issues));
        result.put("issues",issues);return result;
    }

    static JSONObject permissions(JSONObject process,String fid,JSONArray tables,JSONArray issues) {
        JSONObject ctx=pick(process,"processDefId","processName","versionId","versionNo","versionStatus","runningProcessDefId","checksum");
        JSONArray nodes=new JSONArray(),differences=new JSONArray();
        Map<String,Map<String,String>> matrix=new LinkedHashMap<>();
        Map<String,String> references=new LinkedHashMap<>();
        Set<String> mainFields=new HashSet<>();
        for (Object t:tables) {
            JSONObject table=(JSONObject)t;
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
                String id=text(task,"id");JSONObject row=pick(task,"id","title","events");
                row.putAll(pick(form,"access","operations","grids","exchangeActions"));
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
        ctx.put("nodes",nodes);ctx.put("fieldDifferences",differences);return ctx;
    }
    static JSONObject config(JSONObject parent,String key,JSONArray issues,String target) {
        String raw=text(parent,key);
        if (!raw.isEmpty()) {
            try {JSONObject o=parent.getJSONObject(key);if(o!=null)return o;}
            catch (RuntimeException ex) {issue(issues,"INVALID_CONFIG",target,"配置不是可解析的对象 "+key);}
        }
        return new JSONObject(true);
    }
    static void issue(JSONArray issues,String code,String target,String message) {
        JSONObject info=new JSONObject(true);info.put("code",code);info.put("target",target);info.put("message",message);issues.add(info);
    }
}
