package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** A compact, allowlisted view. No canvas, scripts, SQL, full user profiles or business data. */
final class ProcessGraph7 {
    final Map<String,JSONObject> nodes=new LinkedHashMap<>(), flows=new LinkedHashMap<>();
    final Map<String,List<String>> incoming=new HashMap<>(),outgoing=new HashMap<>();
    final List<String> order=new ArrayList<>();
    private final Map<String,JSONObject> properties=new HashMap<>();
    private final JSONArray issues=new JSONArray();
    private boolean analyzable=true;
    private final Set<String> reported=new HashSet<>();
    private static final String PREFIX="com.actionsoft.bpms.commons.performer.impl.";
    private static final Map<String,String> ROUTES=new HashMap<>();
    static {
        ROUTES.put(PREFIX+"user.ProcessCreater","creator"); ROUTES.put(PREFIX+"manager.ProcessCreater","deptLeader");
        ROUTES.put(PREFIX+"user.FixUsers","fixedUsers"); ROUTES.put(PREFIX+"user.DynamicUsers","dynamicUsers");
        ROUTES.put(PREFIX+"user.FromFormSetUsers","formUser"); ROUTES.put(PREFIX+"role.ClaimRole","claimRole");
        ROUTES.put(PREFIX+"department.ClaimDepartment","claimDepartment");
    }
    private ProcessGraph7() {}

    static JSONObject describe(JSONObject define,int limit) {
        ProcessGraph7 g=new ProcessGraph7();
        JSONObject meta=object(define.get("processProperties")),es=define.getJSONObject("elements");
        if (meta==null || es==null || es.isEmpty()) throw new McpServiceException("INVALID_MODEL_FORMAT","缺少流程属性或画布元素");
        if (es.size()>3000) throw new McpServiceException("MODEL_TOO_LARGE","流程超过 3000 个元素，请分段核对原图");
        g.read(es);g.check();
        JSONObject result=new JSONObject(true);
        result.put("processName",define.getString("processName"));
        result.put("processEvents",g.events(meta,"process"));
        JSONArray nodes=new JSONArray(),flows=new JSONArray();
        List<String> ids=new ArrayList<>(g.order);
        if (ids.size()!=g.nodes.size()) ids=new ArrayList<>(g.nodes.keySet());
        for (String id:ids) nodes.add(g.nodes.get(id));
        flows.addAll(g.flows.values());flows.sort(Comparator.comparingInt(e->((JSONObject)e).getIntValue("order")));
        result.put("nodes",nodes);result.put("flows",flows);
        result.put("pathAnalysis",new ApprovalPaths7(g,limit).analyze(g.analyzable));
        result.put("issues",g.issues);
        return result;
    }

