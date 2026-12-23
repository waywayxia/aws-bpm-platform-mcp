package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConditionalBranch63Test {
    private static JSONObject spec() {
        return JSON.parseObject("{appId:'test',title:'申请',tasks:[{title:'填报',branch:{type:'inclusive',paths:["
                +"{condition:{scope:'BO_DATA',boName:'BO_MAIN',field:'TOTAL',value:'100',op:'>='},tasks:["
                +"{title:'核价',menuActions:['转财务','转法务'],branch:{type:'exclusive',paths:["
                +"{condition:{scope:'USER_COMMENT',field:'转财务'},tasks:[{title:'财务'}]},"
                +"{default:true,tasks:[{title:'法务'}]}]}},{title:'复核'}]},"
                +"{default:true,tasks:[{title:'普通'}]}]}},{title:'确认'}]}");
    }
    private static JSONObject node(JSONObject input) {
        return input.getJSONArray("tasks").getJSONObject(0).getJSONObject("branch").getJSONArray("paths").getJSONObject(0).getJSONArray("tasks").getJSONObject(0);
    }
    private static JSONObject firstPath(JSONObject task) {return task.getJSONObject("branch").getJSONArray("paths").getJSONObject(0);}
    @Test void menuReferencesAreLocalAndRegenerated() {
        JSONObject spec=spec();String original=spec.toJSONString();Set<String> ids=new HashSet<>();
        for(int n=0;n<2;n++) {
            JSONObject elements=ProcessDefineBuilder.build(spec,null,"obj_case").define().getJSONObject("elements");
            String id=null;JSONObject rule=null;
            for (Object el:elements.values()) {
                JSONObject e=(JSONObject)el;
                if ("核价".equals(e.get("title"))) id=ProcessReadback.propertiesOf(e).getJSONArray("commentModels").getJSONObject(0).getString("id");
                if (!"linker".equals(e.get("name"))) continue;
                for(Object c:ProcessReadback.propertiesOf(e).getJSONArray("conditionItem"))
                    if ("USER_COMMENT".equals(((JSONObject)c).get("contextScope"))) rule=(JSONObject)c;
            }
            assertNotNull(id);assertNotNull(rule);assertTrue(ids.add(id));assertEquals(id,rule.getString("itemName"));
            assertEquals(id,rule.getString("resourceSet"));assertEquals("转财务",rule.getString("compareValue"));
            assertEquals("select",rule.getString("compareType"));assertEquals(original,spec.toJSONString());
        }
    }
    @Test void nestedMergeRejoinsItsOwnChain() {
        for(String layout:Arrays.asList("horizontal","vertical")) {
            JSONObject input=spec();input.put("layout",layout);
            JSONObject e=ProcessDefineBuilder.build(input,null,"obj_case").define().getJSONObject("elements");
            int defaultCount=0, gatewayCount=0;
            for(String key:e.keySet()) {
                JSONObject node=e.getJSONObject(key);
                if (!node.getString("name").endsWith("Gateway")) continue;
                gatewayCount++;
                JSONObject props=ProcessReadback.propertiesOf(node);
                assertEquals(node.getString("defaultLine"),props.getString("defaultSequenceFlow"));
                if (!node.getString("defaultLine").isEmpty()) {
                    defaultCount++;
                    assertEquals(key,e.getJSONObject(node.getString("defaultLine")).getJSONObject("from").getString("id"));
                }
                if (props.getJSONArray("incoming").size()==2) {
                    String edge=props.getJSONArray("outgoing").getJSONObject(0).getString("id");
                    JSONObject next=e.getJSONObject(e.getJSONObject(edge).getJSONObject("to").getString("id"));
                    if ("inclusiveGateway".equals(node.getString("name"))) {
                        assertEquals(edge,node.getString("defaultLine"));assertEquals("确认",next.getString("title"));
                    } else assertEquals("复核",next.getString("title"));
                }
            }
            assertEquals(3,defaultCount);assertEquals(4,gatewayCount);
        }
    }
    @Test void rejectAmbiguousMenusAndDefaults() {
        for(String value:new String[]{"{menuActions:['转财务','转财务']}","{menuActions:['未匹配']}","{commentModels:[]}","{menuActions:[]}"}) {
            JSONObject input=spec();node(input).putAll(JSON.parseObject(value));
            assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
        }
        JSONObject input=spec();firstPath(node(input)).put("default",true);
        assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
    }
    @Test void rejectUnboundConditionAndThirdLevel() {
        JSONObject input=spec();firstPath(node(input)).getJSONObject("condition").put("value","转法务");
        assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
        JSONObject deep=spec();firstPath(node(deep)).getJSONArray("tasks").getJSONObject(0).put("branch",node(spec()).get("branch"));
        assertThrows(McpServiceException.class,()->ParallelBranch63.validate(deep));
        JSONObject missing=spec();firstPath(missing.getJSONArray("tasks").getJSONObject(0)).getJSONObject("condition").remove("boName");
        assertThrows(McpServiceException.class,()->ParallelBranch63.validate(missing));
    }
}
