package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FieldAccess63Test {
    private final Map<String,String> fields = new LinkedHashMap<>();
    FieldAccess63Test() { fields.put("TITLE", "main"); fields.put("AMOUNT", "main"); fields.put("LINES.AMOUNT", "line"); }
    private JSONArray compile(String spec) { return FieldAccess63.compile(fields, JSON.parseObject(spec), false); }
    @Test void qualifiedColumns() {
        JSONArray r=compile("{editable:['lines.amount'],hidden:['TITLE']}");
        assertEquals(3, r.size());
        assertFalse(r.getJSONObject(0).getBooleanValue("isDisplay"));
        assertFalse(r.getJSONObject(1).getBooleanValue("isModify"));
        assertTrue(r.getJSONObject(2).getBooleanValue("isModify"));
        assertEquals("line",r.getJSONObject(2).getString("boDefId"));
        for(Object value:r){ JSONObject row=(JSONObject)value;
            assertEquals(row.get("isDisplay"),row.get("display"));assertEquals(row.get("isModify"),row.get("modify")); }
    }
    @Test void explicitEmptyLocksAll() {
        for(Object row:compile("{editable:[]}")) assertFalse(((JSONObject)row).getBooleanValue("modify"));
    }
    @Test void invalidNamesAndConflicts() {
        for(String spec:new String[]{"{}","{editable:null}","{editable:['TITLE','title']}","{editable:['typo']}",
                "{editable:['AMOUNT'],hidden:['amount']}","{editable:[],unknown:[]}","{editable:[3]}"})
            assertThrows(McpServiceException.class,()->compile(spec));
        assertThrows(McpServiceException.class,()->FieldAccess63.compile(fields,JSON.parseObject("{editable:['TITLE']}"),true));
    }
    @Test void invalidTask() {
        for(String task:new String[]{"{fieldAccess:{editable:[]}}","{formId:'f',fieldPermissions:[],fieldAccess:{editable:[]}}","{branch:{},fieldAccess:{editable:[]}}"})
            assertThrows(McpServiceException.class,()->FormPermissions63.validateTasks(JSON.parseObject("{tasks:["+task+"]}")));
    }
    @Test void gridOperationsNeedMainSwitchWhenFieldsAreWritable() {
        JSONObject task=JSON.parseObject("{formPermissions:{grids:[{boName:'LINES'}]},fieldAccess:{editable:['LINES.AMOUNT']}}");
        JSONObject ops=FormPermissions63.effectivePermissions(task);
        assertEquals(Boolean.FALSE,ops.get("readonly"));
        assertFalse(task.getJSONObject("formPermissions").containsKey("readonly"));
        assertTrue(FormPermissions63.compile("main", java.util.Collections.singletonMap("LINES","item"),ops)
                .getJSONObject(0).getJSONObject("main").getBooleanValue("isFormDataModify"));
        task.getJSONObject("formPermissions").put("readonly",true);
        assertTrue(FormPermissions63.effectivePermissions(task).getBooleanValue("readonly"));
        task.remove("fieldAccess");task.getJSONObject("formPermissions").remove("readonly");
        assertFalse(FormPermissions63.effectivePermissions(task).containsKey("readonly"));
    }
    @Test void distinctEventsCanCoexist() {
        JSONObject task=JSON.parseObject("{executionListeners:[{event:'FORM_GRID_FILTER',clazz:'a.Grid'},{event:'FORM_BEFORE_SAVE',clazz:'a.Save'},{event:'TASK_BEFORE_COMPLETE',clazz:'a.Check'}]}");
        assertEquals(task.getJSONArray("executionListeners"),TaskListeners63.compile(task));
    }
}
