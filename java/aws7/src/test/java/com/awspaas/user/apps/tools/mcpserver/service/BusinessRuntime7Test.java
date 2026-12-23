package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BusinessRuntime7Test {
    private final JSONObject form=JSON.parseObject("""
        {processContext:{formDefId:'f',boDefId:'b',processInstId:'i',taskInstId:'t',currentPage:1,isCreate:false,readonly:false,boId:'m'},
         formContext:{readonly:false,data:{TITLE:'before',LOCK:'locked',SECRET:'never',ID:'system'},formConfig:{boDefId:'b',fields:[
          {fieldName:'TITLE',componentId:'AWSUI.Text',security:{display:true,readonly:false}},
          {fieldName:'LOCK',componentId:'AWSUI.Text',security:{display:true,readonly:true}},
          {fieldName:'SECRET',componentId:'AWSUI.Text',security:{display:false,readonly:false}},
          {fieldName:'ID',componentId:'AWSUI.Text',security:{display:true,readonly:false}}],grids:[
          {id:'item',boDefName:'BO_EU_LINE',boDefId:'line',readonly:false,gridSecurity:{isRemove:true},
           hiddenInfo:{'AWSGridFormItemDefID-BO_EU_LINE':'item','AWSGridBoDefID-BO_EU_LINE':'line'},
           gridSetting:{componentId:'AWSUI.AjaxTable',toolbar:{generalBtn:[{function:'Grid_Btn_Add'},{function:'Grid_Btn_Remove'}]}},
           columnModel:[{fieldName:'COST',componentId:'AWSUI.Number',security:{display:true,readonly:false}}]}]}}}
        """);
    private final JSONObject page=JSON.parseObject("""
        {curPage:1,totalRecords:1,data:[{ID:'a',BINDID:'i',COST:'1.00',HIDDEN:'never',
        FORM_EDITGRID_DATA_ATTR_COLUMN:{readonly:false,remove:true,isCreate:false}}]}
        """);
    private final Map<String,Object> grid=Map.of("boName","BO_EU_LINE");
    private int writes;
    private final BusinessRuntime7 api=new BusinessRuntime7((cmd,p)->{
        assertFalse(p.containsKey("sid"));
        assertEquals("t",p.get("taskInstId"));
        switch(cmd){
            case "CLIENT_BPM_FORM_MAIN_PAGE_JSON":return form;
            case "CLIENT_BPM_FORM_PAGE_P_SAVE_DATA":
                writes++;assertEquals("false",p.get("isTransact"));assertEquals("true",p.get("isValidateForm"));
                var values=JSON.parseObject(p.get("formData"));assertEquals(Set.of("TITLE"),values.keySet());
                form.getJSONObject("formContext").getJSONObject("data").putAll(values);return null;
            case "CLIENT_BPM_FORM_PAGE_S_EDITGRID_GET_DATA_JSON":return page;
            case "CLIENT_BPM_FORM_EDITGRID_GET_DEFAULT_ROWDATA":
                return JSON.parseObject("{ID:'b',BINDID:'i',FORM_EDITGRID_DATA_ATTR_COLUMN:{isCreate:true}}");
            case "CLIENT_BPM_FORM_PAGE_S_EDITGRID_SAVE_DATA":
                writes++;var row=JSON.parseArray(p.get("gridData")).getJSONObject(0);
                if(row.getString("ID").equals("b")){
                    row.put("FORM_EDITGRID_DATA_ATTR_COLUMN",JSON.parseObject("{isCreate:false,readonly:false,remove:true}"));
                    page.getJSONArray("data").add(row);page.put("totalRecords",2);
                }else page.getJSONArray("data").set(0,row);
                return null;
            case "CLIENT_BPM_FORM_PAGE_S_EDITGRID_REMOVE_DATA":
                writes++;assertEquals("a,",p.get("ids"));page.put("totalRecords",0);page.getJSONArray("data").clear();return null;
            default:throw new AssertionError(cmd);
        }
    });
    private Map<String,Object> call(String op,Map<String,Object> args){return api.form("form."+op,"i","t",args);}
    private Map<String,Object> rowArgs(){
        var row=(Map<?,?>)((List<?>)call("grid.list",grid).get("items")).get(0);
        assertEquals(Map.of("COST","1.00"),row.get("values"));
        var args=new HashMap<>(grid);args.put("rowId","a");args.put("revision",row.get("revision"));return args;
    }
    @Test void visibleAndEditable(){
        var read=call("runtime.get",Map.of());assertEquals(Map.of("TITLE","before","LOCK","locked"),read.get("values"));
        for(String key:List.of("ID","LOCK","SECRET","missing"))assertThrows(McpServiceException.class,()->
            call("runtime.save",Map.of("revision",read.get("revision"),"values",Map.of(key,"x"))));
        var args=Map.of("revision",read.get("revision"),"values",Map.of("TITLE","new title"));
        assertEquals(true,call("runtime.save",args).get("saved"));
        assertEquals("STALE_REVISION",assertThrows(McpServiceException.class,()->call("runtime.save",args)).errorCode());
        assertEquals(1,writes);
    }
    @Test void gridSave(){
        var args=rowArgs();args.put("values",Map.of("COST",5));assertEquals(false,call("grid.save",args).get("created"));
        assertThrows(McpServiceException.class,()->call("grid.save",args));
        assertEquals(true,call("grid.save",Map.of("boName","BO_EU_LINE","values",Map.of("COST",3))).get("created"));
        assertEquals(2,writes);
    }
    @Test void gridRemove(){
        var args=rowArgs();assertThrows(McpServiceException.class,()->call("grid.remove",args));
        args.put("confirm","REMOVE_ROW");assertEquals(true,call("grid.remove",args).get("removed"));assertEquals(1,writes);
    }
    @Test void denyForeignOrReadonly(){
        var args=rowArgs();args.put("values",Map.of("COST",5));var row=page.getJSONArray("data").getJSONObject(0);
        row.getJSONObject("FORM_EDITGRID_DATA_ATTR_COLUMN").put("readonly",true);
        assertThrows(McpServiceException.class,()->call("grid.save",args));
        row.put("BINDID","other");assertThrows(McpServiceException.class,()->call("grid.list",grid));
        form.getJSONObject("processContext").put("readonly",true);
        assertThrows(McpServiceException.class,()->call("grid.save",Map.of("boName","BO_EU_LINE","values",Map.of("COST",4))));
        assertEquals(0,writes);
    }
    @Test void queryOnlyVisible(){
        var data=JSON.parseObject("{items:[{X:2,H:9}],pageInfo:{total:1,totalsum:{X:{total:2},H:{total:9}}}}");
        var out=BusinessRuntime7.visiblePage(data,Set.of("X"),1,20);
        assertEquals(List.of(Map.of("X",2)),out.get("items"));assertEquals(Map.of("X",Map.of("total",2)),out.get("totals"));
    }
    @Test void contract(){
        var tools=BusinessToolSeeds.seeds();assertEquals(6,tools.size());
        for(var seed:tools){
            assertEquals(seed.readOnly(),McpExecutionService.transientDiagnostic(seed.actionCode(),seed.readOnly()));
            assertEquals(seed.actionCode().equals("form.grid.remove"),seed.destructive());
            var schema=new JsonSchemaService();var input=schema.parseObjectSchema(seed.inputSchema(),"input",true);
            assertThrows(McpServiceException.class,()->schema.validate(input,Map.of("cmd","unexpected"),"BAD","args"));
        }
    }
    @Test void incrementKeepsOldTools() throws Exception {
        var catalog=McpConfigSeeder.seeds();
        var added=BusinessToolSeeds.seeds().stream().map(McpConfigSeeder.ToolSeed::actionCode).toList();
        var old=catalog.stream().filter(s -> !added.contains(s.actionCode())).map(s -> ToolSync.desired(s,null)).toList();
        assertEquals(44,old.size());
        var before=new com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot("r","b","v1","",old);
        var preview=ToolSync.plan(before,Map.of(),catalog);
        assertEquals(new HashSet<>(added),new HashSet<>(preview.added()));
        assertTrue(preview.changed().isEmpty());
        var after=ToolSync.project(before,preview,preview.select(preview.id(),String.join(",",added),"SYNC_SELECTED_TOOLS"));
        assertEquals(50,after.capabilities().size());
        for(var tool:old)assertSame(tool,after.findByActionCode(tool.actionCode()));
        var handlers=com.awspaas.user.apps.tools.mcpserver.McpApplication.class.getDeclaredField("HANDLERS");
        handlers.setAccessible(true);
        new McpReleaseValidator((com.awspaas.user.apps.tools.mcpserver.handler.McpHandlerRegistry)handlers.get(null)).validate(after);
    }
    @Test void designer(){
        var spec=JSON.parseObject("{appId:'app',categoryName:'category',windowTitle:'title'}");
        for(boolean process:List.of(true,false)){
            var p=Dw7DesignService.designerParams(spec,"group",process);
            assertEquals("group",p.get("processGroupId"));assertEquals("true",p.get("isCreate"));
            assertEquals(!process,p.containsKey("mutualType"));assertFalse(p.containsKey("dtt"));
            assertEquals(process?0:1,Dw7DesignService.newWindowType(process));
        }
    }
}