    static JSONObject object(Object raw) {
        if (raw instanceof JSONObject obj) return obj;
        if (!(raw instanceof String value) || value.isBlank()) return null;
        // 7 processProperties is normally JSON text, AWSProperties is encoded once.
        String s=value.strip();
        if (s.startsWith("%")) s=ProcessDefineBuilder.urlDecode(s.replaceAll("%u([0-9a-fA-F]{4})", "%5Cu$1"));
        return JSON.parseObject(s);
    }
    static JSONObject propertiesOf(JSONObject el) {
        for (Object raw:array(el,"dataAttributes")) {
            if (raw instanceof JSONObject attr && "AWSProperties".equals(attr.getString("name"))) return object(attr.get("value"));
        }
        return null;
    }
    private void read(JSONObject es) {
        for (String id:new TreeSet<>(es.keySet())) {
            JSONObject e=es.getJSONObject(id);
            if (e==null) {problem(id,"MISSING_PROPERTIES","画布元素为空");continue;}
            String type=text(e,"name");
            if (Arrays.asList("verticalLane","horizontalLane","verticalPool","horizontalPool").contains(type)) continue;
            JSONObject p;
            try { p=ProcessGraph7.propertiesOf(e); }
            catch (McpServiceException | com.alibaba.fastjson.JSONException ex) { p=null; }
            if (p==null) { problem(id,"MISSING_PROPERTIES","业务属性缺失或无法解析");p=new JSONObject(); }
            if (!id.equals(text(e,"id")) || !id.equals(text(p,"id"))) problem(id,"ID_MISMATCH","画布与业务属性的 ID 不一致");
            if ("linker".equals(type)) {
                JSONObject line=new JSONObject(true);
                line.put("id",id);line.put("from",text(e.getJSONObject("from"),"id"));line.put("to",text(e.getJSONObject("to"),"id"));
                line.put("label",text(e,"title"));line.put("order",p.getIntValue("orderIndex"));
                JSONArray conditions=new JSONArray();
                for (Object item:array(p,"conditionItem")) conditions.add(pick((JSONObject)item,"contextScope","resourceSet","itemName","itemTitle","compareType","compareValue","group","groupOrderIndex"));
                line.put("conditions",conditions);flows.put(id,line);continue;
            }
            JSONObject node=new JSONObject(true);node.put("id",id);node.put("type",type);
            node.put("title",text(e,"title").isEmpty()?text(p,"name"):text(e,"title"));
            node.put("events",events(p,id));
            if ("userTask".equals(type)) {
                node.put("collaboration",pick(p,"isDelegateTask","dynamicBehaviorType","isAddUser","isRemoveUser"));
                node.put("route",route(p,id));node.put("forms",forms(p,id));node.put("menus",menus(p,id));
            } else if ("signalIntermediateCatchEvent".equals(type)) {
                JSONArray waits=new JSONArray();
                for (Object item:array(p,"eventDefinitions")) {
                    JSONObject ext=((JSONObject)item).getJSONObject("extension");
                    if (ext!=null) waits.add(pick(ext,"name","range"));
                }
                node.put("signals",waits);
                if (waits.isEmpty()) issue(id,"SIGNAL_UNRESOLVED","未找到等待信号");
            } else if (gateway(type)) {
                String def=text(e,"defaultLine");node.put("defaultFlowId",def);
                if (!def.equals(text(p,"defaultSequenceFlow"))) problem(id,"DEFAULT_MISMATCH","画布与业务默认线不一致");
            } else if (!"startEvent".equals(type) && !"endEvent".equals(type)) {
                problem(id,"UNSUPPORTED_NODE","此节点只展示连接关系，请查原图");
            }
            nodes.put(id,node);properties.put(id,p);incoming.put(id,new ArrayList<>());outgoing.put(id,new ArrayList<>());
        }
    }

    private JSONObject route(JSONObject p,String id) {
        String clazz=text(p,"routeClazzName");JSONObject r=object(p.get("routeTxt"));
        if (r==null) r=new JSONObject();
        if (!r.equals(object(p.get("routeJSONObject"))) || !clazz.equals(text(r,"routeType")))
            issue(id,"ROUTE_MISMATCH","参与者配置副本或路由类不一致");
        String type=ROUTES.getOrDefault(clazz,"custom");
        JSONObject result=pick(r,"formFormSet","claimRoleId","claimDeptId","userOrderPolicy");
        result.put("type",type);result.put("className",clazz);
        if ("fixedUsers".equals(type)) {
            String users=text(r,"uids");
            if (users.isEmpty()) issue(id,"EMPTY_FIXED_USERS","固定办理人为空");
            result.put("uids",users.isEmpty()?Collections.emptyList():Arrays.asList(users.split("\\s+")));
        } else if ("custom".equals(type)) issue(id,"CUSTOM_ROUTE","路由需结合运行上下文核实");
        int mode=p.containsKey("sequential")?p.getIntValue("sequential"):-1;
        result.put("sign",mode==1?"parallel":mode==0?"sequential":"none");
        result.put("claim",p.getBooleanValue("isClaimTask"));
        if (mode!=-1) result.putAll(pick(p,"loopCardinality","completionCondition"));
        return result;
    }

