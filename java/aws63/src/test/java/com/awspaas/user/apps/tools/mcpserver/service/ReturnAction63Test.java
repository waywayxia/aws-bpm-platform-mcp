package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReturnAction63Test {
    private JSONObject menu(String spec) {
        JSONObject input=JSON.parseObject("{tasks:[{title:'登记'},{title:'审核'},{title:'复核',returnAction:"+spec+"}]}");
        ReturnAction63.validate(input);
        JSONArray tasks=input.getJSONArray("tasks");
        Map<Integer,String> ids=new LinkedHashMap<>(); ids.put(0,"obj_A");ids.put(1,"obj_B");
        JSONObject task=tasks.getJSONObject(2);
        JSONArray menus=ReturnAction63.bind(task,tasks,2,ids).getJSONArray("commentModels");
        assertFalse(task.containsKey("commentModels"));assertEquals(2,menus.size());
        assertTrue(menus.getJSONObject(0).getBooleanValue("isDefault"));
        assertFalse(menus.getJSONObject(1).getBooleanValue("isDefault"));
        return menus.getJSONObject(1);
    }
    @Test void previous() {
        JSONObject a=menu("{}");assertEquals("退回",a.getString("actionName"));
        assertEquals("BACK_TO_PRE_USERTASK",a.getString("actionType"));assertEquals("",a.getString("targetDefId"));
    }
    @Test void specified() {
        JSONObject a=menu("{target:'审核',name:'补正'}");assertEquals("补正",a.getString("actionName"));
        assertEquals("JUMP_TO_SPECIFY_USERTASK",a.getString("actionType"));assertEquals("%obj_B",a.getString("targetDefId"));
    }
    @Test void resume() {
        JSONObject a=menu("{target:'登记',resume:true}");assertEquals("JUMP_TO_USERTASK",a.getString("actionType"));
        assertEquals("obj_A",a.getString("targetDefId"));
    }
    @Test void invalidSpec() {
        for (String value:new String[]{"[]","{name:'提交'}","{name:'同意'}","{name:'退%回'}","{target:'复核'}","{target:'未知'}","{resume:true}","{target:'登记',resume:1}","{bad:true}"})
            assertThrows(McpServiceException.class,()->menu(value));
    }
    @Test void invalidContext() {
        for(String json:new String[]{"{returnAction:{}}","{tasks:[{title:'A',returnAction:{}}]}","{tasks:[{title:'A'},{title:'B',returnAction:{target:'C'}},{title:'C'}]}","{tasks:[{title:'A'},{title:'A'},{title:'B',returnAction:{target:'A'}}]}","{tasks:[{title:'A'},{title:'B',commentModels:[],returnAction:{}}]}","{tasks:[{title:'A',sign:'parallel'},{title:'B',returnAction:{}}]}","{tasks:[{branch:{paths:[{tasks:[{returnAction:{}}]}]}}]}"})
            assertThrows(McpServiceException.class,()->ModelPlanService.validateProcessTasks(null,ModelPlanService.normalizeDesired(JSON.parseObject(json))),json);
    }
}
