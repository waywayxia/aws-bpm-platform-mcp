package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.math.BigDecimal;
import java.util.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ApprovalInsertion7.*;

/** Insert cumulative, optional read-only tasks. Each tier owns a split and a merge. */
final class AmountTiers7 {
    private AmountTiers7() {}

    static boolean configured(JSONObject request) {
        if (request==null || !(request.get("insertApproval") instanceof JSONObject)) return false;
        JSONObject spec=request.getJSONObject("insertApproval");
        return spec.containsKey("tiers") || spec.containsKey("amountField");
    }

    static JSONArray steps(JSONObject request) {
        JSONObject input=request.getJSONObject("insertApproval");
        require(request.size()==1 && input.size()==3 && input.get("amountField") instanceof String
                && input.getString("amountField").matches("[A-Za-z][A-Za-z0-9_]*") && input.get("tiers") instanceof JSONArray,
                "分级加审仅传 afterTaskId、amountField 和 tiers");
        JSONArray rows=input.getJSONArray("tiers"), steps=new JSONArray();
        require(!rows.isEmpty() && rows.size()<=5,"支持 1 至 5 档金额审批");
        BigDecimal last=BigDecimal.ZERO;
        Set<String> names=new HashSet<>();
        for (Object value : rows) {
            require(value instanceof JSONObject,"每档须为对象");
            JSONObject row=(JSONObject)value;
            require(row.size()==3 && row.get("minAmount") instanceof String
                    && row.getString("minAmount").matches("(?:0|[1-9][0-9]{0,15})(?:\\.[0-9]{1,2})?"),
                    "每档传 title、uid、minAmount，下限用十进制字符串，最多两位小数");
            BigDecimal min=new BigDecimal(row.getString("minAmount"));
            require(min.compareTo(last)>0,"金额下限须为正数并严格递增"); last=min;
            JSONObject task=new JSONObject(true), wrapper=new JSONObject(true);
            task.put("afterTaskId",input.get("afterTaskId")); task.put("title",row.get("title")); task.put("uid",row.get("uid"));
            wrapper.put("insertApproval",task); ApprovalInsertion7.spec(wrapper);
            require(names.add(task.getString("title")),"分级审批节点名称不能重复");
            steps.add(task);
        }
        return steps;
    }

    private static JSONObject source(JSONObject definition,JSONObject input) {
        JSONObject anchor=definition.getJSONObject("elements").getJSONObject(input.getString("afterTaskId"));
        require(anchor!=null && "userTask".equals(anchor.getString("name")),"未找到原人工任务");
        JSONArray forms=attrs(anchor).getJSONArray("formSets");
        require(forms!=null && forms.size()==1,"金额条件需要单一表单");
        JSONObject form=forms.getJSONObject(0);
        FormModel model=com.actionsoft.bpms.form.design.cache.FormCache.getInstance().getModel(form.getString("formId"));
        require(model!=null && !model.isDeleted() && com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy.isAppAllowed(model.getAppId()),"表单不存在或超出范围");
        BOModel main=null;
        for (FormItemModel binding : model.getFormItems()) {
            if (binding.isGrid()) continue;
            require(main==null,"表单有多个主 BO");
            main=BOCache.getInstance().getModel(binding.getBoModelId());
            require(main!=null && !main.isDeleted() && model.getAppId().equals(main.getAppId()),"主 BO 不存在");
        }
        require(main!=null && "TABLE".equals(main.getEntityType()),"金额条件仅支持主表 BO");
        String field=input.getString("amountField").toUpperCase(Locale.ROOT);
        BOItemModel column=null;
        for (BOItemModel item : main.getBoItems()) {
            if (!item.isDeleted() && field.equalsIgnoreCase(item.getName())) {
                require(column==null,"金额字段重复"); column=item;
            }
        }
        require(column!=null && Arrays.asList("NUMBER","MONEY").contains(column.getColumnType())
                && "ENTITY".equals(column.getPersistenceType()) && !ModelPlanService.text(column.getTitle()).isEmpty(),
                "amountField 必须是主表持久化数值字段");
        // 7 stores per-field overrides separately. Absence of a row does not unbind a main BO field.
        boolean hidden=false;
        for (Object value : ProcessGraph7.array(form,"boPropertys")) {
            JSONObject f=(JSONObject)value;
            if (main.getId().equals(f.getString("boDefId")) && field.equalsIgnoreCase(f.getString("fieldName")))
                hidden|=Boolean.FALSE.equals(f.getBoolean("display")) || Boolean.FALSE.equals(f.getBoolean("isDisplay"));
        }
        require(!hidden,"当前加审入口不处理锚点显式隐藏的金额字段");
        String length=String.valueOf(column.getLength());
        require(length.matches("[0-9]{1,3}(,[0-9]{1,2})?"),"无法确认金额字段精度");
        String[] parts=length.split(","); int scale=parts.length==1 ? 0 : Integer.parseInt(parts[1]);
        for (Object value : input.getJSONArray("tiers")) {
            BigDecimal min=new BigDecimal(((JSONObject)value).getString("minAmount")).stripTrailingZeros();
            require(min.scale()<=scale && min.precision()-min.scale()<=Integer.parseInt(parts[0])-scale,"下限超出金额字段精度");
        }
        JSONObject result=new JSONObject(true);
        result.put("boName",main.getName()); result.put("field",column.getName()); result.put("fieldTitle",column.getTitle());
        return result;
    }

