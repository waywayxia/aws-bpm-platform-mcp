package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ApprovalInsertion63.attrs;
import static com.awspaas.user.apps.tools.mcpserver.service.ApprovalInsertion63.put;

/** Patch only the serial exclusive diamonds produced by AmountTiers63, without replacing their IDs. */
final class TierUpdate63 {
    static final String KEY="updateApprovalTiers";
    private static final String FIXED="com.actionsoft.bpms.commons.performer.impl.user.FixUsers";
    private static final String CREATOR="com.actionsoft.bpms.commons.performer.impl.user.ProcessCreater";
    private static final String RETURN="退回申请";
    private final JSONObject elements;
    private final Map<String,JSONObject> nodes=new LinkedHashMap<>();
    private final Map<String,List<JSONObject>> edges=new HashMap<>();
    private final Set<String> seen=new HashSet<>();
    private final JSONArray tiers=new JSONArray();
    private String start,first,anchor,field;

    static Map<String,JSONObject> changes(JSONObject request) {
        require(request.size()==1 && request.get(KEY) instanceof JSONArray,"updateApprovalTiers 仅接受独立的非空数组");
        JSONArray rows=request.getJSONArray(KEY);
        require(!rows.isEmpty() && rows.size()<=5,"请指定 1 至 5 个要调整的审批档");
        Map<String,JSONObject> result=new LinkedHashMap<>();
        for (Object value : rows) {
            require(value instanceof JSONObject,"调整项须为对象");
            JSONObject row=(JSONObject)value;
            require(row.size()>1 && Arrays.asList("taskId","minAmount","uid","returnToStart").containsAll(row.keySet())
                    && row.get("taskId") instanceof String && !row.getString("taskId").trim().isEmpty(),"需要 taskId 与至少一项变更");
            require(result.put(row.getString("taskId"),row)==null,"同一档不能重复指定");
            if (row.containsKey("returnToStart")) require(Boolean.TRUE.equals(row.get("returnToStart")),"returnToStart 仅支持 true 追加退回申请菜单");
            if (row.containsKey("uid")) require(row.get("uid") instanceof String && row.getString("uid").matches("[\\p{L}\\p{N}_.@-]+"),"每档只能指定单个账户");
            if (row.containsKey("minAmount")) require(row.get("minAmount") instanceof String,"minAmount 使用十进制字符串");
        }
        return result;
    }

    static JSONObject plan(UserContext user,String id,JSONObject base,JSONObject request,JSONObject preview) {
        Map<String,JSONObject> changes=changes(request);
        require(ProcessVersions63.requireTarget(user,id).getVersionStatus()==0,"仅可调整设计版");
        JSONObject target=JSON.parseObject(base.toJSONString());
        TierUpdate63 graph=new TierUpdate63(target);
        graph.patch(changes,preview);
        graph.verify(user,id,target);
        return target;
    }

    static void checkTarget(UserContext user,String id,JSONObject target) {
        TierUpdate63 graph=new TierUpdate63(target);
        graph.verifyGraph(); graph.verify(user,id,target);
    }

    private void verify(UserContext user,String id,JSONObject target) {
        JSONObject input=new JSONObject(true), wrapper=new JSONObject(true);
        input.put("afterTaskId",anchor); input.put("amountField",field); input.put("tiers",tiers);
        wrapper.put("insertApproval",input);
        // Validate the whole resulting scale, including unchanged neighbours, and the live BO metadata.
        ApprovalInsertion63.requireDraft(user,id,wrapper);
        AmountTiers63.verifySource(wrapper,target);
    }

    TierUpdate63(JSONObject graph) {
        require(Integer.valueOf(0).equals(graph.getJSONObject("processProperties").getInteger("versionStatus")),"仅可调整设计版");
        elements=graph.getJSONObject("elements");
        for (String id : elements.keySet()) {
            JSONObject e=elements.getJSONObject(id);
            require(id.equals(e.getString("id")),"图形 ID 不一致");
            String kind=e.getString("name");
            if ("verticalPool".equals(kind) || "verticalLane".equals(kind)) continue;
            if ("linker".equals(kind)) {
                edges.computeIfAbsent(e.getJSONObject("from").getString("id"),k->new ArrayList<>()).add(e);
            } else {
                if ("startEvent".equals(kind)) { require(start==null,"必须只有一个开始事件"); start=id; }
                nodes.put(id,attrs(e));
            }
        }
        require(start!=null && nodes.keySet().containsAll(edges.keySet()),"找不到开始事件或连线源节点");
    }

