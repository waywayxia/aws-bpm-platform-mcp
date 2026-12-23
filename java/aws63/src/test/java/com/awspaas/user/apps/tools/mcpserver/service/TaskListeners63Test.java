package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskListeners63Test {
    private static final String ENTRY = "{event:'TASK_BEFORE_COMPLETE',clazz:'com.example.FormCheck'}";
    @Test void omitted() { assertTrue(TaskListeners63.compile(new JSONObject()).isEmpty()); }
    @Test void keepsBinding() {
        JSONObject task = JSON.parseObject("{executionListeners:["+ENTRY+"]}");
        assertEquals(task.getJSONArray("executionListeners"),TaskListeners63.compile(task));
    }
    @Test void badBindings() {
        for (String value : new String[]{"null", "{}", "[null]", "["+ENTRY+","+ENTRY+"]", "[{event:'PROCESS_STARTED',clazz:'a.B'}]",
                "[{event:'TASK_BEFORE_COMPLETE',clazz:'X'}]", "[{event:'TASK_BEFORE_COMPLETE',clazz:'a.B',extra:1}]"}) {
            assertThrows(McpServiceException.class, () -> TaskListeners63.compile(JSON.parseObject("{executionListeners:"+value+"}")));
        }
    }
    @Test void differentClassesCannotDuplicateAnEvent() {
        JSONObject task = JSON.parseObject("{executionListeners:["+ENTRY+","+ENTRY.replace("FormCheck","OtherCheck")+"]}");
        assertThrows(McpServiceException.class, () -> TaskListeners63.compile(task));
    }
    @Test void normalizedMapsStillValidateListenersAndPermissions() {
        for (String task : new String[]{"{executionListeners:[{event:'TASK_BEFORE_COMPLETE',clazz:'Bad Class'}]}",
                "{listeners:[]}", "{formPermissions:{readonly:true}}"}) {
            Object input = ModelPlanService.normalizeDesired(JSON.parseObject("{tasks:["+task+"]}"));
            assertThrows(McpServiceException.class, () -> ModelPlanService.validateProcessTasks(null,input));
        }
        ModelPlanService.validateProcessTasks(null,ModelPlanService.normalizeDesired(JSON.parseObject("{tasks:[{title:'normal'}]}")));
    }
    @Test void nestedAndMisplaced() {
        for (String json : new String[]{"{executionListeners:[]}", "{tasks:[{listeners:[]}]}", "{tasks:[{branch:{paths:[{tasks:[{executionListeners:[{}]}]}]}}]}",
                "{tasks:[{branch:{},executionListeners:[]}]}"}) {
            assertThrows(McpServiceException.class, () -> TaskListeners63.validate(null, JSON.parseObject(json)));
        }
    }
}