    static void verifySource(JSONObject request,JSONObject target) {
        if (!configured(request)) return;
        JSONObject input=request.getJSONObject("insertApproval"), expected=source(target,input);
        List<String> actual=new ArrayList<>(), thresholds=new ArrayList<>();
        for (Object obj : input.getJSONArray("tiers")) thresholds.add(((JSONObject)obj).getString("minAmount"));
        for (Object obj : target.getJSONObject("elements").values()) {
            JSONObject link=(JSONObject)obj;
            if (!"linker".equals(link.getString("name"))) continue;
            for (Object item : attrs(link).getJSONArray("conditionItem")) {
                JSONObject rule=(JSONObject)item;
                require("BO_DATA".equals(rule.get("contextScope")) && ">=".equals(rule.get("compareType"))
                        && expected.get("boName").equals(rule.get("resourceSet")) && expected.get("field").equals(rule.get("itemName"))
                        && expected.get("fieldTitle").equals(ApprovalInsertion7.scalar(rule.get("itemTitle"))),"金额字段或标题已变化，请重新规划");
                actual.add(rule.getString("compareValue"));
            }
        }
        Collections.sort(actual); Collections.sort(thresholds);
        require(actual.equals(thresholds),"审批下限与计划不符");
    }

    static JSONObject plan(JSONObject base,String id,JSONObject request,JSONObject preview) {
        JSONObject input=request.getJSONObject("insertApproval"), graph=base;
        JSONArray tasks=steps(request), resolved=new JSONArray();
        JSONObject field=source(base,input);
        // Insert in reverse order at one anchor, before adding any gateways. Only the final graph is saved.
        for (int i=tasks.size()-1;i>=0;i--) {
            JSONObject wrapper=new JSONObject(true), item=new JSONObject(true);
            wrapper.put("insertApproval",tasks.get(i));
            graph=ApprovalInsertion7.plan(graph,id,wrapper,item);
            item.put("minAmount",input.getJSONArray("tiers").getJSONObject(i).getString("minAmount"));
            resolved.add(0,item);
        }
        preview.putAll(field); preview.put("afterTaskId",input.getString("afterTaskId"));
        preview.put("beforeTaskId",resolved.getJSONObject(resolved.size()-1).getString("beforeTaskId"));
        preview.put("tiers",resolved); preview.put("readonly",true);
        surround(graph,id,field,resolved);
        verifySource(request,graph);
        return graph;
    }