    private JSONArray forms(JSONObject p,String id) {
        JSONArray result=new JSONArray(),permissions=array(p,"operatingAuthorization");
        for (Object value:array(p,"formSets")) {
            JSONObject form=(JSONObject)value;String fid=text(form,"formId");
            JSONObject entry=new JSONObject(true);entry.put("formId",fid);
            JSONObject group=null;
            for (Object perm:permissions) if (fid.equals(text((JSONObject)perm,"mainFormID"))) group=(JSONObject)perm;
            JSONObject main=group==null?null:group.getJSONObject(fid);
            Boolean modify=main==null?null:main.getBoolean("isFormDataModify");
            entry.put("access",modify==null?"unspecified":modify?"editable":"readonly");
            if (main!=null) entry.put("operations",pick(main,"isFormDataAdd","isFormDataModify","isFormDataRemove","isSaveRequired"));
            JSONArray grids=new JSONArray();
            if (group!=null) for (String key:new TreeSet<>(group.keySet())) {
                if (key.equals(fid) || !(group.get(key) instanceof JSONObject)) continue;
                JSONObject grid=pick(group.getJSONObject(key),"isFormDataAdd","isFormDataRemove","isFIRefBtn","isFISaveMainWhenAdded");
                grid.put("itemId",key);grids.add(grid);
            }
            entry.put("grids",grids);
            JSONArray exchanges=new JSONArray();
            for (Object item:array(p,"formImpExps")) {
                JSONObject x=(JSONObject)item;
                exchanges.add(pick(x,"actionType","sourceId","exchangeType","formItemId","formId","boName"));
            }
            if (!exchanges.isEmpty()) entry.put("exchangeActions",exchanges);
            JSONArray fields=new JSONArray();
            for (Object f:array(form,"boPropertys")) {
                JSONObject row=(JSONObject)f, field=pick(row,"boDefId","fieldName");
                Boolean visible=flag(row,"display","isDisplay",id), edit=flag(row,"modify","isModify",id);
                String access=Boolean.FALSE.equals(visible)?"hidden":Boolean.FALSE.equals(modify)||Boolean.FALSE.equals(edit)?"readonly":
                        Boolean.TRUE.equals(visible)&&Boolean.TRUE.equals(edit)&&Boolean.TRUE.equals(modify)?"editable":"unspecified";
                field.put("access",access);
                if (visible!=null) field.put("display",visible);
                if (edit!=null) field.put("modify",edit);
                fields.add(field);
            }
            entry.put("fields",fields);result.add(entry);
        }
        if (result.isEmpty()) issue(id,"NO_FORM","未读到表单绑定");
        return result;
    }
    private Boolean flag(JSONObject row,String key,String alias,String id) {
        Boolean a=row.getBoolean(key),b=row.getBoolean(alias);
        if (a!=null && b!=null && !a.equals(b)) {issue(id,"FIELD_FLAGS_MISMATCH","字段权限标志不一致");return false;}
        return a!=null?a:b;
    }
    private JSONArray events(JSONObject p,String id) {
        JSONArray list=new JSONArray();
        for (Object item:array(p,"executionListeners")) {
            JSONObject event=pick((JSONObject)item,"event","clazz");list.add(event);
            if (text(event,"clazz").isEmpty()) issue(id,"EVENT_CLASS_UNKNOWN","事件未读到 Java 类");
        }
        return list;
    }
    private JSONArray menus(JSONObject p,String id) {
        JSONArray result=new JSONArray();Set<String> names=new HashSet<>();
        for (Object item:array(p,"commentModels")) {
            JSONObject row=(JSONObject)item, m=pick(row,"id","actionName","actionType","isDefault","validateForm","targetDefId","orderIndex");
            String name=text(row,"actionName"), action=text(row,"actionType"), raw=text(row,"targetDefId");
            if (!name.isEmpty() && !names.add(name)) issue(id,"DUPLICATE_MENU","同一节点存在同名菜单");
            if (name.matches(".*%u[0-9a-fA-F]{4}.*")) issue(id,"ENCODED_MENU","菜单名可能重复编码");
            if (action.startsWith("JUMP_TO_") || action.startsWith("BACK_TO_")) {
                String[] parts=raw.split("\\|",-1);String[] targets=parts[0].split("%",-1);
                if ("JUMP_TO_SPECIFY_USERTASK".equals(action) && targets.length==2) m.put("returnTaskId",targets[1]);
                else if ("JUMP_TO_USERTASK".equals(action)) m.put("resumeTaskId",parts[0]);
                else if ("JUMP_TO_USERSTART".equals(action)) m.put("returnToStart",true);
                if (!targets[0].isEmpty() && !"JUMP_TO_USERTASK".equals(action)) m.put("terminateTaskIds",Arrays.asList(targets[0].split(",")));
                JSONArray clean=new JSONArray();
                if (parts.length>1) for (String value:parts[1].split(",")) {
                    String[] t=value.split(":");
                    if (t.length!=3 || !("i".equals(t[0]) || "o".equals(t[0]))) {issue(id,"INVALID_CLEANUP","退回清理表达式无法识别");continue;}
                    JSONObject entry=new JSONObject(true);entry.put("direction",t[0]);entry.put("gatewayId",t[1]);entry.put("flowId",t[2]);clean.add(entry);
                }
                m.put("clearTransitions",clean);
            }
            result.add(m);
        }
        return result;
    }

