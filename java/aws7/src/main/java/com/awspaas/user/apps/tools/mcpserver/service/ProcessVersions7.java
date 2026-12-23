package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Designer version lineage. No publication, deployment or instance migration. */
public final class ProcessVersions7 implements McpActionHandler {
    private static final Set<String> BUSY=ConcurrentHashMap.newKeySet();
    private final boolean create;
    private final PlatformCmdClient platform=new PlatformCmdClient();
    public ProcessVersions7(boolean create) {this.create=create;}
    @Override public String actionCode() {return create?"process.version.create_draft":"process.version.list";}

    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition cap,Map<String,Object> args) {
        if (user==null || !SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN","流程版本管理需要系统管理员");
        String id=ModelPlanService.requiredText(args,"processDefId");
        try {
            ProcessDefinition def=definition(id);
            String sid=user.getSessionId();
            if (!create) return counts(list(sid,def));
            String key=def.getVersionId();
            if (!BUSY.add(key)) throw new McpServiceException("PLAN_BUSY","同一流程正在复制版本，请重新查询");
            try {return copy(user,def,args);} finally {BUSY.remove(key);}
        } catch (com.actionsoft.exception.BPMNDefException e) {throw ProcessDescribe7.invalidDefinition(e);}
    }
    static ProcessDefinition requireTarget(UserContext user,String id) {
        if (user==null || !SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN","流程加审需要系统管理员");
        return definition(id);
    }
    private static ProcessDefinition definition(String id) {
        ProcessDefinition d;
        try {d=SDK.getRepositoryAPI().getProcessDefinition(id);}
        catch (com.actionsoft.exception.AWSObjectNotFindException e) {
            throw new McpServiceException("MODEL_NOT_FOUND","流程定义不存在",e);
        }
        if (d==null || !id.equals(d.getId())) throw new McpServiceException("MODEL_NOT_FOUND","须提供具体定义 ID");
        if (!ApplyPolicy.isAppAllowed(d.getAppId())) throw new McpServiceException("FORBIDDEN","应用超出范围");
        check(d.getVersionId()!=null && !d.getVersionId().isBlank() && d.getProcessGroupId()!=null && !d.getProcessGroupId().isBlank(),"缺少谱系或流程组");
        return d;
    }
    private JSONObject list(String sid,ProcessDefinition def) {
        JSONObject data=platform.call(sid,"CONSOLE_M_PROCESS_VERSION_MANAGER_DATA_JSON",
                Map.of("appId",def.getAppId(),"processDefId",def.getId(),"groupId",def.getProcessGroupId()));
        JSONObject out=summarize(data,def.getId());
        for (Object value:out.getJSONArray("versions")) {
            JSONObject row=(JSONObject)value;
            ProcessDefinition d=definition(row.getString("processDefId"));
            check(def.getAppId().equals(d.getAppId()) && def.getVersionId().equals(d.getVersionId())
                    && def.getProcessGroupId().equals(d.getProcessGroupId()) && d.getVersionStatus()==row.getIntValue("versionStatus")
                    && d.getVersionNo()==row.getIntValue("versionNo") && d.getMinorVersion()==row.getIntValue("minorVersion"),"版本与缓存不一致");
        }
        out.put("appId",def.getAppId());out.put("versionId",def.getVersionId());out.put("processGroupId",def.getProcessGroupId());
        out.put("supportsMinor",SDK.getAppAPI().getPropertyBooleanValue("_platform.infra","supportMajorMinorVersion",false));
        return out;
    }
    // Never use the manager's HTML processCount as the number of unfinished instances.
    private static JSONObject counts(JSONObject out) {
        boolean complete=true;long known=0;
        for (Object value:out.getJSONArray("versions")) {
            JSONObject row=(JSONObject)value;
            try {
                long n=SDK.getProcessQueryAPI().processDefId(row.getString("processDefId")).unfinished().count();
                row.put("unfinishedCount",n);known+=n;
            } catch (RuntimeException e) {complete=false;row.put("countError","UNFINISHED_COUNT_UNKNOWN");}
        }
        out.put("countsComplete",complete);out.put("knownUnfinished",known);return out;
    }
    static JSONObject summarize(JSONObject data,String target) {
        JSONArray rows=data.getJSONArray("data");
        check(rows!=null && !rows.isEmpty() && (!data.containsKey("totalRecords") || data.getIntValue("totalRecords")==rows.size()),"版本列表不完整");
        Set<String> ids=new HashSet<>(),numbers=new HashSet<>();
        JSONArray versions=new JSONArray(),drafts=new JSONArray();String running="";
        int max=-1,minor=-1;
        for (Object value:rows) {
            check(value instanceof JSONObject,"版本行异常");
            JSONObject row=(JSONObject)value;
            String id=row.getString("ID"),number=row.getString("versionNo"),status=row.getString("versionStatus");
            check(id!=null && !id.isBlank() && ids.add(id) && number!=null && number.matches("[0-9]{1,9}(\\.[0-9]{1,9})?")
                    && status!=null && status.matches("-1|0|1"),"版本行异常");
            String[] parts=number.split("\\.");int a=Integer.parseInt(parts[0]),b=parts.length==1?0:Integer.parseInt(parts[1]);
            check(numbers.add(a+"."+b),"版本号重复");
            if (a>max || (a==max && b>minor)) {max=a;minor=b;}
            if ("1".equals(status)) {check(running.isEmpty(),"存在多个运行版");running=id;}
            if ("0".equals(status)) drafts.add(id);
            JSONObject item=new JSONObject(true);item.put("processDefId",id);item.put("versionNo",a);item.put("minorVersion",b);
            item.put("versionStatus",Integer.parseInt(status));versions.add(item);
        }
        check(ids.contains(target),"缺少目标版本");
        JSONObject result=new JSONObject(true);result.put("runningProcessDefId",running);result.put("versions",versions);
        result.put("draftIds",drafts);result.put("maxVersionNo",max);result.put("maxMinorVersion",minor);return result;
    }
    static String operation(JSONObject before,String id,Map<String,Object> args) {
        int major=before.getIntValue("maxVersionNo"),minor=before.getIntValue("maxMinorVersion");
        if (!String.valueOf(major).equals(String.valueOf(args.get("expectedMaxVersionNo"))) ||
                !String.valueOf(minor).equals(String.valueOf(args.getOrDefault("expectedMaxMinorVersion",0))))
            throw new McpServiceException("STALE_BASELINE","最大版本号已变化，请重查列表");
        JSONArray drafts=before.getJSONArray("draftIds");String running=before.getString("runningProcessDefId");
        if (!drafts.isEmpty() && !(running.isEmpty() && before.getJSONArray("versions").size()==1 && drafts.contains(id)))
            throw new McpServiceException("DRAFT_EXISTS","已有其他设计版，请先核对");
        if (!id.equals(running) && !drafts.contains(id)) throw new McpServiceException("NOT_RUNNING_VERSION","请选择运行版或唯一的初始设计版");
        boolean enabled=before.getBooleanValue("supportsMinor");
        String kind=String.valueOf(args.getOrDefault("increment","major"));
        if (!("major".equals(kind) || (enabled && "minor".equals(kind))))
            throw new McpServiceException("INVALID_ARGUMENT","当前设置不支持该版本增量");
        check(major>0 && major<999999999 && minor<999999999,"不支持复制零版本或超范围版本");
        String number=!enabled?String.valueOf(major):"minor".equals(kind)?major+"|"+(minor+1):(major+1)+"|0";
        return "newversion|"+before.getString("versionId")+"|"+number+"|"+id;
    }
    private JSONObject copy(UserContext user,ProcessDefinition def,Map<String,Object> args) {
        String sid=user.getSessionId();
        String id=def.getId(),app=def.getAppId();
        JSONObject before=list(sid,def);String op=operation(before,id,args);
        ModelSnapshotService snapshots=new ModelSnapshotService();ModelSnapshot original=snapshots.discover("PROCESS",id,sid);
        JSONObject source=(JSONObject)original.content();
        JSONObject draft=platform.call(sid,"CONSOLE_M_PROCESS_DESIGNER_DEFINE_DATA_JSON",Map.of("appId",app,"processDefId",id,"operateType",op));
        String candidate=draft.getString("uuid");
        check(candidate!=null && !candidate.isBlank() && !id.equals(candidate)
                && before.getJSONArray("versions").stream().noneMatch(r->candidate.equals(((JSONObject)r).getString("processDefId")))
                && sameGraph(source,draft),"设计器底稿与源版不一致");
        if (!before.equals(list(sid,def)) || !original.checksum().equals(snapshots.discover("PROCESS",id,sid).checksum()))
            throw new McpServiceException("STALE_BASELINE","保存前源版或版本清单已变化");
        checkMenuEncoding(draft);
        ProcessModelDefaults.normalizeLabels(draft);
        JSONObject saved;
        try {
            saved=platform.call(sid,"CONSOLE_M_PROCESS_DESIGNER_SAVE",Map.of("appId",app,"processDefId","","op",op,
                    "define",draft.toJSONString(),"message",ProcessModelDefaults.history(candidate,user.getUID(),user.getUserName(),"MCP process.version.create_draft"),"isAjax","true","saveTemp","false"));
        } catch (RuntimeException e) {throw new McpServiceException("DRAFT_RESULT_UNKNOWN","保存结果未知，先查版本列表，勿自动重试",e);}
        if ("failure".equals(saved.getString("result"))) throw new McpServiceException("PROCESS_SAVE_FAILED","设计器拒绝保存，先核对清单");
        String created=saved.getString("processDefId");
        try {
            JSONObject after=list(sid,def);
            check("success".equals(saved.getString("result")) && candidate.equals(created),"保存返回 ID 异常");
            verifyAdded(before,after,created,"minor".equals(args.get("increment")));
            JSONObject actual=(JSONObject)snapshots.discover("PROCESS",created,sid).content();
            JSONObject meta=ProcessGraph7.object(actual.get("processProperties"));
            check(meta!=null && def.getVersionId().equals(meta.getString("versionId"))
                    && def.getProcessGroupId().equals(meta.getString("processGroupId"))
                    && Integer.valueOf(0).equals(meta.getInteger("versionStatus"))
                    && after.getInteger("maxVersionNo").equals(meta.getInteger("versionNo"))
                    && after.getInteger("maxMinorVersion").equals(meta.getInteger("minorVersion")),"设计图版本与清单不一致");
            check(sameGraph(source,actual) && original.checksum().equals(snapshots.discover("PROCESS",id,sid).checksum()),"流程图回读不一致");
            after.put("draftProcessDefId",created);after.put("published",false);after.put("verified",true);return counts(after);
        } catch (RuntimeException e) {throw new McpServiceException("DRAFT_NOT_VERIFIED","保存已请求，请核对清单与源图，勿重试。返回 ID "+created,e);}
    }
    static void verifyAdded(JSONObject before,JSONObject after,String created,boolean minor) {
        JSONArray old=before.getJSONArray("versions"),now=after.getJSONArray("versions");
        check(now.size()==old.size()+1 && now.containsAll(old) && before.getString("runningProcessDefId").equals(after.getString("runningProcessDefId"))
                && after.getJSONArray("draftIds").contains(created) && !before.getJSONArray("draftIds").contains(created)
                && after.getIntValue("maxVersionNo")==before.getIntValue("maxVersionNo")+(minor?0:1)
                && after.getIntValue("maxMinorVersion")== (minor?before.getIntValue("maxMinorVersion")+1:0),"版本回读异常");
    }
    // Re-encoding a designer %u escape as %25u produces a literal menu name at runtime.
    static void checkMenuEncoding(JSONObject graph) {
        for (Object value:graph.getJSONObject("elements").values()) {
            if (!(value instanceof JSONObject el) || !"userTask".equals(el.getString("name"))) continue;
            JSONObject props=ProcessGraph7.propertiesOf(el);
            if (props==null) continue;
            for (Object menu:ProcessGraph7.array(props,"commentModels")) {
                if (menu instanceof JSONObject row && ProcessGraph7.text(row,"actionName").matches(".*%u[0-9a-fA-F]{4}.*"))
                    throw new McpServiceException("ENCODED_MENU","节点 "+el.getString("id")+" 的审核菜单重复编码，请从原图恢复后再保存");
            }
        }
    }
    static String editOperation(JSONObject baseline) {
        String id=ProcessGraph7.text(baseline,"versionId");
        if (id.isEmpty() || id.contains("|")) throw new McpServiceException("PROCESS_VERSION_REQUIRED","缺少有效的原流程谱系 ID");
        return "edit|"+id;
    }
    static boolean sameVersion(JSONObject before,JSONObject after) {
        for (String key:List.of("versionId","processGroupId","versionNo","minorVersion","versionStatus")) {
            if (!Objects.equals(before.getString(key),after.getString(key))) return false;
        }
        return true;
    }
    static int statusOf(JSONArray rows,String id) {
        int found=-1;boolean seen=false;
        for (Object raw:rows) if (raw instanceof JSONObject row && id.equals(row.getString("ID"))) {
            if (seen) return -1;
            seen=true;
            try {found=Integer.parseInt(row.getString("versionStatus"));}
            catch (NumberFormatException e) {return -1;}
        }
        return found;
    }
    static boolean sameGraph(JSONObject source,JSONObject draft) {
        if (!ProcessGraph7.describe(source,1).equals(ProcessGraph7.describe(draft,1))) return false;
        JSONObject a=source.getJSONObject("elements"),b=draft.getJSONObject("elements");
        if (!a.keySet().equals(b.keySet()) || !settings(source).equals(settings(draft))) return false;
        for (String id:a.keySet()) {
            JSONObject left=a.getJSONObject(id),right=b.getJSONObject(id);
            if (!Objects.equals(left.get("name"),right.get("name")) || !Objects.equals(left.get("props"),right.get("props"))
                    || !Objects.equals(properties(left),properties(right))) return false;
        }
        return true;
    }
    private static JSONObject settings(JSONObject graph) {
        JSONObject props=new JSONObject(new HashMap<>(ProcessGraph7.object(graph.get("processProperties"))));
        for (String field:List.of("createTime","updateTime","createUser","updateUser","releaseTime","releaseUser",
                "versionNo","minorVersion","versionStatus","historyMaxVersion")) props.remove(field);
        // The 7.1 version writer converts an empty trigger list to an empty sort object.
        if ("[]".equals(props.getString("dataTrigger"))) props.put("dataTrigger","{\"sort\":[]}");
        return props;
    }
    private static JSONObject properties(JSONObject element) {
        JSONObject raw=ProcessGraph7.propertiesOf(element);
        if (raw==null) return null;
        JSONObject p=JSONObject.parseObject(raw.toJSONString());
        p.remove("processDefId");
        for (String side:List.of("incoming","outgoing")) for (Object edge:ProcessGraph7.array(p,side))
            if (edge instanceof JSONObject ref) ref.remove("processDefId");
        for (Object value:ProcessGraph7.array(p,"formSets")) for (Object col:ProcessGraph7.array((JSONObject)value,"boPropertys"))
            ((JSONObject)col).remove("id");
        return p;
    }
    private static void check(boolean ok,String msg) {if (!ok) throw new McpServiceException("PROCESS_VERSION_INVALID",msg);}
}