    static void surround(JSONObject graph,String pid,JSONObject field,JSONArray tiers) {
        JSONObject es=graph.getJSONObject("elements");
        Map<String,JSONObject> lanes=new HashMap<>(), outgoing=new HashMap<>();
        int no=0;
        for (Object value : es.values()) {
            JSONObject e=(JSONObject)value;
            switch (e.getString("name")) {
                case "verticalLane": lanes.put(e.getString("title"),e); break;
                case "linker": outgoing.put(e.getJSONObject("from").getString("id"),e); break;
                case "verticalPool": break;
                default: no=Math.max(no,attrs(e).getIntValue("no")+1);
            }
        }
        JSONObject first=tiers.getJSONObject(0), previous=es.getJSONObject(first.getString("afterTaskId"));
        JSONObject bridge=outgoing.get(previous.getString("id"));
        int order=attrs(bridge).getIntValue("orderIndex");
        int y=bridge.getJSONObject("from").getIntValue("y");
        for (Object value : tiers) {
            JSONObject tier=(JSONObject)value, node=es.getJSONObject(tier.getString("taskId"));
            JSONObject lane=lanes.get(tier.getString("title")).getJSONObject("props"), box=node.getJSONObject("props");
            int cx=box.getIntValue("x")+box.getIntValue("w")/2;
            require(cx-lane.getIntValue("x")>=160 && lane.getIntValue("x")+lane.getIntValue("w")-cx>=160
                    && y-lane.getIntValue("y")>=185 && box.getIntValue("w")<=150 && box.getIntValue("h")<=90,
                    "泳道空间不足，请调整标准横向布局");
            box.put("y",y-125-box.getIntValue("h")/2);
            JSONObject split=gate(es,pid,cx-120,y,no++,true), merge=gate(es,pid,cx+120,y,no++,false);
            connect(bridge,previous,split,pid,order++);
            JSONObject branch=flow(es,split,node,pid,order++), back=flow(es,node,merge,pid,order++);
            ProcessDefineBuilder.branchBend(branch,split,node,false,true);
            ProcessDefineBuilder.branchBend(back,node,merge,false,false);
            JSONObject cond=new JSONObject(true); cond.putAll(field); cond.put("op",">="); cond.put("value",tier.getString("minAmount"));
            ProcessDefineBuilder.applyCondition(branch,cond,"≥"+tier.getString("minAmount"));
            JSONObject skip=flow(es,split,merge,pid,order++);
            ProcessDefineBuilder.applyCondition(skip,null,"未达下限");
            split.put("defaultLine",skip.getString("id"));
            tier.put("splitId",split.getString("id")); tier.put("mergeId",merge.getString("id"));
            previous=merge; bridge=outgoing.get(node.getString("id"));
        }
        JSONObject next=es.getJSONObject(bridge.getJSONObject("to").getString("id"));
        connect(bridge,previous,next,pid,order++);
        while (outgoing.containsKey(next.getString("id"))) {
            JSONObject line=outgoing.get(next.getString("id"));
            number(line,order++); next=es.getJSONObject(line.getJSONObject("to").getString("id"));
        }
        references(es);
    }

    private static JSONObject gate(JSONObject es,String pid,int x,int y,int no,boolean split) {
        String id=ProcessDefineBuilder.objId(), kind="exclusiveGateway";
        JSONObject g=ProcessDefineBuilder.shape(id,kind,"","bpmn");
        g.put("props",ProcessDefineBuilder.centered(false,x,y,50,50,split?27:28));
        g.put("dataAttributes",ProcessDefineBuilder.gatewayAttributes(id,pid,kind,no,new ArrayList<>()));
        es.put(id,g); return g;
    }
    private static JSONObject flow(JSONObject es,JSONObject a,JSONObject b,String pid,int order) {
        JSONObject e=ProcessDefineBuilder.linker(a.getString("id"),b.getString("id"),pid,order,a,b);
        es.put(e.getString("id"),e); return e;
    }
    private static void connect(JSONObject bridge,JSONObject a,JSONObject b,String pid,int order) {
        JSONObject geometry=ProcessDefineBuilder.linker(a.getString("id"),b.getString("id"),pid,order,a,b);
        for (String key : Arrays.asList("from","to","points")) bridge.put(key,geometry.get(key));
        number(bridge,order);
    }
    private static void number(JSONObject link,int order) {
        JSONObject p=attrs(link); p.put("orderIndex",order); link.put("orderIndex",order); put(link,p);
    }
    private static void references(JSONObject es) {
        List<JSONObject> lines=new ArrayList<>();
        for (Object obj : es.values()) if ("linker".equals(((JSONObject)obj).get("name"))) lines.add((JSONObject)obj);
        lines.sort(Comparator.comparingInt(l->l.getIntValue("orderIndex")));
        for (Object obj : es.values()) {
            JSONObject e=(JSONObject)obj;
            if (!Arrays.asList("exclusiveGateway","userTask","startEvent","endEvent").contains(e.get("name"))) continue;
            JSONArray in=new JSONArray(),out=new JSONArray();
            for (JSONObject link : lines) {
                if (e.get("id").equals(link.getJSONObject("from").get("id"))) out.add(attrs(link));
                if (e.get("id").equals(link.getJSONObject("to").get("id"))) in.add(attrs(link));
            }
            JSONObject p=attrs(e);
            if ("exclusiveGateway".equals(e.get("name"))) p.put("defaultSequenceFlow",e.getString("defaultLine"));
            else if (in.equals(p.get("incoming")) && out.equals(p.get("outgoing"))) continue;
            p.put("incoming",in); p.put("outgoing",out); put(e,p);
        }
    }
}
