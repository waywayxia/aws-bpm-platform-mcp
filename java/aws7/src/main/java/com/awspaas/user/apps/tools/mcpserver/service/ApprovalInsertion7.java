package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.org.model.UserModel;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** One new read-only approval between adjacent tasks of a horizontal, single-path draft. */
final class ApprovalInsertion7 {
    private ApprovalInsertion7() {}

    static String scalar(Object value) {
        return ProcessDefineBuilder.unescapeUnicode(ModelPlanService.text(value));
    }
    static void requireMode(String type,String op,String mode) {
        require("PROCESS".equalsIgnoreCase(type) && "UPDATE".equalsIgnoreCase(op) && "DRAFT".equalsIgnoreCase(mode),
                "insertApproval 仅允许 PROCESS UPDATE DRAFT");
    }

    static void requireDraft(UserContext user,String id,JSONObject request) {
        require(ProcessVersions7.requireTarget(user,id).getVersionStatus()==0,"仅可修改设计版，请先复制当前运行版");
        if (AmountTiers7.configured(request)) {
            for (Object value : AmountTiers7.steps(request)) requireOwner((JSONObject)value);
        } else requireOwner(spec(request));
    }

    private static void requireOwner(JSONObject spec) {
        UserModel owner=SDK.getORGAPI().getUser(spec.getString("uid"));
        require(owner!=null && !owner.isClosed(),"审批账户不存在或已关闭");
    }

    static JSONObject spec(JSONObject request) {
        require(request!=null && request.size()==1 && request.get("insertApproval") instanceof JSONObject,
                "insertApproval 应单独传入");
        JSONObject spec=request.getJSONObject("insertApproval");
        require(spec.size()==3,"仅传 afterTaskId、title、uid");
        for (String key : Arrays.asList("afterTaskId","title","uid")) {
            String s=ModelPlanService.text(spec.get(key));
            require(!s.isEmpty() && s.equals(spec.get(key)),key+" 必须是非空字符串且首尾无空格");
        }
        require(spec.getString("uid").matches("[\\p{L}\\p{N}_.@-]+"),"须指定单个账户");
        require(spec.getString("title").length()<=64 && !spec.getString("title").matches("(?s).*[<>\\p{Cntrl}].*"),"节点名称无效");
        return spec;
    }

