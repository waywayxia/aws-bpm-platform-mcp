package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelImpact63Test {
    private final ImpactReferences63 field=new ImpactReferences63("BO_EU_DOC","main","AMOUNT");
    private JSONObject form() {
        return JSON.parseObject("{formDefId:'form',tables:[{boDefId:'main',boName:'BO_EU_DOC',grid:false,fields:[{name:'AMOUNT'}]},"
                +"{boDefId:'line',boName:'BO_EU_LINE',grid:true,fields:[{name:'AMOUNT'}]}],layout:[{slot:'AMOUNT',kind:'field'}],"
                +"rules:[{boName:'BO_EU_DOC',kind:'calcRule',targetField:'BO_EU_DOC.TOTAL',changeField:['BO_EU_LINE.AMOUNT']}],"
                +"scripts:{managed:[{id:'grid',action:'afteredit',target:{type:'GRID_FIELD',boName:'BO_EU_LINE',fieldName:'AMOUNT'}}]}}");
    }
    private long hits(JSONObject result,String kind) {
        return result.getJSONArray("references").stream().filter(x->kind.equals(((JSONObject)x).get("kind"))).count();
    }
    @Test void exactNamesAndNoFragments() {
        assertTrue(field.qualified("bo_eu_doc.amount","x"));assertTrue(field.qualified("amount","BO_EU_DOC"));
        for(String bad:new String[]{"TOTAL_AMOUNT","AMOUNT2","BO_EU_LINE.AMOUNT","BO_EU_DOC.X.AMOUNT"})
            assertFalse(field.qualified(bad,"BO_EU_DOC"));
        assertTrue(field.mentions("ui('amount')"));assertFalse(field.mentions("total_amount + amount2"));
        assertEquals("AMOUNT",ModelImpact63.identifier("amount"));
        assertThrows(McpServiceException.class,()->ModelImpact63.identifier("AMOUNT.TAX"));
    }
    @Test void sameNameOnSubgridHasDistinctMeaning() {
        JSONObject x=field.form(form(),"");assertEquals(1,hits(x,"LAYOUT"));assertEquals(0,hits(x,"CALC_INPUT"));assertEquals(0,hits(x,"SCRIPT_TARGET"));
        JSONObject y=new ImpactReferences63("BO_EU_LINE","line","AMOUNT").form(form(),"");
        assertEquals(1,hits(y,"CALC_INPUT"));assertEquals(1,hits(y,"SCRIPT_TARGET"));assertEquals(0,hits(y,"LAYOUT"));
    }
    @Test void distinguishTextFromConfiguration() {
        JSONObject x=field.form(form(),"<!-- <script>AMOUNT</script> --><script>ui('TOTAL_AMOUNT')</script><script>ui('AMOUNT')</script>");
        assertEquals(1,x.getJSONArray("review").size());assertFalse(x.toJSONString().contains("ui("));
    }
    @Test void indirectDictionarySourceAndTarget() {
        JSONObject d=form(), col=d.getJSONArray("tables").getJSONObject(0).getJSONArray("fields").getJSONObject(0);
        col.put("component",JSON.parseObject("{sourceBo:'BO_EU_CATALOG',columns:[{source:'CODE',target:'AMOUNT'}],gridMapping:"
                +"{targetGrid:'BO_EU_LINE',uniqueField:'CODE',columns:[{source:'CODE',target:'SKU'}]}}"));
        JSONObject src=new ImpactReferences63("BO_EU_CATALOG","x","CODE").form(d,"");
        assertEquals("indirect",src.get("binding"));assertEquals(1,hits(src,"DICTIONARY_SOURCE"));assertEquals(1,hits(src,"GRID_FILL"));
        assertEquals(1,hits(field.form(d,""),"DICTIONARY_TARGET"));
        assertNull(new ImpactReferences63("BO_EU_CATALOG","x","CODE2").form(d,""));
    }
    @Test void viewMustMatchSourceAsWellAsField() {
        JSONObject dw=JSON.parseObject("{dataSource:'bo:BO_EU_DOC',columns:[{field:'AMOUNT',sort:'desc'},{field:'TOTAL_AMOUNT'}],filters:[{field:'AMOUNT'}]}");
        JSONObject x=field.window("v",dw);assertEquals(1,hits(x,"DW_COLUMN"));assertEquals(1,hits(x,"DW_FILTER"));
        assertEquals("desc",x.getJSONArray("references").getJSONObject(0).get("sort"));
        dw.put("dataSource","bo:BO_EU_DOC2");assertNull(field.window("v",dw));
    }
    @Test void noColumnDoesNotImplyNoBinding() {
        JSONObject x=new ImpactReferences63("BO_EU_DOC","main","NET_AMOUNT").form(form(),"");
        assertEquals("main",x.get("binding"));assertTrue(x.getJSONArray("references").isEmpty());
    }
    @Test void doNotTreatScriptMentionAsStructuredBinding() {
        JSONObject data=new ImpactReferences63("BO_EU_OTHER","else","AMOUNT").form(form(),"<script>lookup('BO_EU_OTHER','AMOUNT')</script>");
        assertEquals("reviewOnly",data.get("binding"));assertTrue(data.getJSONArray("references").isEmpty());
    }
    @Test void constraintsRequireTheRightSide() {
        JSONObject model=JSON.parseObject("{name:'BO_EU_LINE',relations:[{name:'r',primaryTable:'BO_EU_DOC',primaryKey:'AMOUNT',foreignTable:'BO_EU_LINE',foreignKey:'AMOUNT'}]}");
        JSONArray refs=new JSONArray();field.constraints(model,refs,new JSONArray());
        assertEquals(1,refs.size());assertEquals("primary",refs.getJSONObject(0).get("side"));
    }
    @Test void countsDoNotTurnUnlistedIntoExplicitPermissions() {
        JSONArray p=JSON.parseArray("[{tasks:[{permissions:[],fieldAccess:'unlisted'},{permissions:[{modify:true}]}],conditions:[{}],reviewEvents:[{},{}]}]");
        JSONObject result=ModelImpact63.summarize(new JSONArray(),p,new JSONArray());
        assertEquals(1,result.getIntValue("permissionEntries"));assertEquals(1,result.getIntValue("unlistedBindings"));
        assertEquals(2,result.getIntValue("eventBindingsToReview"));
    }
}
