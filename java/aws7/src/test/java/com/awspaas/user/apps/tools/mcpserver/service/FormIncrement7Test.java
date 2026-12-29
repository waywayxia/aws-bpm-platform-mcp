package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FormIncrement7Test {
    private static JSONObject build(String patch) {
        JSONObject spec=JSON.parseObject(patch);
        spec.put("boDefId","lines");spec.put("boDefName","BO_CHILD");
        spec.put("_existingGrid",JSON.parseObject("""
            {id:'grid-1',gridSetting:{height:220},columnModel:[
            {id:'col-1',fieldName:'NOTE',label:'原备注',fieldType:'TEXT',fieldLength:'120',
             componentId:'AWSUI.TextArea',componentSetting:{hint:'keep'},readonly:true},
            {id:'col-2',fieldName:'OWNER',label:'负责人',componentId:'AWSUI.AddressUser',
             componentSetting:{choiceType:'single'}}]}
            """));
        JSONArray grids=new JSONArray();grids.add(spec);
        JSONObject input=JSON.parseObject("{title:'演练',boName:'BO_SAMPLE',fields:[{name:'TITLE'}]}");
        return FormDefineBuilder.buildMany("test","test","f",input,null,null,grids,null,null)
                .define().getJSONObject("formConfig").getJSONArray("grids").getJSONObject(0);
    }
    @Test void optionsOnlyKeepColumns() {
        JSONObject grid=build("{gridSetting:{freezeCols:1}}");
        assertEquals(2,grid.getJSONArray("columnModel").size());
        assertEquals("grid-1",grid.getString("id"));
        assertEquals(220,grid.getJSONObject("gridSetting").getIntValue("height"));
        assertEquals(1,grid.getJSONObject("gridSetting").getIntValue("freezeCols"));
        assertThrows(McpServiceException.class,()->build("{fields:[]}"));
    }
    @Test void keepControlsAndSettings() {
        JSONArray columns=build("{fields:[{name:'NOTE',required:true},{name:'OWNER'}]}").getJSONArray("columnModel");
        JSONObject owner=columns.getJSONObject(1);
        assertEquals("AWSUI.AddressUser",owner.getString("componentId"));
        assertEquals("single",owner.getJSONObject("componentSetting").getString("choiceType"));
        JSONObject note=columns.getJSONObject(0);
        assertTrue(note.getBooleanValue("required") && note.getBooleanValue("readonly"));
        assertEquals("原备注",note.getString("label"));
        assertEquals("120",note.getString("fieldLength"));
        assertThrows(McpServiceException.class,()->build("{fields:[{name:'OWNER',component:'Text'}]}"));
    }
    @Test void staleDependenciesAndNewFields() {
        JSONObject plan=JSON.parseObject("{formBoChecksums:{main:'a',line:'b'}}");
        FormBoGuard7.verifyDependencies(plan,JSON.parseObject("{line:'b',main:'a'}"));
        for(String changed:List.of("{main:'a'}","{main:'a',line:'c'}","{line:'b',main:'z'}"))
            assertThrows(McpServiceException.class,()->FormBoGuard7.verifyDependencies(plan,JSON.parseObject(changed)));
        assertThrows(McpServiceException.class,()->FormBoGuard7.requireExisting(List.of("A"),Set.of("A","B")));
    }
}
