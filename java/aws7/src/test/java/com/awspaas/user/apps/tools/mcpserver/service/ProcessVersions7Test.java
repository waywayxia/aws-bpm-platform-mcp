package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProcessVersions7Test {
    private static JSONObject versions(String rows) {
        JSONObject out=ProcessVersions7.summarize(JSON.parseObject("{data:["+rows+"]}"),"a");
        out.put("versionId","family");out.put("supportsMinor",true);return out;
    }
    private static final String LIVE="{ID:'a',versionNo:'2.10',versionStatus:1}";
    private static final String FIRST="{ID:'a',versionNo:'1.0',versionStatus:0}";
    @Test void numericOrderingAndBothModes() {
        var v=versions(LIVE+",{ID:'b',versionNo:'2.9',versionStatus:-1}");
        assertEquals(10,v.getIntValue("maxMinorVersion"));
        assertEquals("newversion|family|3|0|a",ProcessVersions7.operation(v,"a",Map.of("expectedMaxVersionNo",2,"expectedMaxMinorVersion",10)));
        var args=Map.<String,Object>of("expectedMaxVersionNo",2,"expectedMaxMinorVersion",10,"increment","minor");
        assertEquals("newversion|family|2|11|a",ProcessVersions7.operation(v,"a",args));
        assertThrows(McpServiceException.class,()->ProcessVersions7.operation(v,"b",args));
        v.put("supportsMinor",false);
        assertThrows(McpServiceException.class,()->ProcessVersions7.operation(v,"a",args));
        assertEquals("newversion|family|2|a",ProcessVersions7.operation(v,"a",Map.of("expectedMaxVersionNo",2,"expectedMaxMinorVersion",10)));
    }
    @Test void noImplicitRetry() {
        var old=versions(FIRST);var next=versions(FIRST+",{ID:'b',versionNo:'2.0',versionStatus:0}");
        assertEquals("newversion|family|2|0|a",ProcessVersions7.operation(old,"a",Map.of("expectedMaxVersionNo",1)));
        ProcessVersions7.verifyAdded(old,next,"b",false);
        assertThrows(McpServiceException.class,()->ProcessVersions7.verifyAdded(old,next,"a",false));
        assertEquals("DRAFT_EXISTS",assertThrows(McpServiceException.class,()->ProcessVersions7.operation(next,"a",Map.of("expectedMaxVersionNo",2))).errorCode());
        assertEquals("STALE_BASELINE",assertThrows(McpServiceException.class,()->ProcessVersions7.operation(next,"a",Map.of("expectedMaxVersionNo",1))).errorCode());
    }
    @Test void invalidLists() {
        for (String row:List.of("{ID:'a',versionNo:'2',versionStatus:0}","{ID:'b',versionNo:'2.10',versionStatus:-1}",
                "{ID:'b',versionNo:'3',versionStatus:1}","{ID:'b',versionNo:'3.1.2',versionStatus:0}","{ID:'b',versionNo:4,versionStatus:5}"))
            assertThrows(McpServiceException.class,()->versions(LIVE+","+row));
        assertThrows(McpServiceException.class,()->ProcessVersions7.summarize(JSON.parseObject("{totalRecords:2,data:["+LIVE+"]}"),"a"));
        assertThrows(McpServiceException.class,()->versions("{ID:'b',versionNo:'1',versionStatus:0}"));
    }
    @Test void preserveSourceAndRunningVersion() {
        var old=versions(LIVE);var next=versions(LIVE+",{ID:'b',versionNo:'2.11',versionStatus:0}");
        ProcessVersions7.verifyAdded(old,next,"b",true);
        next.put("runningProcessDefId","b");
        assertThrows(McpServiceException.class,()->ProcessVersions7.verifyAdded(old,next,"b",true));
    }
    @Test void designerHistoryIsAnObject() {
        JSONObject history=JSON.parseObject(ProcessModelDefaults.history("def","test","Test","save"));
        for(String key:List.of("chartId","definitionId","versionId"))assertEquals("def",history.getString(key));
        assertTrue(history.getJSONArray("messages").isEmpty());
        assertEquals("test",history.getJSONArray("userIds").getString(0));
        assertEquals("save",history.getString("remark"));
        java.time.LocalDateTime.parse(history.getString("updateTime"),java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }
    @Test void nativeLabelConversionAfterNormalization() {
        var doc=JSON.parseObject("{elements:{a:{textBlock:{w:'w-20',h:'h',x:'w/2-60',y:'h'}}}}");
        var label=doc.getJSONObject("elements").getJSONObject("a").getJSONObject("textBlock");
        var props=JSON.parseObject("{x:277,y:355,w:40,h:40}");
        var bounds=new com.actionsoft.bpms.bpmn.modeler.diagram.dc.BoundsModel();
        assertThrows(NumberFormatException.class,()->com.actionsoft.bpms.bpmn.modeler.io.helper.JsonToBpmnUtil
                .setLableBoundFormDesignerToBPMN(bounds,props,label));
        ProcessModelDefaults.normalizeLabels(doc);
        assertDoesNotThrow(()->com.actionsoft.bpms.bpmn.modeler.io.helper.JsonToBpmnUtil
                .setLableBoundFormDesignerToBPMN(bounds,props,label));
        assertEquals(30,label.getIntValue("h"));
    }
    @Test void legacyLabelsOnly() {
        JSONObject d=JSON.parseObject("{elements:{a:{textBlock:{w:'w-20',h:'h',x:'w/2-60',y:'h'}},b:{textBlock:{w:'w-20',x:10}}}}");
        ProcessModelDefaults.normalizeLabels(d);JSONObject es=d.getJSONObject("elements");
        assertEquals(120,es.getJSONObject("a").getJSONObject("textBlock").getIntValue("w"));
        assertEquals("w-20",es.getJSONObject("b").getJSONObject("textBlock").getString("w"));
    }
    @Test void editKeepsLineageAndLookupUsesId() {
        JSONObject original=JSON.parseObject("{versionId:'family',versionNo:2,minorVersion:1,versionStatus:0,processGroupId:'g'}");
        assertEquals("edit|family",ProcessVersions7.editOperation(original));
        assertThrows(McpServiceException.class,()->ProcessVersions7.editOperation(new JSONObject()));
        for(String key:original.keySet()) {
            JSONObject edited=JSON.parseObject(original.toJSONString());edited.remove(key);
            assertFalse(ProcessVersions7.sameVersion(original,edited));
        }
        JSONArray rows=JSON.parseArray("[{ID:'new',versionStatus:0},{ID:'old',versionStatus:1}]");
        assertEquals(1,ProcessVersions7.statusOf(rows,"old"));
        assertEquals(0,ProcessVersions7.statusOf(rows,"new"));
        assertEquals(-1,ProcessVersions7.statusOf(rows,"none"));
        rows.add(rows.get(1));assertEquals(-1,ProcessVersions7.statusOf(rows,"old"));
    }
    @Test void rejectDoubleEncodedMenu() {
        JSONObject graph=JSON.parseObject("{elements:{t:{name:'userTask',dataAttributes:[{name:'AWSProperties'}]}}}");
        JSONObject attr=graph.getJSONObject("elements").getJSONObject("t").getJSONArray("dataAttributes").getJSONObject(0);
        String raw=ProcessDefineBuilder.urlEncode("{commentModels:[{actionName:'%u63D0%u4EA4'}]}");
        attr.put("value",raw);
        assertEquals("ENCODED_MENU",assertThrows(McpServiceException.class,()->ProcessVersions7.checkMenuEncoding(graph)).errorCode());
        attr.put("value",raw.replace("%25u","%u"));
        ProcessVersions7.checkMenuEncoding(graph);
    }
}