    static JSONObject plan(JSONObject base,String id,JSONObject request,JSONObject preview) {
        if (AmountTiers7.configured(request)) return AmountTiers7.plan(base,id,request,preview);
        JSONObject spec=spec(request), d=copy(base), meta=ProcessGraph7.object(d.get("processProperties"));
        require(meta!=null && Integer.valueOf(0).equals(meta.getInteger("versionStatus")),"基线必须是设计版");
        String title=spec.getString("title"), after=spec.getString("afterTaskId");
        JSONObject es=d.getJSONObject("elements"), pool=null, start=null, end=null;
        List<JSONObject> tasks=new ArrayList<>(), lanes=new ArrayList<>();
        Map<String,JSONObject> edges=new HashMap<>();
        int no=0;
        for (String key : es.keySet()) {
            JSONObject el=es.getJSONObject(key);
            require(key.equals(el.getString("id")),"元素 ID 不一致");
            switch (el.getString("name")) {
                case "verticalPool": require(pool==null,"只支持单泳池"); pool=el; break;
                case "verticalLane": lanes.add(el); break;
                case "startEvent": require(start==null,"只支持单起点"); start=el; break;
                case "endEvent": require(end==null,"只支持单终点"); end=el; break;
                case "userTask":
                    JSONObject a=attrs(el);
                    require(!title.equals(el.getString("title")) && !title.equals(ApprovalInsertion7.scalar(a.get("name"))),"已存在同名节点");
                    require(Integer.valueOf(-1).equals(a.getInteger("sequential")) && !a.getBooleanValue("isClaimTask")
                            && ModelPlanService.text(a.get("defaultSequenceFlow")).isEmpty(),"不支持会签、认领或默认分支");
                    tasks.add(el); no=Math.max(no,a.getIntValue("no")+1); break;
                case "linker":
                    JSONObject flow=attrs(el);
                    require("sequenceFlow".equals(flow.getString("processElemenetType")) && empty(flow,"conditionItem")
                            && ModelPlanService.text(flow.get("compensateSQL")).isEmpty() && ModelPlanService.text(flow.get("name")).isEmpty()
                            && "broken".equals(el.getString("linkerType")) && edges.put(el.getJSONObject("from").getString("id"),el)==null,
                            "仅支持无条件、无补偿的顺序连线"); break;
                default: throw invalid("仅支持横向单线人工流程");
            }
        }
        require(pool!=null && start!=null && end!=null && tasks.size()==lanes.size() && edges.size()==tasks.size()+1,
                "需要一人一泳道、单起止点的标准图");
        tasks.sort(Comparator.comparingInt(ApprovalInsertion7::x));
        lanes.sort(Comparator.comparingInt(ApprovalInsertion7::x));
        List<JSONObject> nodes=new ArrayList<>(); nodes.add(start); nodes.addAll(tasks); nodes.add(end);
        int pos=-1;
        for (int i=0;i<tasks.size();i++) {
            JSONObject t=tasks.get(i), lane=lanes.get(i);
            require(pool.getString("id").equals(lane.getString("parent")) && pool.getJSONArray("children").contains(lane.getString("id"))
                    && empty(lane,"children") && empty(lane,"dataAttributes") && x(t)>=x(lane) && x(t)+width(t)<=x(lane)+width(lane)
                    && (i==0 || x(lane)==x(lanes.get(i-1))+width(lanes.get(i-1))),"泳道与任务位置不匹配");
            if (after.equals(t.getString("id"))) pos=i;
        }
        require(pos>=0 && pos+1<tasks.size(),"afterTaskId 需指向后接人工任务的节点");
        for (int i=0;i<nodes.size()-1;i++) {
            JSONObject left=nodes.get(i),right=nodes.get(i+1),link=edges.get(left.getString("id"));
            require(link!=null && right.getString("id").equals(link.getJSONObject("to").getString("id"))
                    && link.getJSONObject("from").getIntValue("x")==x(left)+width(left) && link.getJSONObject("to").getIntValue("x")==x(right)
                    && link.getJSONObject("from").getIntValue("y")==link.getJSONObject("to").getIntValue("y")
                    && matches(left,"outgoing",link) && matches(right,"incoming",link),"连线、顺序或节点引用不一致");
        }
        JSONObject next=tasks.get(pos+1), downstream=attrs(next), form=singleForm(downstream);
        String fid=form.getString("formId");
        require(fid!=null && !fid.isEmpty() && fid.equals(singleForm(attrs(tasks.get(pos))).getString("formId")),"相邻任务须使用同一张表单");
        JSONObject lane=lanes.get(pos+1), newLane=copy(lane);
        int delta=width(lane);
        String newId=ProcessDefineBuilder.objId();
        JSONObject node=ProcessDefineBuilder.shape(newId,"userTask",title,"bpmn");
        node.put("props",copy(next.getJSONObject("props")));
        JSONObject task=JSON.parseObject("{\"route\":{\"type\":\"fixedUsers\",\"users\":[]},\"formPermissions\":{\"readonly\":true}}");
        task.put("title",title); task.getJSONObject("route").getJSONArray("users").add(spec.getString("uid"));
        // The builder's last-task menu contains just 提交. Never clone the downstream task's events or buttons.
        JSONArray permissions=ProcessGraph7.array(downstream,"operatingAuthorization");
        require(permissions.size()==1 && fid.equals(permissions.getJSONObject(0).getString("mainFormID")),"下游须配置单表单操作权限");
        JSONObject group=permissions.getJSONObject(0), main=group.getJSONObject(fid);
        require(main!=null && Boolean.FALSE.equals(main.getBoolean("isFormDataModify")),"下游须为整表只读");
        for (String key:group.keySet()) if (!key.equals(fid) && !key.equals("mainFormID")) {
            JSONObject grid=group.getJSONObject(key);
            require(grid!=null && Boolean.FALSE.equals(grid.getBoolean("isFormDataAdd")) && Boolean.FALSE.equals(grid.getBoolean("isFormDataRemove"))
                    && Boolean.FALSE.equals(grid.getBoolean("isFIRefBtn")),"下游子表仍可增删或关联录入");
        }
        task.put("_operatingAuthorization",permissions);
        node.put("dataAttributes",ProcessDefineBuilder.taskAttributes(newId,id,task,fid,1,2,no,new ArrayList<>()));
        JSONObject props=attrs(node);
        require(props.getJSONArray("operatingAuthorization").equals(downstream.getJSONArray("operatingAuthorization")),
                "下游须为标准只读表单权限");
        JSONArray fields=copy(form).getJSONArray("boPropertys");
        if (fields==null) fields=new JSONArray();
        for (Object field : fields) ((JSONObject)field).put("id",ProcessDefineBuilder.objId());
        singleForm(props).put("boPropertys",fields);
        newLane.put("id",ProcessDefineBuilder.objId()); newLane.put("title",title); newLane.put("text",title);
        pool.getJSONArray("children").add(pos+1,newLane.getString("id"));
        add(pool.getJSONObject("props"),"w",delta); add(d.getJSONObject("page"),"width",delta);
        for (int i=pos+1;i<tasks.size();i++) {
            shift(lanes.get(i),delta); shift(tasks.get(i),delta);
            JSONObject edge=edges.get(tasks.get(i).getString("id"));
            add(edge.getJSONObject("from"),"x",delta); add(edge.getJSONObject("to"),"x",delta);
            for (Object point : edge.getJSONArray("points")) add((JSONObject)point,"x",delta);
            JSONObject flow=attrs(edge); flow.put("orderIndex",i+2); edge.put("orderIndex",i+2); put(edge,flow);
        }
        shift(end,delta);
        JSONObject split=edges.get(after); split.getJSONObject("to").put("id",newId);
        JSONObject link=ProcessDefineBuilder.linker(newId,next.getString("id"),id,pos+2,node,next);
        edges.put(newId,link);
        for (JSONObject e : Arrays.asList(newLane,node,link)) es.put(e.getString("id"),e);
        nodes.add(pos+2,node);
        for (int i=pos+2;i<nodes.size();i++) {
            JSONObject n=nodes.get(i), p=n==node ? props : attrs(n);
            p.put("incoming",reference(edges.get(nodes.get(i-1).getString("id"))));
            if (n!=end) p.put("outgoing",reference(edges.get(n.getString("id"))));
            put(n,p);
        }
        preview.putAll(spec); preview.put("taskId",newId); preview.put("beforeTaskId",next.getString("id"));
        preview.put("formId",fid); preview.put("readonly",true);
        return d;
    }
    // The designer regenerates presentation fields and field-binding IDs during save.
    static boolean matchesSaved(JSONObject expected,JSONObject actual) {
        if (!expected.getJSONObject("elements").keySet().equals(actual.getJSONObject("elements").keySet())) return false;
        JSONObject left=ProcessGraph7.describe(expected,32), right=ProcessGraph7.describe(actual,32);
        for (String key:List.of("processEvents","nodes","flows")) if (!left.get(key).equals(right.get(key))) return false;
        return true;
    }
    private static boolean matches(JSONObject node,String key,JSONObject edge) {
        JSONArray refs=attrs(node).getJSONArray(key);
        return refs!=null && refs.size()==1 && edge.getString("id").equals(refs.getJSONObject(0).getString("id"));
    }
    private static JSONObject singleForm(JSONObject task) {
        JSONArray forms=task.getJSONArray("formSets");
        require(forms!=null && forms.size()==1,"只支持单表单节点"); return forms.getJSONObject(0);
    }
    private static JSONArray reference(JSONObject edge) { JSONArray refs=new JSONArray(); refs.add(attrs(edge)); return refs; }
    static JSONObject attrs(JSONObject el) {
        JSONObject a=ProcessGraph7.propertiesOf(el); require(a!=null,"缺少 AWSProperties"); return a;
    }
    static void put(JSONObject el,JSONObject a) {
        for (Object item : el.getJSONArray("dataAttributes")) {
            JSONObject attr=(JSONObject)item;
            if ("AWSProperties".equals(attr.getString("name"))) {
                attr.put("value",ProcessDefineBuilder.urlEncode(ProcessDefineBuilder.escapeJson(a.toJSONString()))); return;
            }
        }
        throw invalid("缺少 AWSProperties");
    }
    private static boolean empty(JSONObject obj,String key) { return obj.get(key)==null || obj.getJSONArray(key).isEmpty(); }
    private static JSONObject copy(JSONObject obj) { return JSON.parseObject(obj.toJSONString()); }
    private static int x(JSONObject el) { return el.getJSONObject("props").getIntValue("x"); }
    private static int width(JSONObject el) { return el.getJSONObject("props").getIntValue("w"); }
    private static void add(JSONObject p,String key,int delta) { p.put(key,p.getIntValue(key)+delta); }
    private static void shift(JSONObject el,int delta) { add(el.getJSONObject("props"),"x",delta); }
    static void require(boolean ok,String reason) { if (!ok) throw invalid(reason); }
    private static McpServiceException invalid(String reason) { return new McpServiceException("INVALID_APPROVAL_INSERT",reason); }
}