    void patch(Map<String,JSONObject> changes,JSONObject preview) {
        walk(new LinkedHashMap<>(changes),preview);
        require(!preview.getJSONArray("changes").isEmpty(),"没有实际变更，未生成计划");
    }

    private void verifyGraph() { walk(new LinkedHashMap<>(),new JSONObject(true)); }

    private void walk(Map<String,JSONObject> changes,JSONObject preview) {
        JSONArray edits=new JSONArray(); preview.put("changes",edits);
        seen.add(start);
        String cur=first=next(start), previous=null;
        require(CREATOR.equals(node(first,"userTask").get("routeClazzName")),"首个人工任务必须由申请人办理");
        boolean pastTiers=false;
        while (!"endEvent".equals(kind(cur))) {
            require(seen.add(cur),"审批路径出现循环");
            if ("userTask".equals(kind(cur))) {
                require(node(cur,"userTask").getIntValue("sequential")==-1,"不支持会签");
                if (!tiers.isEmpty()) pastTiers=true;
                previous=cur; cur=next(cur); continue;
            }
            require(previous!=null && !pastTiers && tiers.size()<5,"仅支持连续的标准分级审批");
            if (anchor==null) anchor=previous;
            JSONObject split=node(cur,"exclusiveGateway");
            List<JSONObject> pair=edges.get(cur);
            require(pair!=null && pair.size()==2,"分流须有唯一条件线和默认线");
            String skipId=split.getString("defaultSequenceFlow");
            require(skipId!=null && skipId.equals(elements.getJSONObject(cur).get("defaultLine")),"默认出线不一致");
            JSONObject skip=pair.get(0), branch=pair.get(1);
            if (skipId.equals(branch.get("id"))) { JSONObject swap=skip; skip=branch; branch=swap; }
            require(skipId.equals(skip.get("id")) && conditions(skip).isEmpty() && conditions(branch).size()==1,"默认线或条件数量异常");
            String taskId=dest(branch), merge=dest(skip);
            require(seen.add(taskId) && seen.add(merge),"分级支路重复引用节点");
            JSONObject task=node(taskId,"userTask");
            require(Arrays.asList(cur,taskId,first,branch.getString("id")).stream()
                    .allMatch(k -> k!=null && k.matches("[a-zA-Z0-9_-]+")),"流程标识格式不适合退回菜单");
            require(merge.equals(next(taskId)),"加审支路未回到本档汇聚");
            node(merge,"exclusiveGateway");
            JSONObject rule=conditions(branch).getJSONObject(0);
            if (field==null) field=rule.getString("itemName");
            require(field!=null && field.equals(rule.get("itemName")) && "BO_DATA".equals(rule.get("contextScope")) && ">=".equals(rule.get("compareType")),"非标准金额下限条件");
            JSONObject route=task.getJSONObject("routeTxt");
            require(FIXED.equals(task.get("routeClazzName")) && route!=null && FIXED.equals(route.get("routeType"))
                    && route.equals(task.getJSONObject("routeJSONObject")) && task.getIntValue("sequential")==-1
                    && !task.getBooleanValue("isClaimTask") && route.get("uids") instanceof String
                    && route.getString("uids").matches("[\\p{L}\\p{N}_.@-]+"),"加审节点必须是固定单人路由");
            JSONObject change=changes.remove(taskId);
            if (change!=null) edit(cur,branch,taskId,change,edits);
            for (Object value : task.getJSONArray("commentModels")) {
                JSONObject menu=(JSONObject)value;
                if (RETURN.equals(menu.getString("actionName")))
                    require("JUMP_TO_SPECIFY_USERTASK".equals(menu.getString("actionType")) &&
                            ("%"+first+"|o:"+cur+":"+branch.getString("id")).equals(menu.getString("targetDefId")),
                            "退回申请的目标或本档条件线清理范围不正确");
            }
            JSONObject tier=new JSONObject(true);
            tier.put("title",elements.getJSONObject(taskId).getString("title"));
            tier.put("uid",route.get("uids")); tier.put("minAmount",conditions(branch).getJSONObject(0).get("compareValue"));
            tiers.add(tier); cur=next(merge);
        }
        require(seen.add(cur) && seen.size()==nodes.size() && !edges.containsKey(cur) && !tiers.isEmpty() && pastTiers,"图中存在其他分支或缺少下游人工节点");
        require(changes.isEmpty(),"taskId 必须指向条件支路上的加审任务");
        preview.put("amountField",field); preview.put("tiers",tiers);
        JSONObject check=new JSONObject(true), wrapper=new JSONObject(true);
        check.put("amountField",field);check.put("afterTaskId",anchor);check.put("tiers",tiers);wrapper.put("insertApproval",check);
        AmountTiers63.steps(wrapper);
    }

