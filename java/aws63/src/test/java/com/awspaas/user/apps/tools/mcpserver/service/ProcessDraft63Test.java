package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProcessDraft63Test {
    private JSONArray versions() {
        return JSON.parseArray("[{ID:'v3',versionNo:3,versionStatus:-1},{ID:'v2',versionNo:2,versionStatus:'1'},{ID:'v1',versionNo:1,versionStatus:-1}]");
    }
    @Test void rollbackSourceIsIndependentOfMaximum() {
        JSONObject list=ProcessVersions63.summarize(versions(),"v1");
        assertEquals("v2",list.getString("runningProcessDefId"));
        ProcessVersions63.requireSource(list,"v2",3);
        assertThrows(McpServiceException.class,()->ProcessVersions63.requireSource(list,"v3",3));
        assertThrows(McpServiceException.class,()->ProcessVersions63.requireSource(list,"v2",2));
    }
    @Test void neverOverwriteADraft() {
        JSONArray rows=versions(); rows.getJSONObject(0).put("versionStatus",0);
        JSONObject list=ProcessVersions63.summarize(rows,"v2");
        assertEquals("DRAFT_EXISTS",assertThrows(McpServiceException.class,()->ProcessVersions63.requireSource(list,"v2",null)).errorCode());
    }
    @Test void invalidListFailsClosed() {
        for (String item : new String[]{"{versionStatus:1}","{versionStatus:1.5}","{versionStatus:null}","{versionNo:1}","{ID:'v1'}"}) {
            JSONArray rows=versions(); rows.getJSONObject(0).putAll(JSON.parseObject(item));
            assertThrows(McpServiceException.class,()->ProcessVersions63.summarize(rows,"v2"));
        }
        assertThrows(McpServiceException.class,()->ProcessVersions63.summarize(versions(),"absent"));
    }
    @Test void refusePublishAndMixedEdits() {
        ApprovalInsertion63.requireMode("PROCESS","UPDATE","DRAFT");
        assertThrows(McpServiceException.class,()->ApprovalInsertion63.requireMode("PROCESS","UPDATE","PUBLISH"));
        assertThrows(McpServiceException.class,()->ApprovalInsertion63.requireMode("PROCESS","CREATE","DRAFT"));
        JSONObject r=JSON.parseObject("{insertApproval:{afterTaskId:'b',uid:'d',title:'合规'}}");
        ApprovalInsertion63.spec(r); r.put("tasks",new JSONArray());
        assertThrows(McpServiceException.class,()->ApprovalInsertion63.spec(r));
        r.remove("tasks"); r.getJSONObject("insertApproval").put("uid","a b");
        assertThrows(McpServiceException.class,()->ApprovalInsertion63.spec(r));
    }
    @Test void compareFieldAccessIgnoringOnlyGeneratedBindingId() {
        JSONObject src=JSON.parseObject("{processProperties:{},elements:{t:{name:'userTask',type:'Node',dataAttributes:[{name:'AWSProperties',value:{formSets:[{formId:'f',boPropertys:[{id:'old',display:false}]}]}}]}}}");
        JSONObject dest=JSON.parseObject(src.toJSONString().replace("old","new"));
        assertTrue(ProcessVersions63.sameGraph(src,dest));
        assertFalse(ProcessVersions63.sameGraph(src,JSON.parseObject(dest.toJSONString().replace("false","true"))));
        assertTrue(src.toJSONString().contains("old"));
    }
    @Test void nativeMenuLabelsAreDecodedExactlyOnce() {
        String raw="%7B%22commentModels%22%3A%5B%7B%22actionName%22%3A%22%u63D0%u4EA4%22%7D%5D%7D";
        JSONObject src=JSON.parseObject("{processProperties:{},elements:{t:{name:'userTask',type:'Node',dataAttributes:[{name:'AWSProperties',value:'"+raw+"'}]}}}");
        JSONObject props=ProcessReadback.propertiesOf(src.getJSONObject("elements").getJSONObject("t"));
        assertEquals("提交",props.getJSONArray("commentModels").getJSONObject(0).getString("actionName"));
        String write=ProcessDefineBuilder.urlEncode(ProcessDefineBuilder.escapeJson(props.toJSONString()));
        assertFalse(write.contains("%25u"));
        assertTrue(ProcessVersions63.sameGraph(src,JSON.parseObject(src.toJSONString().replace(raw,write))));
        assertFalse(ProcessVersions63.sameGraph(src,JSON.parseObject(src.toJSONString().replace("%u","%25u"))));
    }
}
