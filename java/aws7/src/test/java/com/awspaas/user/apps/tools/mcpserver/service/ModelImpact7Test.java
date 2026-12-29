package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelImpact7Test {
    private final ImpactReferences7 match=new ImpactReferences7("BO_DETAIL","d","QTY");
    @Test void unresolvedStaysVisibleAndIsGroupedByForm() {
        JSONArray issues=JSON.parseArray("[{formDefId:'a',reason:'X'},{formDefId:'a',reason:'Y'},{formDefId:'b'},{formDefId:'c'},{formDefId:'d'},{formDefId:'e'}]");
        JSONObject counts=ModelImpact7.classifyIssues(issues,java.util.Map.of("a","main","b","grid","c","indirect","d","reviewOnly"));
        assertEquals(6,issues.size());
        assertEquals(3,counts.getIntValue("direct"));
        assertEquals(1,counts.getIntValue("indirect"));
        assertEquals(1,counts.getIntValue("reviewOnly"));
        assertEquals(1,counts.getIntValue("unmatched"));
        assertEquals("unmatched",issues.getJSONObject(5).getString("formScope"));
        assertEquals("X",issues.getJSONObject(0).getString("reason"));
    }
    @Test void exactNames() {
        assertEquals("QTY",ModelImpact7.identifier("Qty"));
        assertThrows(McpServiceException.class,()->ModelImpact7.identifier("ITEM.QTY"));
        assertTrue(match.mentions("row.qty + 1"));assertFalse(match.mentions("QTY_NEW + OLD_QTY"));
        assertFalse(match.qualified("QTY",""));assertFalse(match.qualified("OTHER.QTY","BO_DETAIL"));
        assertTrue(match.qualified("BO_DETAIL.qty",""));
    }
    @Test void separateHintsFromBindings() {
        JSONObject model=JSON.parseObject("""
          {tables:[{boDefId:'m',boName:'MAIN',fields:[{name:'QTY'}]},
                   {boDefId:'d',boName:'BO_DETAIL',grid:true,fields:[{name:'QTY'}]}],
           bindings:[{boDefId:'m',target:'MAIN.QTY'},{boDefId:'d',target:'BO_DETAIL.QTY',eventId:'a'}],
           rules:[{conditions:[{field:'BO_DETAIL.QTY'}],effects:[{targets:['MAIN.QTY']}]}]}
          """);
        JSONObject out=match.form(model,JSON.parseObject("{event:{data:[{id:'b',code:'neverRun(QTY)'},{id:'c',code:'QTY_NEW'}]}}"));
        assertEquals(3,out.getJSONArray("references").size());assertEquals(1,out.getJSONArray("review").size());
        assertFalse(out.toJSONString().contains("neverRun"));assertEquals("grid",out.getString("binding"));
    }
    @Test void dictionaryDirection() {
        assertTrue(ImpactReferences7.directProjection("SELECT NAME, QTY FROM BO_DETAIL"));
        assertFalse(ImpactReferences7.directProjection("SELECT PRICE AS QTY FROM BO_DETAIL"));
        JSONObject m=JSON.parseObject("{tables:[{boDefId:'m',boName:'MAIN',fields:[{name:'PICK',source:{sourceBo:'BO_DETAIL',columns:[{name:'QTY',targetName:'QTY'}]}}]}]}");
        assertEquals("DICTIONARY_SOURCE",match.form(m,new JSONObject()).getJSONArray("references").getJSONObject(0).getString("kind"));
        assertEquals("DICTIONARY_TARGET",new ImpactReferences7("MAIN","m","QTY").form(m,new JSONObject()).getJSONArray("references").getJSONObject(0).getString("kind"));
    }
    @Test void windowSummary() {
        JSONObject view=JSON.parseObject("{dataSource:'bo:BO_DETAIL',columns:[{field:'QTY'},{field:'PRICE'},{field:'OTHER.QTY'}],filters:[{field:'BO_DETAIL.QTY'}]}");
        JSONArray windows=new JSONArray();windows.add(match.window("id",view));
        JSONObject summary=ModelImpact7.summarize(new JSONArray(),new JSONArray(),windows);
        assertEquals(1,summary.getIntValue("dwColumns"));assertEquals(1,summary.getIntValue("dwFilters"));
        assertEquals(3,new ImpactReferences7("BO_DETAIL","d","").window("id",view).getJSONArray("references").size());
    }
}
