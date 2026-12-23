package com.awspaas.user.apps.tools.mcpserver.service;

import java.math.BigDecimal;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.Locale;

/** Separate a fixed parallel race from an unassigned role task. */
final class MultiApproval63 {
    private MultiApproval63() {}
    static boolean role(JSONObject route) {
        return route!=null && "claimRole".equals(route.getString("type"));
    }
    static void validate(JSONObject task, boolean lookup) {
        JSONObject route=task.getJSONObject("route");
        String sign=ModelPlanService.text(task.get("sign")).toLowerCase(Locale.ROOT);
        boolean parallel=Arrays.asList("parallel","并签","会签").contains(sign);
        if (!parallel && !Arrays.asList("","-1","sequential","串签").contains(sign)) throw invalid("未知审批方式，请用 parallel 或 sequential");
        if (task.containsKey("loopCardinality")) {
            Object value=task.get("loopCardinality");
            try {
                int n=new BigDecimal(String.valueOf(value)).intValueExact();
                if (!(value instanceof Number) || (n!=-1 && n<1)) throw invalid("参与人数上限须为 -1 或正整数");
            } catch (ArithmeticException | NumberFormatException e) {throw invalid("参与人数上限须为 -1 或正整数");}
        }
        if (task.containsKey("completionCondition")) {
            Object value=task.get("completionCondition");
            if (!(value instanceof Number)) throw invalid("完成率须为数值");
            double rate=((Number)value).doubleValue();
            if (!Double.isFinite(rate) || rate<=0 || rate>1 || (!parallel && rate!=1)) throw invalid("比例必须在 (0,1] 范围内，只有并签支持小于 1 的完成率");
        }
        if (task.containsKey("firstReceive") && !(task.get("firstReceive") instanceof Boolean)) throw invalid("firstReceive 必须是布尔值");
        if (task.getBooleanValue("firstReceive") || task.containsKey("parallelReturn")) {
            JSONObject opts=task.getJSONObject("collaboration");
            if (route==null || !(route.get("users") instanceof JSONArray) || route.getJSONArray("users").size()<2
                    || (opts!=null && opts.getBooleanValue("manageParticipants")) || task.getIntValue("loopCardinality")==1)
                throw invalid("抢先接收或并签退回至少需要两人，不能同时增减办理人");
        }
        if (task.getBooleanValue("firstReceive")) {
            if (!parallel || route==null || !"fixedUsers".equals(route.getString("type"))
                    || !(route.get("users") instanceof JSONArray) || route.getJSONArray("users").size()<2
                    || (task.containsKey("completionCondition") && task.getDoubleValue("completionCondition")!=1)
                    || task.containsKey("returnAction") || task.containsKey("branch") || task.containsKey("signalWait"))
                throw invalid("个人抢先接收需要两个以上固定并签人，不能混合比例、退回或网关");
        }
        if (task.containsKey("parallelReturn")) {
            if (!parallel || route==null || !"fixedUsers".equals(route.getString("type"))
                    || task.containsKey("commentModels") || task.containsKey("returnAction") || task.containsKey("terminateAction")
                    || task.containsKey("branch") || task.containsKey("signalWait") || task.getBooleanValue("firstReceive")
                    || (task.containsKey("completionCondition") && task.getDoubleValue("completionCondition")!=1)
                    || !"start".equals(task.get("parallelReturn")))
                throw invalid("parallelReturn=start 仅用于全员固定并签，不能叠加其他菜单或抢先接收");
        }
        if (route!=null && ModelPlanService.text(route.get("type")).toLowerCase(Locale.ROOT).startsWith("claim") && !role(route))
            throw invalid("共享任务快捷路由仅支持 claimRole，部门及团队请先确认环境与原生认领效果");
        if (!role(route)) return;
        String id=ModelPlanService.text(route.get("roleId"));
        if (!(route.get("roleId") instanceof String) || !id.matches("[a-zA-Z0-9_-]{1,128}") || route.size()!=2
                || !sign.isEmpty() || task.containsKey("loopCardinality") || task.containsKey("completionCondition")
                || task.containsKey("signalWait") || task.containsKey("branch"))
            throw invalid("角色认领使用独立单任务及静态 roleId，不能混用多实例参数");
        if (lookup) {
            if (SDK.getORGAPI().getRoleById(id)==null) throw invalid("认领角色不存在");
        }
    }
    static void validateScope(JSONObject input) {
        JSONArray tasks=input.getJSONArray("tasks");
        if(tasks==null) return;
        boolean any=false, complex=false;
        for (int i=0;i<tasks.size();i++) {
            JSONObject task=tasks.getJSONObject(i);
            if (task==null) continue;
            if (task.containsKey("parallelReturn")) {
                if(i==0) throw invalid("起草节点不能并签退回起草");
                any=true;
            }
            complex|=task.containsKey("signalWait") || task.containsKey("branch");
            JSONObject branch=task.getJSONObject("branch");
            if (branch!=null && branch.getJSONArray("paths")!=null) for(Object path:branch.getJSONArray("paths")) {
                if(!(path instanceof JSONObject))continue;
                JSONArray nested=((JSONObject)path).getJSONArray("tasks");
                if(nested!=null) for(Object sub:nested) if(sub instanceof JSONObject && ((JSONObject)sub).containsKey("parallelReturn"))
                    throw invalid("分支任务不支持并签退回快捷方式");
            }
        }
        if (any) {
            JSONObject start=tasks.getJSONObject(0);
            JSONObject route=start.getJSONObject("route");
            if (!Arrays.asList("","-1").contains(ModelPlanService.text(start.get("sign"))) || role(route)
                    || (route!=null && route.get("users") instanceof JSONArray && route.getJSONArray("users").size()>1))
                throw invalid("并签退回的起草节点须为单人任务");
        }
        if(any && complex) throw invalid("有网关或等待节点的模型需单独确认退回范围");
    }
    static JSONArray menu() {
        JSONArray menus=new JSONArray();menus.add(ProcessDefineBuilder.comment("提交","",true));
        JSONObject back=ProcessDefineBuilder.comment("退回申请","JUMP_TO_USERSTART",false);
        back.put("validateForm",false);back.put("isValidateForm",false);menus.add(back);return menus;
    }
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_MULTI_APPROVAL",message);}
}
