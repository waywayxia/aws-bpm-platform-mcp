package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DwMaintenance7Test {
    @Test void defaultRemainsReadOnly(){
        var desired=new JSONObject();
        DwModelService.maintenanceOptions(Map.of(),false,desired);
        assertTrue(desired.isEmpty());
        DwModelService.maintenanceOptions(Map.of("maintenance",true),false,desired);
        assertFalse(desired.getBooleanValue("allowDelete"));
    }
    @Test void rejectUnscopedWriteOptions(){
        assertThrows(McpServiceException.class,()->DwModelService.maintenanceOptions(Map.of("allowDelete",true),false,new JSONObject()));
        assertThrows(McpServiceException.class,()->DwModelService.maintenanceOptions(Map.of("maintenance",true),true,new JSONObject()));
        for(String key:List.of("requiredValueField","instanceIds"))assertThrows(McpServiceException.class,
            ()->DwModelService.maintenanceOptions(Map.of("maintenance",true,key,"X"),false,new JSONObject()));
    }
    @Test void onlyExplicitButtons(){
        for(boolean delete:List.of(false,true)){
            var view=Dw7DesignService.template("dw7-view-template.json");
            Dw7DesignService.assignIds(view);Dw7DesignService.maintenance(view,delete);
            var buttons=view.getJSONObject("toolbar").getJSONArray("button");
            var keys=new HashSet<String>();var ids=new HashSet<String>();
            for(Object entry:buttons){var b=(JSONObject)entry;keys.add(b.getString("refbuttonid"));assertTrue(ids.add(b.getString("id")));}
            assertEquals(delete?Set.of("refresh","new","delete"):Set.of("refresh","new"),keys);
            var grid=view.getJSONObject("datagrid");
            assertEquals(delete,grid.getBooleanValue("showCheckBox"));assertFalse(grid.getBooleanValue("ismultiple"));
        }
    }
}
