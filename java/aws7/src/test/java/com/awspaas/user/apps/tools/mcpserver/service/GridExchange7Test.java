package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GridExchange7Test {
    private JSONArray compile(String options,boolean readonly){
        JSONObject form=ProcessFormPermissionSupportTest.fc();
        form.getJSONArray("grids").getJSONObject(0).put("gridSetting",JSON.parseObject("{componentId:'AWSUI.AjaxTable'}"));
        JSONArray actions=new JSONArray();
        ProcessFormPermissionSupport.compile("f",form,JSON.parseObject("{readonly:"+readonly+",grids:[{boName:'BO_EU_ITEM',"+options+"}]}"),actions);
        return actions;
    }
    @Test void scopeActionsToTheGridItem(){
        assertTrue(compile("add:true",false).isEmpty());
        var actions=compile("add:true,copy:true,importExcel:true,exportExcel:true",false);
        assertEquals(3,actions.size());
        for(int i=0;i<3;i++){
            var a=actions.getJSONObject(i);
            assertEquals("grid-id",a.getString("sourceId"));
            assertEquals(i==0?"Record":"Excel",a.getString("exchangeType"));
            assertEquals(new String[]{"Copy","Import","Export"}[i],a.getString("actionType"));
        }
    }
    @Test void rejectConflicts(){
        for(String option:new String[]{"copy:true","add:false,importExcel:true","exportExcel:'true'"})
            assertThrows(McpServiceException.class,()->compile(option,false));
        assertThrows(McpServiceException.class,()->compile("exportExcel:true",true));
    }
}
