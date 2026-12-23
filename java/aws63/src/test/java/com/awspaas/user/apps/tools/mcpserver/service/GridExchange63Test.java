package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GridExchange63Test {
    private JSONArray compile(String perms, JSONArray actions) {
        return FormPermissions63.compile("main",Collections.singletonMap("BO_LINE","line-id"),JSON.parseObject(perms),actions);
    }
    @Test void explicitActionsAreSeparateFromPermissions() {
        JSONArray actions=new JSONArray();
        JSONObject grid=compile("{grids:[{boName:'bo_line',add:true,copy:true,importExcel:true,exportExcel:true}]}",actions)
                .getJSONObject(0).getJSONObject("line-id");
        assertTrue(grid.getBooleanValue("isFormDataAdd"));
        assertFalse(grid.containsKey("copy"));
        assertEquals(3,actions.size());
        assertEquals("Record",actions.getJSONObject(0).getString("exchangeType"));
        assertEquals("Copy",actions.getJSONObject(0).getString("actionType"));
        assertEquals("Import",actions.getJSONObject(1).getString("actionType"));
        assertEquals("Export",actions.getJSONObject(2).getString("actionType"));
        for(Object value:actions) assertEquals("line-id",((JSONObject)value).getString("sourceId"));
    }
    @Test void legacyAndReadonlyDefaultToNoActions() {
        JSONArray actions=new JSONArray();
        compile("{grids:[{boName:'BO_LINE',add:true,reference:true}]}",actions);
        compile("{readonly:true}",actions);
        assertTrue(actions.isEmpty());
    }
    @Test void rejectConflicts() {
        for(String value:new String[]{"{readonly:true,grids:[{boName:'BO_LINE',exportExcel:true}]}","{grids:[{boName:'BO_LINE',copy:true}]}","{grids:[{boName:'BO_LINE',importExcel:true}]}","{grids:[{boName:'BO_LINE',copy:'true',add:true}]}"})
            assertThrows(McpServiceException.class,()->compile(value,new JSONArray()));
    }
}
