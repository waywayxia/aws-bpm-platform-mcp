package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProcessDescribe63Test {
    private JSONObject model(String kind) {
        String input="{appId:'test',title:'审批',tasks:[{title:'申请',route:{type:'creator'},branch:{type:'"+kind+"',paths:["
                +"{condition:{boName:'BO_X',field:'TOTAL',op:'>=',value:'100'},tasks:[{title:'财务'}]},"
                +"{condition:{boName:'BO_X',field:'TOTAL',op:'>=',value:'200'},tasks:[{title:'法务'}]},"
                +"{default:true,tasks:[{title:'普通'}]}]}},{title:'确认'}]}";
        return ProcessDefineBuilder.build(JSON.parseObject(input),null,"obj_test").define();
    }
    private JSONObject find(JSONObject d,String type) {
        for (Object item:d.getJSONObject("elements").values()) {
            JSONObject e=(JSONObject)item;if (type.equals(e.getString("name"))) return e;
        }
        throw new AssertionError(type);
    }
    private boolean issue(JSONObject result,String code) {
        return result.getJSONArray("issues").stream().anyMatch(v->code.equals(((JSONObject)v).getString("code")));
    }
    @Test void exclusiveFirstMatchAndShadowing() {
        JSONObject d=model("exclusive");String before=d.toJSONString();JSONObject report=ProcessGraph63.describe(d,32);
        assertEquals(before,d.toJSONString());assertFalse(report.toJSONString().contains("\"$ref\""));
        assertTrue(issue(report,"UNSELECTED_FLOW"));assertEquals(2,report.getJSONObject("pathAnalysis").getJSONArray("paths").size());
        assertFalse(report.getJSONObject("pathAnalysis").toJSONString().contains("法务"));
    }
    @Test void inclusiveNeedsBothBranchesAndOneJoin() {
        JSONObject report=ProcessGraph63.describe(model("inclusive"),32), paths=report.getJSONObject("pathAnalysis");
        assertTrue(paths.getBooleanValue("complete"));assertEquals(3,paths.getJSONArray("paths").size());
        JSONObject high=paths.getJSONArray("paths").getJSONObject(0);
        assertEquals("200",high.getJSONObject("ranges").getJSONObject("BO_X.TOTAL").getString("gte"));
        assertTrue(high.getJSONArray("taskTitles").containsAll(Arrays.asList("财务","法务")));
        assertEquals(1,Collections.frequency(high.getJSONArray("taskTitles"),"确认"));
        assertTrue(report.getJSONArray("nodes").stream().anyMatch(v->((JSONObject)v).containsKey("joinId")));
    }
    @Test void capDoesNotHideGraphOrClaimCompleteness() {
        JSONObject d=model("inclusive"), r=ProcessGraph63.describe(d,1),p=r.getJSONObject("pathAnalysis");
        assertFalse(p.getBooleanValue("complete"));assertTrue(p.getBooleanValue("truncated"));assertEquals(1,p.getJSONArray("paths").size());
        assertFalse(issue(r,"UNSELECTED_FLOW"));assertEquals(ProcessGraph63.describe(d,32).getJSONArray("flows"),r.getJSONArray("flows"));
    }
    @Test void cyclicGraphStopsEnumeration() {
        JSONObject d=model("exclusive"),link=find(d,"linker");link.getJSONObject("to").put("id",link.getJSONObject("from").get("id"));
        JSONObject r=ProcessGraph63.describe(d,32);assertTrue(issue(r,"CYCLE"));assertFalse(r.getJSONObject("pathAnalysis").getBooleanValue("complete"));
    }
    @Test void malformedTargetIsReported() {
        JSONObject d=model("exclusive");find(d,"linker").getJSONObject("to").put("id","missing");
        JSONObject r=ProcessGraph63.describe(d,32);assertTrue(issue(r,"DANGLING_FLOW"));assertTrue(r.getJSONObject("pathAnalysis").getJSONArray("paths").isEmpty());
    }
    @Test void missingDefaultAndMismatchedRouteAreVisible() {
        JSONObject d=model("exclusive");find(d,"exclusiveGateway").put("defaultLine","unknown");
        JSONObject task=find(d,"userTask"),p=ProcessReadback.propertiesOf(task);p.put("routeJSONObject",new JSONObject());ApprovalInsertion63.put(task,p);
        JSONObject r=ProcessGraph63.describe(d,32);assertTrue(issue(r,"INVALID_DEFAULT"));assertTrue(issue(r,"ROUTE_MISMATCH"));
    }
    @Test void unsupportedExpressionsAreNeverEvaluated() {
        JSONObject d=model("inclusive");
        for(Object item:d.getJSONObject("elements").values()) {
            JSONObject e=(JSONObject)item;if(!"linker".equals(e.getString("name")))continue;
            JSONObject a=ProcessReadback.propertiesOf(e);JSONArray rules=a.getJSONArray("conditionItem");
            if (!rules.isEmpty()) {rules.getJSONObject(0).put("compareValue","@variable()");a.put("compensateSQL","NEVER_EXPORT");ApprovalInsertion63.put(e,a);}
        }
        JSONObject result=ProcessGraph63.describe(d,32);assertTrue(issue(result,"UNSUPPORTED_CONDITION"));
        assertFalse(result.getJSONObject("pathAnalysis").getBooleanValue("complete"));assertFalse(result.toJSONString().contains("NEVER_EXPORT"));
    }
    @Test void noReturnCleanupOnConditionalTaskIsFlagged() {
        JSONObject d=model("exclusive");String startTask="";
        for(Object v:d.getJSONObject("elements").values())if("申请".equals(((JSONObject)v).get("title")) && "userTask".equals(((JSONObject)v).get("name"))) startTask=((JSONObject)v).getString("id");
        for(Object item:d.getJSONObject("elements").values()) {
            JSONObject task=(JSONObject)item;
            if (!"userTask".equals(task.get("name")) || !"财务".equals(task.get("title"))) continue;
            JSONObject p=ProcessReadback.propertiesOf(task),menu=ProcessDefineBuilder.comment("退回申请","JUMP_TO_SPECIFY_USERTASK",false);
            menu.put("targetDefId","%"+startTask);p.getJSONArray("commentModels").add(menu);ApprovalInsertion63.put(task,p);
        }
        assertTrue(issue(ProcessGraph63.describe(d,32),"RETURN_FLOW_NOT_CLEARED"));
    }
}
