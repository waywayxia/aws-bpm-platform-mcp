package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowControl63Test {
    private static JSONObject input(String fields) {return JSON.parseObject("{tasks:[{title:'first'}],"+fields+"}");}
    @Test void flagsOnlyWhenRequested() {
        JSONObject props=JSON.parseObject("{isCancelTask:true,other:1}");
        FlowControl63.apply(new JSONObject(),props);
        assertTrue(props.getBooleanValue("isCancelTask"));assertFalse(props.containsKey("isCancelProcess"));
        FlowControl63.apply(input("allowTaskUndo:false,allowProcessRevocation:true"),props);
        assertFalse(props.getBooleanValue("isCancelTask"));assertTrue(props.getBooleanValue("isCancelProcess"));assertEquals(1,props.getIntValue("other"));
    }
    @Test void lifecycleListeners() {
        JSONObject props=JSON.parseObject("{executionListeners:[{event:'PROCESS_START',clazz:'test.Start'}]}");
        JSONObject request=input("processListeners:[{event:'PROCESS_AFTER_RESTART',clazz:'test.Restart'}]");
        FlowControl63.apply(request,props);
        assertEquals(2,props.getJSONArray("executionListeners").size());
        assertThrows(McpServiceException.class,()->FlowControl63.apply(request,props));
    }
    @Test void rejectWrongScopeAndShape() {
        for (String text:new String[]{"processListeners:[]","allowTaskUndo:1","allowProcessRevocation:'true'","processListeners:[{event:'TASK_AFTER_UNDO',clazz:'x.Y'}]","processListeners:[{event:'PROCESS_AFTER_COMPLETE',clazz:'a b'}]"})
            assertThrows(McpServiceException.class,()->FlowControl63.apply(input(text),new JSONObject()));
        assertThrows(McpServiceException.class,()->FlowControl63.apply(JSON.parseObject("{allowTaskUndo:true}"),new JSONObject()));
    }
    @Test void terminalActionMustBeNonDefault() {
        JSONObject t=JSON.parseObject("{terminateAction:{}}");
        assertEquals("终止",FlowControl63.menu(t).getJSONObject(1).getString("actionName"));
        assertEquals("TERMINATE_EVENT",FlowControl63.menu(t).getJSONObject(1).getString("actionType"));
        assertFalse(FlowControl63.menu(t).getJSONObject(1).getBooleanValue("isDefault"));
        for (String spec:new String[]{"{terminateAction:{name:'提交'}}","{terminateAction:{},returnAction:{}}","{terminateAction:{},commentModels:[]}","{terminateAction:{},signalWait:{}}"})
            assertThrows(McpServiceException.class,()->FlowControl63.validateMenu(JSON.parseObject(spec)));
    }
    @Test void taskEvents() {
        assertEquals(2,TaskListeners63.compile(JSON.parseObject("{executionListeners:[{event:'TASK_AFTER_UNDO',clazz:'a.B'},{event:'TASK_AFTER_COMPLETE',clazz:'a.C'}]}")).size());
    }
}
