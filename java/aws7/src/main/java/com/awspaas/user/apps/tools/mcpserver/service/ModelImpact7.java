package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.engine.cache.ProcessDefCache;
import com.actionsoft.bpms.bpmn.engine.model.def.*;
import com.actionsoft.bpms.bpmn.engine.model.def.ext.BOPropertyModel;
import com.actionsoft.bpms.bpmn.engine.model.def.ext.FormSetModel;
import com.actionsoft.bpms.bpmn.engine.model.def.ext.ListenerModel;
import com.actionsoft.bpms.dw.design.cache.DWCache;
import com.actionsoft.bpms.dw.design.model.DWModel;
import com.actionsoft.bpms.dw.design.model.awsdw.DataViewModel;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.util.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph7.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ImpactReferences7.item;

/** A request-local reverse lookup over one application's design cache. Never retrieves instance contents. */
public final class ModelImpact7 implements McpActionHandler {
    @Override public String actionCode() {return "model.impact";}
    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition cap,Map<String,Object> args) {
        if (user==null || !SDK.getPermAPI().isSystemAdministrator(user.getUID())) throw new McpServiceException("FORBIDDEN","影响分析需要系统管理员");
        String name=identifier(ModelPlanService.requiredText(args,"boName"));
        String field=args.containsKey("fieldName")?identifier(ModelPlanService.requiredText(args,"fieldName")):"";
        ModelSnapshotService snapshots=new ModelSnapshotService();
        ModelSnapshot snapshot=snapshots.discover("BO",name);
        JSONObject bo=(JSONObject)snapshot.content();String app=text(bo,"appId");
        if (!name.equalsIgnoreCase(text(bo,"name"))) throw new McpServiceException("MODEL_NOT_FOUND","请提供 BO 实体全名");
        if (app.isEmpty() || !ApplyPolicy.isAppAllowed(app)) throw new McpServiceException("FORBIDDEN","BO 超出应用范围");
        return new Scan(snapshots,app,user.getSessionId(),new ImpactReferences7(name,snapshot.modelId(),field)).run(snapshot,bo);
    }
    static JSONObject guardScan(UserContext user,ModelSnapshot base) {
        if (user==null || !SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN","影响分析需要系统管理员");
        JSONObject bo=(JSONObject)base.content();String app=text(bo,"appId");
        if (app.isEmpty() || !ApplyPolicy.isAppAllowed(app)) throw new McpServiceException("FORBIDDEN","BO 超出应用范围");
        Scan scan=new Scan(new ModelSnapshotService(),app,user.getSessionId(),
                new ImpactReferences7(identifier(base.modelName()),base.modelId(),""));
        scan.guard=true;
        return scan.run(base,bo);
    }
    static String identifier(String value) {
        if (!value.matches("[a-zA-Z_][a-zA-Z_0-9]{0,127}")) throw new McpServiceException("INVALID_ARGUMENT","请使用 BO 全名或单个字段名");
        return value.toUpperCase(Locale.ROOT);
    }
    // Relevance is form-level evidence only. An unmatched form may still use dynamic SQL.
    static JSONObject classifyIssues(JSONArray unresolved, Map<String,String> bindings) {
        JSONObject counts = new JSONObject(true);
        for (String scope : List.of("direct", "indirect", "reviewOnly", "unmatched")) counts.put(scope,0);
        for (Object raw : unresolved) {
            JSONObject issue = (JSONObject) raw;
            String binding = bindings.get(text(issue,"formDefId"));
            String scope = switch (binding == null ? "" : binding) {
                case "bound", "main", "grid" -> "direct";
                case "indirect" -> "indirect";
                case "reviewOnly" -> "reviewOnly";
                default -> "unmatched";
            };
            issue.put("formScope",scope);
            counts.put(scope,counts.getIntValue(scope)+1);
        }
        return counts;
    }

    static JSONObject summarize(JSONArray forms,JSONArray processes,JSONArray windows) {
        JSONObject counts=new JSONObject(true);
        counts.put("forms",forms.size());counts.put("definitions",processes.size());counts.put("windows",windows.size());
        int permissions=0,conditions=0,routes=0,events=0,unlisted=0,columns=0,filters=0,scriptHints=0;
        for(Object value:processes) {
            JSONObject p=(JSONObject)value;
            for(Object row:array(p,"tasks")) {
                JSONObject task=(JSONObject)row;
                permissions+=array(task,"permissions").size();
                if ("unlisted".equals(task.get("fieldAccess"))) unlisted++;
            }
            conditions+=array(p,"conditions").size();routes+=array(p,"routes").size();events+=array(p,"reviewEvents").size();
        }
        for(Object value:windows) for(Object raw:array((JSONObject)value,"references")) {
            if ("DW_COLUMN".equals(((JSONObject)raw).get("kind"))) columns++;else filters++;
        }
        for(Object value:forms) scriptHints+=array((JSONObject)value,"review").size();
        counts.put("permissionEntries",permissions);counts.put("unlistedBindings",unlisted);counts.put("conditions",conditions);
        counts.put("routes",routes);counts.put("dwColumns",columns);counts.put("dwFilters",filters);
        counts.put("eventBindingsToReview",events);counts.put("formHints",scriptHints);return counts;
    }
    private static final class Scan {
        private final ModelSnapshotService snapshots;
        private final String app,sid;
        private final ImpactReferences7 match;
        private final JSONArray forms=new JSONArray(),processes=new JSONArray(),windows=new JSONArray(),review=new JSONArray(),gaps=new JSONArray();
        private final Map<String,String> connections=new HashMap<>();
        private final Map<String,JSONObject> bos=new LinkedHashMap<>();
        private final PlatformCmdClient platform=new PlatformCmdClient(3);
        private final JSONObject scanned=new JSONObject(true);
        private final long deadline=System.nanoTime()+14_000_000_000L;
        private final JSONArray constraints=new JSONArray(), unresolved=new JSONArray();
        private boolean guard;
        private long unfinished;
        private int counted;
        Scan(ModelSnapshotService snapshots,String app,String sid,ImpactReferences7 match) {
            this.snapshots=snapshots;this.app=app;this.sid=sid;this.match=match;
        }
        JSONObject run(ModelSnapshot root,JSONObject bo) {
            JSONObject result=new JSONObject(true),target=pick(bo,"appId","title","entityType");
            target.put("boDefId",match.boId);target.put("boName",match.bo);target.put("checksum",root.checksum());
            if (!match.whole) {
                target.put("fieldName",match.field);target.put("fieldExists",false);
                for (Object raw:array(bo,"items")) {
                    JSONObject col=(JSONObject)raw;
                    if (match.field.equalsIgnoreCase(text(col,"name"))) {
                        target.put("fieldExists",true);target.put("field",pick(col,"name","title","columnType","length","nullable","componentId"));
                    }
                }
            }
            result.put("target",target);bos.put(match.boId,bo);
            scan("BO",this::bo);scan("FORM",this::form);scan("PROCESS",this::process);scan("DW",this::window);
            JSONObject coverage=new JSONObject(true);coverage.put("scope","owningApp");coverage.put("scanned",scanned);coverage.put("gaps",gaps);
            coverage.put("unresolvedByFormScope",classifyIssues(unresolved,connections));
            coverage.put("countsCompleteForMatches",counted==processes.size());
            coverage.put("scanFinished",gaps.isEmpty());coverage.put("unresolved",unresolved);coverage.put("countedDefinitions",counted);coverage.put("knownUnfinished",unfinished);
            coverage.put("limits",Arrays.asList("formScope 为表单级关联，不能据此断言问题命中某字段或排除动态引用。","仅所属应用缓存和 7 PC 设计器配置，跨应用、移动端、外部服务与全局事件未扫描。",
                    "review 是静态线索，未执行脚本、取数 SQL 或反编译事件。动态拼接、间接计算和自定义映射需另查。",
                    "未办结数按关联定义统计，含未到目标节点的实例，不代表均受影响。无命中不等于可以删除。"));
            result.put("summary",summarize(forms,processes,windows));result.put("constraints",constraints);
            result.put("coverage",coverage);result.put("forms",forms);result.put("processes",processes);result.put("windows",windows);result.put("review",review);
            return result;
        }
        private void scan(String type,java.util.function.Consumer<String> inspect) {
            JSONObject progress=new JSONObject(true);
            progress.put("listed",false);progress.put("read",0);scanned.put(type,progress);
            SortedSet<String> ids=new TreeSet<>();int read=0,failed=0;
            try {
                // One failed lazy definition must not suppress every other process in the app.
                if ("PROCESS".equals(type)) {
                    var cache=ProcessDefCache.getInstance().getList();
                    if (cache==null || cache.get(app)==null) {gap(type,"","CACHE_UNAVAILABLE");return;}
                    for (var entry:cache.get(app).entrySet()) {
                        try {ids.add(entry.getValue().getId());}
                        catch (RuntimeException ex) {failed++;gap(type,entry.getKey(),"UNREADABLE_DEFINITION");}
                    }
                } else for (var row:snapshots.list(type,app)) ids.add(String.valueOf(row.get("modelId")));
            } catch (RuntimeException ex) {gap(type,"","LIST_UNAVAILABLE");return;}
            progress.put("listed",true);progress.put("total",ids.size()+failed);
            for (String id:ids) {
                if (System.nanoTime()>=deadline || Thread.currentThread().isInterrupted()) {gap(type,"","TIME_LIMIT");break;}
                try {inspect.accept(id);read++;}
                catch (RuntimeException ex) {gap(type,id,ex instanceof McpServiceException?((McpServiceException)ex).errorCode():"UNREADABLE_MODEL");}
            }
            progress.put("read",read);
        }
        private void gap(String type,String id,String reason) {gaps.add(item(type,"id",id,"reason",reason));}
        private void bo(String id) {
            JSONObject data=bos.computeIfAbsent(id,k->(JSONObject)snapshots.discover("BO",k).content());
            if (!app.equals(text(data,"appId"))) throw new McpServiceException("APP_MISMATCH","BO 应用不一致");
            match.constraints(data,constraints,review);
            String sql=text(data,"viewSql");
            if (match.mentionsBo(sql) && (match.whole || match.mentions(sql) || sql.contains("*")))
                review.add(item("BO_VIEW_TEXT","boDefId",id,"boName",data.get("name")));
            for (Object raw:array(data,"items")) {
                JSONObject col=(JSONObject)raw;
                for(String key:Arrays.asList("calcFormula","displayRule","validateRule","defaultValue")) {
                    String value=text(col,key);
                    if (!value.isEmpty() && (match.boId.equals(id)||match.mentionsBo(value)) && (match.whole || match.mentions(value)))
                        review.add(item("BO_EXPRESSION","boName",data.get("name"),"fieldName",col.get("name"),"property",key));
                }
            }
        }
        private void form(String fid) {
            ModelSnapshot snapshot=snapshots.discover("FORM",fid);JSONObject model=(JSONObject)snapshot.content();
            if (!app.equals(text(model,"appId"))) throw new McpServiceException("APP_MISMATCH","表单应用不一致");
            boolean direct=ImpactReferences7.binds(model,match.boId);
            if (direct) connections.put(fid,"bound");
            JSONObject minimal=pick(model,"title");minimal.put("formDefId",fid);minimal.put("binding","bound");minimal.put("references",new JSONArray());minimal.put("review",new JSONArray());minimal.put("checksum",snapshot.checksum());
            if (direct) forms.add(minimal);
            for (Object raw:array(model,"items")) {
                String bid=text((JSONObject)raw,"boModelId");
                if(!bos.containsKey(bid)) gap("FORM",fid,"BO_OUT_OF_SCOPE_OR_MISSING");
            }
            JSONObject fc=FormDescribe7.designer(sid,app,fid,model,platform);
            JSONObject described=FormDescribe7.project(sid,app,fc,bos,platform,match);
            described.put("formDefId",fid);described.put("title",model.get("title"));
            for (Object raw:array(described,"issues")) {
                JSONObject issue=(JSONObject)raw;String code=text(issue,"code");
                if (Set.of("MISSING_BO","UNRESOLVED_DICTIONARY","DICTIONARY_LIMIT","UNRESOLVED_GRID").contains(code)) gap("FORM",fid,code);
                else unresolved.add(item("SCAN_LIMIT","formDefId",fid,"target",issue.get("target"),"reason",code));
            }
            JSONObject result=match.form(described,fc);
            if (guard && (direct || result!=null)) {
                String hash=ModelSnapshotService.checksum(List.of(snapshot.checksum(),described));
                (direct?minimal:result).put("designHash",hash);
            }
            if (result==null) return;
            result.put("checksum",snapshot.checksum());
            if (direct) minimal.putAll(result);else forms.add(result);
            connections.put(fid,text(result,"binding"));
        }
        private void process(String id) {
            ProcessDefinition def=ProcessDefCache.getInstance().getModel(id);
            if (def==null || !app.equals(def.getAppId())) throw new McpServiceException("MODEL_NOT_FOUND","流程定义不可读");
            JSONArray tasks=new JSONArray(),conditions=new JSONArray(),routes=new JSONArray();
            if (def.getUserTaskList()!=null) for (UserTaskModel task:def.getUserTaskList()) {
                String route=text(task.getRouteTxt(),"formFormSet");
                if (!route.isEmpty() && match.qualified(route,"")) routes.add(item("FORM_USER","taskId",task.getId(),"field",route));
                if (task.getFormSets()==null) continue;
                for (FormSetModel form:task.getFormSets()) {
                    String fid=form.getFormId();String binding=connections.get(fid);
                    JSONArray permissions=new JSONArray();
                    if (form.getBoPropertys()!=null) for (BOPropertyModel col:form.getBoPropertys()) {
                        if (!match.boId.equals(col.getBoDefId()) || !match.matches(match.bo,col.getFieldName())) continue;
                        permissions.add(item("PERMISSION","fieldName",col.getFieldName(),"display",col.isDisplay(),"modify",col.isModify()));
                    }
                    if (binding==null && permissions.isEmpty()) continue;
                    JSONObject row=item("TASK_FORM","taskId",task.getId(),"title",task.getName(),"formDefId",fid,"binding",binding);
                    row.put("permissions",permissions);
                    String access="unspecified";
                    try {
                        String raw=task.getOperatingAuthorization();
                        if (raw!=null && !raw.trim().isEmpty()) for(Object value:JSON.parseArray(raw)) {
                            JSONObject group=(JSONObject)value;
                            if (!fid.equals(group.get("mainFormID")) || !group.containsKey(fid)) continue;
                            Boolean modify=group.getJSONObject(fid).getBoolean("isFormDataModify");
                            if (modify!=null) access=modify?"editable":"readonly";
                        }
                    } catch (RuntimeException ex) {gap("PROCESS",id,"UNREADABLE_FORM_ACCESS");}
                    row.put("formAccess",access);
                    if (!match.whole && !"indirect".equals(binding) && !"reviewOnly".equals(binding)) {
                        String mode="unlisted";
                        if (permissions.size()==1) {
                            JSONObject flags=permissions.getJSONObject(0);
                            mode=!flags.getBooleanValue("display")?"hidden":(!flags.getBooleanValue("modify") || "readonly".equals(access))?"readonly":access;
                        } else if (permissions.size()>1) {mode="ambiguous";gap("PROCESS",id,"DUPLICATE_PERMISSION");}
                        row.put("fieldAccess",mode);
                    }
                    tasks.add(row);
                }
            }
            if (def.getSequenceFlows()!=null) for(SequenceFlowModel flow:def.getSequenceFlows().values()) {
                if (flow.getConditionItem()==null) continue;
                for(ConditionItem rule:flow.getConditionItem()) {
                    if (!"BO_DATA".equals(rule.getContextScope()) || !match.matches(rule.getResourceSet(),rule.getItemName())) continue;
                    JSONObject ref=item("CONDITION","flowId",flow.getId(),"fieldName",rule.getItemName(),"operator",rule.getCompareType(),
                            "from",flow.getSource()==null?null:flow.getSource().getId(),"to",flow.getTarget()==null?null:flow.getTarget().getId());
                    String value=rule.getCompareValue();if (value!=null && value.matches("-?[0-9]{1,38}(?:\\.[0-9]{1,18})?")) ref.put("numericValue",value);
                    conditions.add(ref);
                }
            }
            if (tasks.isEmpty() && conditions.isEmpty() && routes.isEmpty()) return;
            tasks.sort(Comparator.comparing(o->text((JSONObject)o,"taskId")+text((JSONObject)o,"formDefId")));
            conditions.sort(Comparator.comparing(o->text((JSONObject)o,"flowId")));
            routes.sort(Comparator.comparing(o->text((JSONObject)o,"taskId")));
            JSONObject result=item("PROCESS","processDefId",id,"title",def.getName(),"versionId",def.getVersionId(),"versionNo",def.getVersionNo(),
                    "minorVersion",def.getMinorVersion(),"processGroupId",def.getProcessGroupId(),"versionStatus",def.getVersionStatus(),"tasks",tasks,"conditions",conditions,"routes",routes);
            JSONArray events=new JSONArray();events(events,"process",null,def.getExecutionListeners());
            if(def.getTaskList()!=null) for(ActivityModel task:def.getTaskList()) events(events,"task",task.getId(),task.getExecutionListeners());
            events.sort(Comparator.comparing(o->text((JSONObject)o,"taskId")+text((JSONObject)o,"event")));
            result.put("reviewEvents",events);
            if (guard) {
                result.put("designHash",snapshots.discover("PROCESS",id,sid).checksum());
                processes.add(result);return;
            }
            try {
                long n=SDK.getProcessQueryAPI().processDefId(id).unfinished().count();
                result.put("unfinishedCount",n);unfinished+=n;counted++;
            } catch (RuntimeException e) {gap("PROCESS",id,"UNFINISHED_COUNT_UNKNOWN");}
            processes.add(result);
        }
        private void events(JSONArray out,String scope,String task,Map<String,ListenerModel> listeners) {
            if (listeners==null) return;
            for (ListenerModel listener:listeners.values()) out.add(item("JAVA_EVENT","scope",scope,"taskId",task,"event",listener.getEvent(),"clazz",listener.getClazz()));
        }
        private void window(String id) {
            ModelSnapshot snapshot=snapshots.discover("DW",id);
            JSONObject view=(JSONObject)snapshot.content();
            if (!app.equals(text(view,"appId"))) throw new McpServiceException("APP_MISMATCH","数据窗口应用不一致");
            JSONObject result=match.window(id,view);
            if (result!=null) {
                if(guard) result.put("designHash",snapshot.checksum());
                windows.add(result);
            }
            DWModel model=DWCache.getInstance().getModelByDwViewId(id);DataViewModel dw=model.getViewById(id);
            if (dw.getDatagrid()==null) {gap("DW",id,"NO_DATAGRID");return;}
            String scope=dw.getDatagrid().getExtendsql(),source=dw.getDatagrid().getDatasource();
            if ((result!=null || match.mentionsBo(scope)) && scope!=null && !scope.trim().isEmpty() && (match.whole || match.mentions(scope)))
                review.add(item("DW_SCOPE_TEXT","dwViewId",id));
            if (result==null && match.mentionsBo(source)) review.add(item("DW_SOURCE_TEXT","dwViewId",id));
        }
    }
}
