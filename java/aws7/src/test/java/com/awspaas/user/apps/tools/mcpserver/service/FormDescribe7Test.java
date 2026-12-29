package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FormDescribe7Test {
    @Test void classifyOnlyFailedReadsWithEmptyGridRules() {
        JSONObject model=JSON.parseObject("{items:[{grid:true,ruleControl:'[ ]'}]}");
        McpServiceException failure=new McpServiceException("500","designer failed");
        McpServiceException denied=new McpServiceException("FORBIDDEN","permission");
        assertSame(denied,FormDescribe7.designerFailure(model,denied));
        assertEquals("FORM_GRID_EMPTY_RULE_ARRAY",FormDescribe7.designerFailure(model,failure).errorCode());
        JSONObject grid=model.getJSONArray("items").getJSONObject(0);
        assertEquals("[ ]",grid.getString("ruleControl"));
        for (String value:List.of("{}","[1]","[{}]","")) {
            grid.put("ruleControl",value);
            assertSame(failure,FormDescribe7.designerFailure(model,failure));
        }
        grid.put("grid",false);grid.put("ruleControl","[]");
        assertSame(failure,FormDescribe7.designerFailure(model,failure));
    }

    private static JSONObject config() {
        return JSON.parseObject("""
            {id:'f',boDefId:'m',boDefName:'MAIN',formItemDefId:'main',fields:[
              {id:'a',fieldName:'NAME',security:{display:false,readonly:true},isDisplay:true,componentId:'AWSUI.Text'},
              {id:'sys',isSysField:true,fieldName:'ID'}],
             layout:[{totalPart:24,children:[{id:'a',numPart:16},{id:'gr',numPart:8}]}],
             grids:[{id:'gr',boDefId:'g',boDefName:'DETAIL',gridSetting:{componentId:'AWSUI.AjaxTable',customButtons:[{id:'b',btnName:'合计'}]},
                columnModel:[{id:'a',fieldName:'NAME',componentId:'AWSUI.Text'}]}],
             event:{data:[{id:'s',name:'test',code:'DO_NOT_EXPORT'}],relation:{m:{a:[{eventId:'s',actionId:'blur'}]},
             g:{a:[{eventId:'s',actionId:'change'}],actions__button__b:[{eventId:'s',actionId:'grid_button_click'}]}}}}
            """);
    }
    private static Map<String,JSONObject> bos() {
        return Map.of("m",JSON.parseObject("{name:'MAIN',items:[{name:'NAME'}]}"),"g",JSON.parseObject("{name:'DETAIL',items:[{name:'NAME'}]}"));
    }
    private static JSONObject describe(JSONObject fc) {
        return new FormDesign7(bos(),(app,file)->{throw new AssertionError("unexpected lookup");}).describe(fc,"app");
    }
    @Test void scopesTargetsAndOmitsCode() {
        var fc=config();String before=fc.toJSONString();var out=describe(fc);
        assertEquals(before,fc.toJSONString());assertTrue(out.getJSONArray("issues").isEmpty());
        assertFalse(out.toJSONString().contains("DO_NOT_EXPORT"));
        var fields=out.getJSONArray("tables").getJSONObject(0).getJSONArray("fields");
        assertEquals(1,fields.size());assertFalse(fields.getJSONObject(0).getBooleanValue("display"));
        var targets=new HashSet<String>();
        for (Object raw:out.getJSONArray("bindings")) targets.add(((JSONObject)raw).getString("target"));
        assertEquals(Set.of("MAIN.NAME","DETAIL.NAME","DETAIL.合计"),targets);
    }
    @Test void rejectsAmbiguousOrUnboundForm() {
        var p=JSON.parseObject("{nodes:[{forms:[{formId:'one'},{formId:'two'}]}]}");
        assertEquals("AMBIGUOUS_FORM",assertThrows(McpServiceException.class,()->FormDescribe7.resolve("",p)).errorCode());
        assertEquals("FORM_NOT_BOUND",assertThrows(McpServiceException.class,()->FormDescribe7.resolve("other",p)).errorCode());
        assertEquals("two",FormDescribe7.resolve("two",p));
        assertThrows(McpServiceException.class,()->FormDescribe7.resolve("",null));
    }
    @Test void readonlyIsIndependentOfUnlistedFieldsAndGridOperations() {
        var proc=JSON.parseObject("{nodes:[{id:'a',forms:[{formId:'f',access:'unspecified'}]},"
                +"{id:'b',events:[{event:'FORM_BEFORE_SAVE'}],forms:[{formId:'f',access:'readonly',operations:{isFormDataModify:false},grids:[{itemId:'gr',isFormDataAdd:false}]}]}]}");
        var result=FormDescribe7.permissions(proc,"f",describe(config()).getJSONArray("tables"),new JSONArray());
        assertTrue(result.getBooleanValue("accessVaries"));assertTrue(result.getJSONArray("fieldDifferences").isEmpty());
        var node=result.getJSONArray("nodes").getJSONObject(1);
        assertEquals(2,node.getJSONObject("fields").getJSONArray("unlisted").size());
        assertEquals(false,node.getJSONObject("operations").get("isFormDataModify"));
        assertEquals(false,node.getJSONArray("grids").getJSONObject(0).get("isFormDataAdd"));
        assertEquals("DETAIL",node.getJSONArray("grids").getJSONObject(0).getString("boName"));
        assertEquals(1,node.getJSONArray("events").size());
    }
    @Test void flagsOrphansAndDanglingLayout() {
        var fc=config();fc.put("event",JSON.parseObject("{data:[{id:'a'}],relation:{m:{missing:[{eventId:'x'}]}}}"));
        fc.put("layout",JSON.parseArray("[{id:'missing',uiStructure:'item'}]"));
        var issues=describe(fc).getJSONArray("issues").toJSONString();
        for (String code:List.of("UNKNOWN_LAYOUT_ITEM","NOT_IN_LAYOUT","UNBOUND_SCRIPT","MISSING_SCRIPT","UNRESOLVED_BINDING")) assertTrue(issues.contains(code));
    }
    @Test void dictionaryMetadataOnly() {
        var fc=config();var field=fc.getJSONArray("fields").getJSONObject(0);
        field.put("componentId","AWSUI.GridDictionary");field.put("componentSetting",JSON.parseObject("{dictionryName:'dic_test.xml'}"));
        var dictionary=JSON.parseObject("{appId:'app',id:'dic_test',targetSourceConfig:{formSourceSetting:{formID:'f',id:'m'}},"
                +"dataSourceConfig:{dataSourceType:'sqlDataSource',sqlDataSetting:{sql:'SELECT X FROM BO_EU_TEST ORDER BY X'}},columnFields:[{name:'X',targetName:'NAME'}]}");
        var out=new FormDesign7(bos(),(app,file)->dictionary).describe(fc,"app");
        assertFalse(out.toJSONString().contains("SELECT X"));assertTrue(out.toJSONString().contains("BO_EU_TEST"));
        field.getJSONObject("componentSetting").put("dictionryName","../test.xml");
        assertTrue(describe(fc).getJSONArray("issues").toJSONString().contains("UNRESOLVED_DICTIONARY"));
    }
    @Test void unknownExpressionsNotExported() {
        var fc=config();fc.put("rules",JSON.parseObject("{calcRule:[{expressions:[{type:'js',expression:'NEVER_RUN'}]}]}"));
        var out=describe(fc);assertFalse(out.toJSONString().contains("NEVER_RUN"));
        assertTrue(out.getJSONArray("issues").toJSONString().contains("PARTIAL_RULE"));
    }
}