    private void edit(String splitId,JSONObject branch,String taskId,JSONObject change,JSONArray edits) {
        JSONObject task=nodes.get(taskId), detail=new JSONObject(true), line=attrs(branch);
        JSONObject condition=line.getJSONArray("conditionItem").getJSONObject(0);
        String old=condition.getString("compareValue");
        if (change.containsKey("minAmount") && !old.equals(change.get("minAmount"))) {
            require(("≥"+old).equals(ProcessReadback.scalar(line.get("name"))) && ("≥"+old).equals(branch.get("title"))
                    && branch.get("title").equals(branch.get("text")),"条件线有自定义标签，请先核对原模型");
            String amount=change.getString("minAmount"), label="≥"+amount;
            condition.put("compareValue",amount); line.put("name",label); branch.put("text",label); branch.put("title",label);
            put(branch,line);
            replaceReference(nodes.get(splitId),"outgoing",line); replaceReference(task,"incoming",line);
            put(elements.getJSONObject(splitId),nodes.get(splitId));
            detail.put("fromMinAmount",old); detail.put("minAmount",amount); detail.put("linkId",branch.get("id"));
        }
        JSONObject route=task.getJSONObject("routeTxt");
        if (change.containsKey("uid") && !change.get("uid").equals(route.get("uids"))) {
            detail.put("fromUid",route.get("uids")); detail.put("uid",change.get("uid"));
            route.put("uids",change.get("uid")); task.getJSONObject("routeJSONObject").put("uids",change.get("uid"));
        }
        if (change.containsKey("returnToStart")) {
            JSONArray menu=task.getJSONArray("commentModels");
            require(menu!=null && menu.size()==1 && "提交".equals(menu.getJSONObject(0).get("actionName"))
                    && menu.getJSONObject(0).getBooleanValue("isDefault"),"退回申请仅可追加到单一提交菜单，不能重复添加");
            JSONObject back=ProcessDefineBuilder.comment(RETURN,"JUMP_TO_SPECIFY_USERTASK",false);
            // Returning leaves the split-to-task transition active when the next round skips this tier.
            // Limit native cleanup to the selected outgoing line of this particular split.
            String cleanup="o:"+splitId+":"+branch.getString("id");
            back.put("targetDefId","%"+first+"|"+cleanup);
            back.put("validateForm",false); back.put("isValidateForm",false);
            detail.put("clearTransition",cleanup);
            menu.add(back); detail.put("returnTargetId",first); detail.put("menuId",back.get("id"));
        }
        if (!detail.isEmpty()) {
            put(elements.getJSONObject(taskId),task); detail.put("taskId",taskId); edits.add(detail);
        }
    }

    private static void replaceReference(JSONObject node,String key,JSONObject line) {
        JSONArray refs=node.getJSONArray(key); int count=0;
        for (int i=0;i<refs.size();i++) if (line.get("id").equals(refs.getJSONObject(i).get("id"))) {
            refs.set(i,JSON.parseObject(line.toJSONString())); count++;
        }
        require(count==1,"图形连线与节点引用不一致");
    }
    private String kind(String id) {
        require(nodes.containsKey(id),"找不到连线端点"); return elements.getJSONObject(id).getString("name");
    }
    private JSONObject node(String id,String expected) {
        require(expected.equals(kind(id)),"非标准分级图"); return nodes.get(id);
    }
    private String next(String id) {
        List<JSONObject> lines=edges.get(id);
        require(lines!=null && lines.size()==1 && conditions(lines.get(0)).isEmpty(),"只支持串行的分级审批");
        return dest(lines.get(0));
    }
    private String dest(JSONObject edge) { return edge.getJSONObject("to").getString("id"); }
    private JSONArray conditions(JSONObject edge) { return attrs(edge).getJSONArray("conditionItem"); }
    private static void require(boolean ok,String reason) {
        if (!ok) throw new McpServiceException("INVALID_TIER_UPDATE",reason);
    }
}
