package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;

class FormScripts63Test {
    private static final String SOURCE="<html><head><script>function formSave(){return true;}</script></head><body>[#A][#Grid1][#Actionsoft]</body></html>";
    private static final String FORM="{id:'a',action:'formSave',code:'return false;'}";
    private static final String FIELD="{id:'b',action:'change',code:'ui(\"A\");',target:{type:'FIELD',fieldName:'a'}}";
    private static final String CELL="{id:'c',action:'afteredit',code:'return 1;',target:{type:'GRID_FIELD',boName:'BO_EU_LINES',fieldName:'QTY'}}";
    private String patch(String s,String json){
        FormScripts63.Targets t=new FormScripts63.Targets();t.fields.add("A");t.grids.put("BO_EU_LINES",Collections.singleton("QTY"));
        return FormScripts63.patch(s,JSON.parseObject(json),t,new JSONObject());
    }
    @Test void roundtrip(){
        String all=patch(SOURCE,"{scripts:["+FORM+","+FIELD+","+CELL+"]}");
        assertTrue(all.contains("BO_EU_LINES_afteredit"));assertTrue(all.contains("c.fieldName==='QTY'"));assertTrue(all.contains("change.mcp63"));
        assertEquals(all,patch(all,"{scriptPatch:{}}"));
        String edited=patch(all,"{scriptPatch:{upsert:[{id:'b',code:'return 2;'}],removeIds:['c']}}");
        assertTrue(edited.contains("return 2;"));assertFalse(edited.contains("BO_EU_LINES_afteredit"));assertTrue(edited.contains("change.mcp63"));
        assertEquals(SOURCE,patch(edited,"{scripts:[]}"));assertEquals(SOURCE,patch(all,"{scriptPatch:{removeIds:['a','b','c']}}"));
    }
    @Test void inventoryAndAlias(){
        String html=patch(SOURCE,"{scriptPatch:{upsert:[{id:'init',action:'load',code:'var x=1;'}]}}");
        JSONObject def=FormScripts63.inspect(html).getJSONObject(0);
        assertEquals("formOnload",def.getString("action"));assertFalse(def.containsKey("code"));
        assertEquals(ModelSnapshotService.checksum("var x=1;"),def.getString("codeSha256"));
        assertTrue(FormScripts63.inspect(SOURCE).isEmpty());
    }
    @Test void conflicts(){
        String all=patch(SOURCE,"{scripts:["+FORM+"]}");
        for(String source:Arrays.asList(all+all,all.replace("return false;","return 2;"),all.replace("/MCP63:events","broken")))
            assertEquals("FORM_SCRIPT_CONFLICT",assertThrows(McpServiceException.class,()->patch(source,"{scripts:[]}")).errorCode());
    }
    @Test void invalid(){
        for(String json:Arrays.asList("{scripts:[],scriptPatch:{}}","{scripts:["+FORM+","+FORM+"]}","{scripts:["+FIELD.replace("'a'","'NOTFOUND'")+"]}","{scripts:["+CELL.replace("QTY","OTHER")+"]}","{scripts:["+CELL.replace("BO_EU_LINES","BO_OTHER")+"]}","{scripts:["+CELL.replace("afteredit","editClosed")+"]}","{scripts:["+FORM.replace("formSave","beforeFormSave")+"]}","{scripts:["+FORM.replace("return false;","if(")+"]}","{scripts:["+FORM.replace("return false;","</ScRiPt>")+"]}","{scriptPatch:{upsert:["+FORM+"],removeIds:['a']}}"))
            assertThrows(McpServiceException.class,()->patch(SOURCE,json),json);
    }
    @Test void permissions(){
        Map<String,String> ids=Collections.singletonMap("BO_EU_LINES","item");
        JSONObject g=FormPermissions63.compile("form",ids,JSON.parseObject("{readonly:true}")).getJSONObject(0);
        assertEquals("form",g.getString("mainFormID"));assertFalse(g.getJSONObject("form").getBooleanValue("isFormDataModify"));
        assertFalse(g.getJSONObject("item").getBooleanValue("isFormDataAdd"));assertFalse(g.getJSONObject("item").getBooleanValue("isFormDataRemove"));
        for(String p:Arrays.asList("{readonly:'false'}","{grids:[{boName:'MISSING'}]}","{readonly:true,grids:[{boName:'BO_EU_LINES',add:true}]}"))
            assertThrows(McpServiceException.class,()->FormPermissions63.compile("f",ids,JSON.parseObject(p)));
    }
    @Test void rows(){
        String fields="<table id='aws-form-maintable'><tr id='aws-form-formcontent'><td><table id='table_container'><colgroup><col/><col/></colgroup><tbody>";
        for(String k:Arrays.asList("A","B","C"))fields+="<tr><td class='awsui-ux-title'><label for='"+k+"'>test</label></td><td class='aws-form-ux-content'>[#"+k+"]</td></tr>";
        final String source=fields+"</tbody></table></td></tr><tr><td>[#Grid1]</td></tr><tr><td>[#Actionsoft]</td></tr></table>";
        JSONArray rows=JSON.parseArray("[['B','A'],['C']]");String edited=FormTemplateEditor.withRows(source,rows);
        assertTrue(edited.indexOf("[#B]")<edited.indexOf("[#A]"));assertTrue(edited.contains("colspan=\"3\""));
        assertEquals(edited,FormTemplateEditor.withRows(edited,rows));assertFalse(FormTemplateEditor.update(edited,Collections.emptyMap(),1).contains("data-mcp63-span"));
        for(String v:Arrays.asList("[['A']]","[['A','A']]","[['D','B'],['C']]"))assertThrows(McpServiceException.class,()->FormTemplateEditor.withRows(source,JSON.parseArray(v)));
    }
}
