package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Version manager operations. The source definition and the highest version number are independent. */
public final class ProcessVersions63 implements McpActionHandler {
    private final boolean create;
    private final PlatformCmdClient platform = new PlatformCmdClient();
    public ProcessVersions63(boolean create) { this.create = create; }
    public String actionCode() { return create ? "process.version.create_draft" : "process.version.list"; }

    static void requireAdmin(UserContext user) {
        if (!SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN", "流程版本管理需要系统管理员");
    }

    static ProcessDefinition requireTarget(UserContext user,String id) {
        requireAdmin(user);
        ProcessDefinition def;
        try { def=SDK.getRepositoryAPI().getProcessDefinition(id); }
        catch (com.actionsoft.exception.AWSObjectNotFindException e) {
            throw new McpServiceException("MODEL_NOT_FOUND","流程定义不存在",e);
        }
        if (def == null || !id.equals(def.getId())) throw new McpServiceException("MODEL_NOT_FOUND", "流程定义不存在");
        if (!ApplyPolicy.isAppAllowed(def.getAppId())) throw new McpServiceException("FORBIDDEN", "目标应用不允许建模");
        check(!empty(def.getVersionId()) && !empty(def.getProcessGroupId()), "流程缺少版本或分组信息");
        return def;
    }

    @Override public Map<String,Object> execute(UserContext user, McpCapabilityDefinition cap, Map<String,Object> args) {
        String id = ModelPlanService.requiredText(args, "processDefId");
        ProcessDefinition def = requireTarget(user,id);
        if (!create) return list(user,def);
        String key = "PROCESS_VERSION:" + def.getVersionId();
        Semaphore lock = ApplyLocks.acquire(key);
        try {
            JSONObject before = list(user,def);
            requireSource(before,id,args.get("expectedMaxVersionNo"));
            return copy(user,def,before);
        } finally { ApplyLocks.release(key,lock); }
    }

    static void requireSource(JSONObject versions, String id, Object expected) {
        if (!id.equals(versions.getString("runningProcessDefId")))
            throw new McpServiceException("NOT_RUNNING_VERSION", "请指定当前运行版 " + versions.getString("runningProcessDefId"));
        if (!versions.getJSONArray("draftIds").isEmpty())
            throw new McpServiceException("DRAFT_EXISTS", "已有草稿，请先检查 " + versions.getJSONArray("draftIds"));
        if (expected != null && !String.valueOf(expected).equals(versions.getString("maxVersionNo")))
            throw new McpServiceException("STALE_BASELINE", "版本列表已变化，请重新查询");
    }

    JSONObject list(UserContext user, ProcessDefinition def) {
        Map<String,String> p = new LinkedHashMap<>();
        p.put("appId",def.getAppId()); p.put("processDefId",def.getId()); p.put("groupId",def.getProcessGroupId());
        JSONObject data = platform.call(user.getSessionId(),"CONSOLE_M_PROCESS_VERSION_MANAGER_DATA_JSON",p);
        JSONObject result = summarize(data.getJSONArray("data"),def.getId());
        result.put("appId",def.getAppId()); result.put("versionId",def.getVersionId());
        result.put("processGroupId",def.getProcessGroupId());
        return result;
    }

    static JSONObject summarize(JSONArray rows, String target) {
        check(rows != null && !rows.isEmpty(), "未读取到版本列表");
        JSONObject result = new JSONObject(true);
        JSONArray versions = new JSONArray(), drafts = new JSONArray();
        Set<String> ids = new HashSet<>(); Set<Integer> numbers = new HashSet<>();
        int max = 0; String running = "";
        for (int i=0; i<rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String id = row.getString("ID"); Integer no = integer(row,"versionNo"), status = integer(row,"versionStatus");
            check(!empty(id) && ids.add(id) && no != null && no>0 && numbers.add(no)
                    && status != null && status>=-1 && status<=1,"版本列表状态或标识异常");
            if (status==1) { check(running.isEmpty(),"存在多个运行版"); running=id; }
            if (status==0) drafts.add(id);
            max = Math.max(no,max);
            JSONObject item = new JSONObject(true);
            item.put("processDefId",id); item.put("versionNo",no); item.put("versionStatus",status);
            versions.add(item);
        }
        check(ids.contains(target), "版本列表缺少目标定义");
        result.put("versions",versions); result.put("runningProcessDefId",running);
        result.put("draftIds",drafts); result.put("maxVersionNo",max);
        return result;
    }

    private JSONObject copy(UserContext user, ProcessDefinition def, JSONObject before) {
        String sid=user.getSessionId(), source=def.getId(), app=def.getAppId();
        String op="newversion|"+def.getVersionId()+"|"+before.getIntValue("maxVersionNo");
        ModelSnapshotService snapshots = new ModelSnapshotService(platform);
        JSONObject original=(JSONObject)snapshots.discover("PROCESS",source,sid).content();
        Map<String,String> p=new LinkedHashMap<>();
        p.put("appId",app); p.put("processDefId",source); p.put("operateType",op);
        JSONObject draft=platform.call(sid,"CONSOLE_M_PROCESS_DESIGNER_DEFINE_DATA_JSON",p);
        String candidate=draft.getString("uuid");
        check(!empty(candidate) && !source.equals(candidate) && sameGraph(original,draft),"设计器底稿与源版不符");
        JSONObject fresh=list(user,def);
        requireSource(fresh,source,before.get("maxVersionNo"));
        check(fresh.equals(before),"保存前版本列表已变化");
        p.clear(); p.put("appId",app); p.put("processDefId",""); p.put("op",op);
        p.put("define",draft.toJSONString()); p.put("message","[]"); p.put("isAjax","true");
        JSONObject saved;
        try { saved=platform.call(sid,"CONSOLE_M_PROCESS_DESIGNER_SAVE",p); }
        catch (RuntimeException e) { throw new McpServiceException("DRAFT_RESULT_UNKNOWN","保存结果未知，请查版本列表，勿自动重试",e); }
        if ("failure".equals(saved.getString("result"))) throw new McpServiceException("PROCESS_SAVE_FAILED","设计器拒绝保存草稿，请核对版本列表");
        String id=saved.getString("processDefId");
        try {
            JSONObject after=list(user,def);
            JSONArray versions=after.getJSONArray("versions");
            check("success".equals(saved.getString("result")) && !empty(id) && source.equals(after.getString("runningProcessDefId"))
                    && after.getJSONArray("draftIds").equals(Collections.singletonList(id))
                    && versions.size()==before.getJSONArray("versions").size()+1 && versions.containsAll(before.getJSONArray("versions"))
                    && after.getIntValue("maxVersionNo")==before.getIntValue("maxVersionNo")+1,"版本回读异常");
            JSONObject actual=(JSONObject)snapshots.discover("PROCESS",id,sid).content();
            JSONObject meta=actual.getJSONObject("processProperties");
            check(def.getVersionId().equals(meta.getString("versionId")) && def.getProcessGroupId().equals(meta.getString("processGroupId"))
                    && Integer.valueOf(0).equals(meta.getInteger("versionStatus")) && after.getInteger("maxVersionNo").equals(meta.getInteger("versionNo"))
                    && sameGraph(original,actual),"复制后的流程图未通过回读");
            after.put("draftProcessDefId",id); after.put("verified",true); after.put("published",false);
            return after;
        } catch (RuntimeException e) {
            throw new McpServiceException("DRAFT_NOT_VERIFIED","保存已请求，请查询版本列表核对草稿 "+id+"，勿自动重试",e);
        }
    }

    // The platform reassigns field binding IDs. Keep the BO, field, visibility and edit flags in the comparison.
    static boolean sameGraph(JSONObject source, JSONObject target) {
        JSONObject a=ProcessReadback.project(source,true), b=ProcessReadback.project(target,true);
        for (JSONObject graph : Arrays.asList(a,b)) {
            for (Object entry : graph.getJSONObject("elements").values()) {
                JSONObject aws=((JSONObject)entry).getJSONObject("AWSProperties");
                if (aws==null || !aws.containsKey("formSets")) continue;
                for (Object form : (List<?>)aws.get("formSets")) {
                    List<?> fields=(List<?>)((Map<?,?>)form).get("boPropertys");
                    if (fields!=null) for (Object field : fields) ((Map<?,?>)field).remove("id");
                }
            }
        }
        return a.equals(b);
    }
    private static Integer integer(JSONObject row,String key) {
        try { return Integer.valueOf(row.getString(key)); }
        catch (NumberFormatException e) { return null; }
    }
    private static boolean empty(String s) { return s==null || s.trim().isEmpty(); }
    private static void check(boolean ok,String message) {
        if (!ok) throw new McpServiceException("PROCESS_VERSION_INVALID",message);
    }
}
