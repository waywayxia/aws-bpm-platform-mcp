package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AmountTiers63Test {
    private JSONObject request() {
        return JSON.parseObject("{insertApproval:{afterTaskId:'b',amountField:'AMOUNT',tiers:["
                +"{title:'合规复核',uid:'d',minAmount:'100000'},{title:'总经理审批',uid:'e',minAmount:'500000'}]}}");
    }
    @Test void fixedApprovalIsUnaffected() {
        JSONObject simple=JSON.parseObject("{insertApproval:{afterTaskId:'b',title:'审批',uid:'d'}}");
        assertFalse(AmountTiers63.configured(simple)); ApprovalInsertion63.spec(simple);
        assertTrue(AmountTiers63.configured(request()));
        assertEquals(2,AmountTiers63.steps(request()).size());
    }
    @Test void rejectAmbiguousPrecisionAndOrder() {
        for (Object bad : new Object[]{null, 500000, "1e6", "500000.001", "0", "-1", "100000.00", "90000", "0500000"}) {
            JSONObject r=request(); r.getJSONObject("insertApproval").getJSONArray("tiers").getJSONObject(1).put("minAmount",bad);
            assertThrows(McpServiceException.class,()->AmountTiers63.steps(r));
        }
    }
    @Test void rejectMixedDuplicateAndMissingInputs() {
        for (String key : Arrays.asList("uid","title","afterTaskId","amountField","tiers")) {
            JSONObject r=request(), s=r.getJSONObject("insertApproval");
            if (s.containsKey(key)) s.remove(key); else s.put(key,"extra");
            assertThrows(McpServiceException.class,()->AmountTiers63.steps(r));
        }
        JSONObject r=request(); JSONArray rows=r.getJSONObject("insertApproval").getJSONArray("tiers");
        rows.getJSONObject(1).put("title","合规复核");
        assertThrows(McpServiceException.class,()->AmountTiers63.steps(r));
        rows.clear(); assertThrows(McpServiceException.class,()->AmountTiers63.steps(r));
    }
    @Test void twoIndependentDiamondsPreserveAllOldIds() {
        JSONObject input=JSON.parseObject("{appId:'test',title:'申请',tasks:[{title:'填报'},{title:'财务'},{title:'合规复核'},{title:'总经理审批'},{title:'复核'}]}");
        JSONObject d=ProcessDefineBuilder.build(input,null,"obj_test").define(),es=d.getJSONObject("elements");
        Set<String> old=new HashSet<>(es.keySet()); Map<String,String> ids=new HashMap<>();
        for (Object value : es.values()) {
            JSONObject e=(JSONObject)value;
            if ("userTask".equals(e.getString("name"))) ids.put(e.getString("title"),e.getString("id"));
        }
        JSONArray tiers=request().getJSONObject("insertApproval").getJSONArray("tiers");
        for (Object value : tiers) {
            JSONObject tier=(JSONObject)value; tier.put("taskId",ids.get(tier.getString("title"))); tier.put("afterTaskId",ids.get("财务"));
        }
        AmountTiers63.surround(d,"obj_test",JSON.parseObject("{field:'AMOUNT',fieldTitle:'申请金额',boName:'BO_X'}"),tiers);
        assertTrue(es.keySet().containsAll(old)); assertEquals(old.size()+10,es.size());
        for (Object value : tiers) {
            JSONObject t=(JSONObject)value, split=es.getJSONObject(t.getString("splitId")), merge=es.getJSONObject(t.getString("mergeId"));
            JSONObject p=ApprovalInsertion63.attrs(split); assertEquals(2,p.getJSONArray("outgoing").size());
            assertEquals(2,ApprovalInsertion63.attrs(merge).getJSONArray("incoming").size());
            assertEquals(split.get("defaultLine"),p.get("defaultSequenceFlow"));
            assertEquals(merge.get("id"),es.getJSONObject(split.getString("defaultLine")).getJSONObject("to").get("id"));
            JSONObject condition=p.getJSONArray("outgoing").getJSONObject(0).getJSONArray("conditionItem").getJSONObject(0);
            assertEquals(">=",condition.get("compareType")); assertEquals(t.get("minAmount"),condition.get("compareValue"));
        }
    }
}
