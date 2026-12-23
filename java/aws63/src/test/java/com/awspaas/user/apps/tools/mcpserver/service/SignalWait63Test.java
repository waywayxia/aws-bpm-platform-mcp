package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import com.actionsoft.bpms.bo.engine.BO;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SignalWait63Test {
    static JSONObject spec() {
        return JSON.parseObject("{appId:'test',title:'计划',tasks:[{title:'发起'},{title:'等预算',signalWait:{name:'BUDGET_OK'}},{title:'汇总'}]}");
    }
    @Test void nativeSignalAndNoUserProperties() {
        for(String layout:Arrays.asList("horizontal","vertical")) {
            JSONObject minimal=spec();minimal.put("layout",layout);
            JSONObject d=ProcessDefineBuilder.build(minimal,null,"obj_test").define();
            JSONArray defs=JSON.parseObject(d.getString("processProperties")).getJSONArray("signals");
            assertEquals(1,defs.size());assertEquals("BUDGET_OK",defs.getJSONObject(0).getString("name"));
            int count=0;
            for(Object obj:d.getJSONObject("elements").values()) {
                JSONObject el=(JSONObject)obj;if(!SignalWait63.SHAPE.equals(el.getString("name")))continue;
                count++;JSONObject p=ProcessReadback.propertiesOf(el);
                assertEquals("intermediateCatchEvent",p.getString("processElemenetType"));
                assertFalse(p.containsKey("formSets"));assertFalse(p.containsKey("routeTxt"));
                assertEquals(1,p.getJSONArray("incoming").size());assertEquals(1,p.getJSONArray("outgoing").size());
                JSONObject ext=p.getJSONArray("eventDefinitions").getJSONObject(0).getJSONObject("extension");
                assertEquals("processInstId",ext.getString("range"));assertEquals("BUDGET_OK",ext.getString("name"));
                assertEquals(40,el.getJSONObject("props").getIntValue("w"));assertTrue(el.getJSONArray("path").size()>1);
            }
            assertEquals(1,count);
        }
    }
    @Test void rejectBroadcastAndMisplacedWait() {
        for(String value:new String[]{"{signalWait:{name:'X'}}","{tasks:[{title:'w',signalWait:{name:'X'}},{title:'x'}]}",
            "{tasks:[{title:'x'},{title:'w',signalWait:{name:'X'}}]}"})
            assertThrows(McpServiceException.class,()->SignalWait63.validate(JSON.parseObject(value)));
        for(String value:new String[]{"{route:{type:'creator'}}","{formId:'f'}","{signalWait:{name:'X',range:''}}","{signalWait:{name:' '}}","{signalWait:{name:'@name'}}","{branch:{}}","{executionListeners:[]}"}) {
            JSONObject d=spec();d.getJSONArray("tasks").getJSONObject(1).putAll(JSON.parseObject(value));
            assertThrows(McpServiceException.class,()->SignalWait63.validate(d));
        }
    }
}
