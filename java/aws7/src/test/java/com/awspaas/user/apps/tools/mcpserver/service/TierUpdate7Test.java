package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TierUpdate7Test {
    private static JSONObject request(String rows) {
        return JSON.parseObject("{updateApprovalTiers:["+rows+"]}");
    }
    @Test void typedPartialUpdatesOnly() {
        for (String input:new String[]{"", "{taskId:'x'}", "{taskId:'x',uid:'a b'}", "{taskId:'x',minAmount:20}",
                "{taskId:'x',returnToStart:false}","{taskId:'x',uid:'a'},{taskId:'x',uid:'b'}", "{taskId:'x',target:'a'}"})
            assertThrows(McpServiceException.class,()->TierUpdate7.changes(request(input)));
        assertEquals(1,TierUpdate7.changes(request("{taskId:'a',uid:'operator'}")).size());
    }
    private static final String FIXED="com.actionsoft.bpms.commons.performer.impl.user.FixUsers";
    private final Map<String,String> ids=new HashMap<>();
    private JSONObject graph() {
        JSONObject input=JSON.parseObject("{appId:'test',title:'申请',tasks:[{title:'申请'},{title:'财务'},{title:'合规'},{title:'总经理'},{title:'复核'}]}");
        JSONObject graph=ProcessDefineBuilder.build(input,null,"obj_test").define();
        graph.put("processProperties","{versionStatus:0}");
        for (Object v:graph.getJSONObject("elements").values()) {
            JSONObject e=(JSONObject)v;
            if (!"userTask".equals(e.get("name"))) continue;
            ids.put(e.getString("title"),e.getString("id"));
            JSONObject a=ApprovalInsertion7.attrs(e);
            if ("申请".equals(e.get("title"))) a.put("routeClazzName","com.actionsoft.bpms.commons.performer.impl.user.ProcessCreater");
            else {
                a.put("routeClazzName",FIXED);
                for (String key:Arrays.asList("routeTxt","routeJSONObject")) {
                    JSONObject route=new JSONObject();route.put("uids","old");route.put("routeType",FIXED);a.put(key,route);
                }
            }
            JSONArray menus=new JSONArray();menus.add(ProcessDefineBuilder.comment("提交","",true));a.put("commentModels",menus);
            ApprovalInsertion7.put(e,a);
        }
        JSONArray tiers=JSON.parseArray("[{title:'合规',minAmount:'10'},{title:'总经理',minAmount:'50'}]");
        for(Object v:tiers){JSONObject t=(JSONObject)v;t.put("taskId",ids.get(t.getString("title")));t.put("afterTaskId",ids.get("财务"));}
        AmountTiers7.surround(graph,"obj_test",JSON.parseObject("{field:'AMOUNT',fieldTitle:'申请金额',boName:'BO_X'}"),tiers);
        return graph;
    }
    private JSONObject patch(JSONObject graph,String name,String delta) {
        JSONObject preview=new JSONObject();
        new TierUpdate7(graph).patch(TierUpdate7.changes(request("{taskId:'"+ids.get(name)+"',"+delta+"}")),preview);
        return preview;
    }
    @Test void preserveIdsAndMenus() {
        JSONObject g=graph(), es=g.getJSONObject("elements"), node=es.getJSONObject(ids.get("合规"));
        Set<String> keys=new HashSet<>(es.keySet());
        String submit=ApprovalInsertion7.attrs(node).getJSONArray("commentModels").getJSONObject(0).getString("id");
        JSONObject preview=patch(g,"合规","minAmount:'20',uid:'new'");
        assertEquals(keys,es.keySet()); assertEquals("50",preview.getJSONArray("tiers").getJSONObject(1).get("minAmount"));
        JSONObject a=ApprovalInsertion7.attrs(node);
        for (String key:Arrays.asList("routeTxt","routeJSONObject")) assertEquals("new",a.getJSONObject(key).get("uids"));
        JSONArray menu=a.getJSONArray("commentModels");assertEquals(submit,menu.getJSONObject(0).get("id"));
        JSONObject change=preview.getJSONArray("changes").getJSONObject(0);
        String line=change.getString("linkId"), split=es.getJSONObject(line).getJSONObject("from").getString("id");
        assertEquals(1,menu.size());
        assertEquals("new",a.getString("performerOwner"));
        assertEquals("20",ApprovalInsertion7.attrs(es.getJSONObject(line)).getJSONArray("conditionItem").getJSONObject(0).getString("compareValue"));
    }
    @Test void protectUnchangedNeighbourAndRejectOrdinaryTask() {
        JSONObject g=graph();
        assertThrows(McpServiceException.class,()->patch(g,"财务","uid:'new'"));
        assertThrows(McpServiceException.class,()->patch(g,"合规","minAmount:'10'"));
        assertThrows(McpServiceException.class,()->patch(g,"合规","minAmount:'50'"));
    }
    @Test void rejectNonDraftAndMismatchedDefault() {
        JSONObject g=graph();g.put("processProperties","{versionStatus:1}");
        assertThrows(McpServiceException.class,()->patch(g,"合规","minAmount:'20'"));
        g.put("processProperties","{versionStatus:0}");
        for(Object v:g.getJSONObject("elements").values()) if("exclusiveGateway".equals(((JSONObject)v).get("name"))) ((JSONObject)v).put("defaultLine","other");
        assertThrows(McpServiceException.class,()->patch(g,"合规","minAmount:'20'"));
    }
}
