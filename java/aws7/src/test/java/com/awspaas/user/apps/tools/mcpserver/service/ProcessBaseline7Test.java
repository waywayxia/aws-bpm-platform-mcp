package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProcessBaseline7Test {
    @Test void orderIsNotContent() {
        JSONObject a = JSON.parseObject("{uuid:'a',elements:{n:{x:1,y:2}},page:{w:100}}", com.alibaba.fastjson.parser.Feature.OrderedField);
        JSONObject b = JSON.parseObject("{page:{w:100},elements:{n:{y:2,x:1}},uuid:'b'}", com.alibaba.fastjson.parser.Feature.OrderedField);
        String before=a.toJSONString();
        assertNotEquals(before,b.toJSONString());
        assertEquals(ModelSnapshotService.processChecksum(a),ModelSnapshotService.processChecksum(b));
        assertEquals(before,a.toJSONString());
    }

    @Test void preserveUnknownDataAndOrder() {
        JSONObject base=JSON.parseObject("{elements:{n:{uuid:'inner',rules:[1,2]}},processProperties:'raw'}");
        String expected=ModelSnapshotService.processChecksum(base);
        for(String change:new String[]{"{uuid:'other',rules:[1,2]}","{uuid:'inner',rules:[2,1]}",
                "{uuid:'inner',rules:[1,2],extra:null}","{uuid:'inner',rules:[1,2],event:'test'}"}) {
            base.getJSONObject("elements").put("n",JSON.parseObject(change));
            assertNotEquals(expected,ModelSnapshotService.processChecksum(base));
        }
    }

    @Test void verifyIncrementalTitleAndGraph() {
        JSONObject input=JSON.parseObject("{appId:'test',title:'old',formId:'f',tasks:[{title:'start'},{title:'review'}]}");
        JSONObject base=ProcessDefineBuilder.build(input,null,"obj_test").define();
        JSONObject target=(JSONObject)ModelPlanService.mergeProcessDesired(base,Map.of("title","new"));
        assertNotEquals(base.getString("processName"),target.getString("processName"));
        JSONObject copy=JSON.parseObject(target.toJSONString());
        assertTrue(ModelApplyService.metadataMatches(target,copy));
        assertFalse(ModelApplyService.metadataMatches(target,base));
        copy.getJSONObject("elements").remove(copy.getJSONObject("elements").keySet().iterator().next());
        assertFalse(ModelApplyService.metadataMatches(target,copy));
    }

    @Test void staleReleaseCannotUnlockAnotherWriter() {
        String key="PROCESS:example";
        var first=ApplyLocks.acquire(key);
        ApplyLocks.release(key,first);
        var second=ApplyLocks.acquire(key);
        try {
            ApplyLocks.release(key,first);
            assertThrows(McpServiceException.class,()->ApplyLocks.acquire(key));
        } finally { ApplyLocks.release(key,second); }
    }
}
