package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class FormRules63Test {
    private static FormRules63.Binding binding(boolean grid, String raw) {
        FormRules63.Binding b=new FormRules63.Binding(grid?"line":"main",grid?"BO_LINE":"BO_MAIN",raw,grid);
        for(String f:Arrays.asList("QTY","PRICE","AMOUNT","TOTAL","FEE")) b.types.put(f,"NUMBER");
        b.types.put("KIND","TEXT"); b.types.put("NOTE","TEXT");
        return b;
    }
    private static JSONObject compile(String old,String patch) {
        return FormRules63.compile(Arrays.asList(binding(false,old),binding(true,"")),JSON.parseObject(patch));
    }
    private static final String HIDE="{add:[{kind:'hide',target:'NOTE',when:[{field:'KIND',op:'!=',value:'SPECIAL'}]}]}";
    @Test void preserveExistingAndRepeat() {
        JSONObject result=compile("{other:{manual:true,keep:null}}",HIDE);
        JSONObject doc=JSON.parseObject(result.getString("document"));
        assertTrue(doc.getJSONObject("other").containsKey("keep"));
        assertTrue(doc.getJSONObject("other").getBooleanValue("manual"));
        JSONObject rule=doc.getJSONArray("displayRule").getJSONObject(0);
        assertEquals("BO_MAIN.NOTE",rule.getJSONArray("rules").getJSONObject(0).getString("domId"));
        assertEquals("!=",rule.getJSONArray("expressions").getJSONObject(0).getString("juge"));
        assertEquals(0,compile(result.getString("document"),HIDE).getIntValue("added"));
        assertThrows(McpServiceException.class,()->compile(result.getString("document"),HIDE.replace("SPECIAL","OTHER")));
    }
    @Test void typedConditionsAndReverse() {
        String when="when:[{field:'KIND',value:'A'},{field:'TOTAL',op:'>=',value:'100'}]";
        JSONObject r=compile("","{add:[{kind:'required',target:'NOTE',"+when+"},{kind:'readonly',target:'PRICE',"+when+"}]}");
        JSONObject doc=JSON.parseObject(r.getString("document"));
        assertEquals(2,r.getIntValue("added"));
        JSONObject group=doc.getJSONArray("requiredRule").getJSONObject(0);
        assertEquals("number",group.getJSONArray("expressions").getJSONObject(1).getString("fieldType"));
        assertEquals("field",group.getJSONArray("rules").getJSONObject(0).getString("domType"));
        assertEquals("BO_MAIN.PRICE",doc.getJSONArray("modifyRule").getJSONObject(0).getJSONArray("ruleFields").getString(0));
    }
    @Test void numericRules() {
        JSONObject r=compile("","{boName:'BO_LINE',add:[{kind:'multiply',target:'AMOUNT',left:'QTY',right:'PRICE'}]}");
        assertEquals("line",r.getString("itemId"));
        assertTrue(r.getString("document").contains("BO_LINE.QTY*BO_LINE.PRICE"));
        JSONObject main=compile("","{add:[{kind:'sum',target:'TOTAL',sourceBo:'BO_LINE',field:'AMOUNT'},{kind:'add',target:'AMOUNT',left:'FEE',right:'TOTAL'}]}");
        assertTrue(main.getString("document").contains("SUM(BO_LINE.AMOUNT)"));
    }
    @Test void rejectInvalidTargetsAndCycles() {
        for(String bad:new String[]{"{}","{add:[]}",HIDE.replace("NOTE","MISSING"),HIDE.replace("SPECIAL","@formula"),
                HIDE.replace("!=",">"),HIDE.replace("add:","boName:'BO_LINE',add:"),HIDE.replace("add:","boName:'OTHER',add:"),
                "{add:[{kind:'sum',target:'TOTAL',sourceBo:'BO_MAIN',field:'AMOUNT'}]}",
                "{add:[{kind:'add',target:'NOTE',left:'QTY',right:'PRICE'}]}",
                "{add:[{kind:'add',target:'TOTAL',left:'TOTAL',right:'PRICE'}]}",
                "{add:[{kind:'add',target:'TOTAL',left:'AMOUNT',right:'PRICE'},{kind:'subtract',target:'AMOUNT',left:'TOTAL',right:'FEE'}]}",
                "{add:[{kind:'multiply',target:'TOTAL',left:'QTY',right:'PRICE',formula:'x'}]}"})
            assertThrows(McpServiceException.class,()->compile("",bad),bad);
    }
    @Test void readbackDoesNotMutateOriginal() {
        JSONObject before=JSON.parseObject("{updateTime:'a',items:[{id:'main',ruleControl:''},{id:'line',ruleControl:''}]}");
        JSONObject after=JSON.parseObject(before.toJSONString());
        JSONObject patch=compile("",HIDE);
        after.put("updateTime","b");after.getJSONArray("items").getJSONObject(0).put("ruleControl",patch.getString("document"));
        FormRules63.verify(before,after,patch);
        assertEquals("",before.getJSONArray("items").getJSONObject(0).getString("ruleControl"));
        after.getJSONArray("items").getJSONObject(1).put("ruleControl","changed");
        assertThrows(McpServiceException.class,()->FormRules63.verify(before,after,patch));
    }
}