    private void check() {
        for (Map.Entry<String,JSONObject> entry:flows.entrySet()) {
            JSONObject edge=entry.getValue();String from=text(edge,"from"),to=text(edge,"to");
            if (!nodes.containsKey(from) || !nodes.containsKey(to)) {problem(entry.getKey(),"DANGLING_FLOW","连线端点不存在");continue;}
            incoming.get(to).add(entry.getKey());outgoing.get(from).add(entry.getKey());
        }
        List<String> starts=new ArrayList<>(),ends=new ArrayList<>();
        for (String id:nodes.keySet()) {
            JSONObject n=nodes.get(id),p=properties.get(id);String type=text(n,"type");
            List<String> in=incoming.get(id),out=outgoing.get(id);
            out.sort(Comparator.comparingInt(k->flows.get(k).getIntValue("order")));
            n.put("incoming",in);n.put("outgoing",out);
            if (!refs(p,"incoming",in) || !refs(p,"outgoing",out)) problem(id,"FLOW_REFERENCE_MISMATCH","节点引用与画布连线不一致");
            if ("startEvent".equals(type)) starts.add(id);
            if ("endEvent".equals(type)) ends.add(id);
            if (in.isEmpty()!=type.equals("startEvent") || out.isEmpty()!=type.equals("endEvent")) problem(id,"BROKEN_PATH","节点入线或出线缺失或方向错误");
            if (gateway(type)) {
                n.put("direction",in.size()>1?(out.size()>1?"mixed":"join"):"split");
                String def=text(n,"defaultFlowId");
                if (!def.isEmpty() && !out.contains(def)) problem(id,"INVALID_DEFAULT","默认线不属于本网关");
                if (out.size()>1 && !"parallelGateway".equals(type) && def.isEmpty()) issue(id,"NO_DEFAULT","无默认线，需确认条件覆盖范围");
                if (in.size()>1 && "inclusiveGateway".equals(type) && out.size()==1 && def.isEmpty()) issue(id,"JOIN_WITHOUT_DEFAULT","包容汇聚缺少默认出线");
                if (out.size()>1 && in.size()>1) problem(id,"MIXED_GATEWAY","混合网关仅展示结构");
                checkMenuConditions(id,in,out);
            } else if (out.size()>1 || in.size()>1) problem(id,"IMPLICIT_GATEWAY","隐式分流或汇聚需核对原图");
            if ("userTask".equals(type)) checkReturns(id,n,in);
        }
        if (starts.size()!=1 || ends.isEmpty()) problem("process","BOUNDARY_COUNT","路径分析需要一个开始节点和至少一个结束节点");
        Set<String> forward=reach(starts,outgoing,"to"),reverse=reach(ends,incoming,"from");
        Map<String,Integer> degree=new HashMap<>();Deque<String> queue=new ArrayDeque<>();
        for (String id:nodes.keySet()) {
            if (!forward.contains(id)) problem(id,"UNREACHABLE","从开始节点无法到达");
            if (!reverse.contains(id)) problem(id,"NO_END_PATH","无法到达结束节点");
            degree.put(id,incoming.get(id).size());if (degree.get(id)==0) queue.add(id);
        }
        while (!queue.isEmpty()) {
            String id=queue.remove();order.add(id);
            for (String flow:outgoing.get(id)) {
                String to=text(flows.get(flow),"to");if (degree.merge(to,-1,Integer::sum)==0) queue.add(to);
            }
        }
        if (order.size()!=nodes.size()) problem("process","CYCLE","画布存在循环，不展开重复轮次");
        else if (analyzable) pairGateways();
    }
    // The first common postdominator of every branch is the candidate merge.
    private void pairGateways() {
        Map<String,BitSet> post=new HashMap<>();
        for (int i=order.size()-1;i>=0;i--) {
            String id=order.get(i); BitSet shared=null;
            for (String edge:outgoing.get(id)) {
                BitSet targets=post.get(text(flows.get(edge),"to"));
                if (shared==null) shared=(BitSet)targets.clone(); else shared.and(targets);
            }
            if (shared==null) shared=new BitSet();
            int first=shared.nextSetBit(0);
            if (outgoing.get(id).size()>1 && first>=0) {
                String join=order.get(first);
                if (incoming.get(join).size()>1 && text(nodes.get(id),"type").equals(text(nodes.get(join),"type"))) {
                    nodes.get(id).put("joinId",join);
                    if (!nodes.get(join).containsKey("splitId")) nodes.get(join).put("splitId",id);
                    else problem(join,"AMBIGUOUS_JOIN","多个分流共用汇聚点，无法唯一配对");
                } else problem(id,"UNPAIRED_GATEWAY","分流和汇聚的类型或位置不匹配");
            }
            shared.set(i);post.put(id,shared);
        }
    }
    private void checkMenuConditions(String id,List<String> in,List<String> out) {
        for (String edge:out) for (Object item:flows.get(edge).getJSONArray("conditions")) {
            JSONObject condition=(JSONObject)item;
            if (!"USER_COMMENT".equals(condition.get("contextScope"))) continue;
            JSONObject owner=in.size()==1?nodes.get(text(flows.get(in.get(0)),"from")):null;
            boolean found=false;
            if (owner!=null) for (Object raw:array(owner,"menus")) {
                JSONObject m=(JSONObject)raw;
                if (text(m,"id").equals(condition.get("itemName")) && text(m,"id").equals(condition.get("resourceSet"))
                        && text(m,"actionName").equals(condition.get("compareValue"))) found=true;
            }
            if (!found) problem(edge,"MENU_BINDING","条件未绑定到前置任务的有效审核菜单");
        }
    }
    private void checkReturns(String id,JSONObject n,List<String> in) {
        for (Object item:n.getJSONArray("menus")) {
            JSONObject m=(JSONObject)item;String action=text(m,"actionType");
            if (!m.containsKey("clearTransitions")) continue;
            String target=text(m,"returnTaskId");
            if ("JUMP_TO_SPECIFY_USERTASK".equals(action) && (!nodes.containsKey(target) || !"userTask".equals(nodes.get(target).get("type"))))
                issue(id,"RETURN_TARGET","指定退回目标不是有效人工任务");
            String resume=text(m,"resumeTaskId");
            if (!resume.isEmpty() && (!nodes.containsKey(resume) || !"userTask".equals(nodes.get(resume).get("type"))))
                issue(id,"RETURN_TARGET","补正目标不是有效人工任务");
            if (m.containsKey("terminateTaskIds")) for (Object sibling:array(m,"terminateTaskIds")) {
                if (!nodes.containsKey(sibling) || !"userTask".equals(nodes.get(sibling).get("type")))
                    issue(id,"INVALID_RETURN_SCOPE","退回结束范围包含无效人工任务");
            }
            Set<String> cleared=new HashSet<>();
            for (Object value:m.getJSONArray("clearTransitions")) {
                JSONObject row=(JSONObject)value;String flow=text(row,"flowId"),gw=text(row,"gatewayId");
                if (!nodes.containsKey(gw) || !gateway(text(nodes.get(gw),"type")) || !flows.containsKey(flow)
                        || !gw.equals(flows.get(flow).get("o".equals(row.get("direction"))?"from":"to")))
                    issue(id,"INVALID_CLEANUP","网关与清理连线或方向不匹配");
                else cleared.add(flow);
            }
            if (m.getBooleanValue("returnToStart") && m.getJSONArray("clearTransitions").size()==1)
                issue(id,"SINGLE_RETURN_CLEANUP","7 单项清理可能未生效，核对本组汇聚入线及第二轮是否提前归档");
            for (String flow:in) {
                String source=text(flows.get(flow),"from");String kind=text(nodes.get(source),"type");
                if ("exclusiveGateway".equals(kind) && outgoing.get(source).size()>1 && !target.isEmpty() && !cleared.contains(flow))
                    issue(id,"RETURN_FLOW_NOT_CLEARED","排他分支跨档退回可能留下活动出线");
                if ("parallelGateway".equals(kind) && outgoing.get(source).size()>1 && m.getBooleanValue("returnToStart") && cleared.isEmpty())
                    issue(id,"PARALLEL_RETURN_SCOPE","并行退回未登记汇聚清理范围");
            }
        }
    }
    private Set<String> reach(List<String> seeds,Map<String,List<String>> links,String endpoint) {
        Set<String> seen=new HashSet<>(seeds);Deque<String> q=new ArrayDeque<>(seeds);
        while (!q.isEmpty()) for (String flow:links.get(q.remove())) {
            String id=text(flows.get(flow),endpoint);if (seen.add(id)) q.add(id);
        }
        return seen;
    }
    private static boolean refs(JSONObject p,String key,List<String> edges) {
        List<String> ids=new ArrayList<>();
        for (Object item:array(p,key)) ids.add(item instanceof JSONObject?text((JSONObject)item,"id"):String.valueOf(item));
        return ids.size()==edges.size() && new HashSet<>(ids).containsAll(edges);
    }
    private static boolean gateway(String type) {
        return Arrays.asList("exclusiveGateway","parallelGateway","inclusiveGateway").contains(type);
    }
    static JSONObject pick(JSONObject source,String... keys) {
        JSONObject result=new JSONObject(true);
        for (String key:keys) if (source.get(key) instanceof String || source.get(key) instanceof Boolean || source.get(key) instanceof Number) result.put(key,source.get(key));
        return result;
    }
    static JSONArray array(JSONObject p,String key) {
        Object raw=p.get(key);if (raw==null || "".equals(raw)) return new JSONArray();
        if (raw instanceof String && ((String)raw).trim().startsWith("[")) return JSON.parseArray((String)raw);
        if (raw instanceof Collection) return p.getJSONArray(key);
        throw new McpServiceException("INVALID_MODEL_FORMAT","模型属性不是数组："+key);
    }
    static String text(JSONObject o,String key) {return o==null || o.get(key)==null?"":o.getString(key).trim();}
    void issue(String id,String code,String message) {
        if (!reported.add(id+":"+code)) return;
        JSONObject issue=new JSONObject(true);issue.put("elementId",id);issue.put("code",code);issue.put("message",message);issues.add(issue);
    }
    private void problem(String id,String code,String message) {analyzable=false;issue(id,code,message);}
}
