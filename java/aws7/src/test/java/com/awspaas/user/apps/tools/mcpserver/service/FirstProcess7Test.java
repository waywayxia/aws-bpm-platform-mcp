package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FirstProcess7Test {
    @Test void platformSourceAndDestinationAreIndependent(){
        var params=ModelApplyService.skeletonRequest("demo.app","obj_first","采购申请");
        assertEquals("_platform.infra",params.get("sourceAppId"));
        assertEquals("obj_7d246f14037e4a4eb8f32bfeb108c887",params.get("sourceProcessDefId"));
        assertEquals("demo.app",params.get("appId"));
        assertEquals("obj_first",params.get("processDefId"));
        assertEquals("采购申请",params.get("processName"));
        assertEquals("",params.get("formDefId"));
    }
    @Test void twoIndependentProcessesDoNotShareGroupOrNodes(){
        JSONObject defaults=new JSONObject();
        defaults.put("processProperties","{processGroupId:'obj_old',versionStatus:0,versionNo:1}");
        JSONObject spec=JSON.parseObject("{appId:'demo.app',title:'申请',tasks:[{title:'填报',route:{type:'creator'}}]}");
        var first=ProcessDefineBuilder.build(spec,null,"obj_first",defaults).define();
        var other=ProcessDefineBuilder.build(spec,null,"obj_other",defaults).define();
        var props=JSON.parseObject(first.getString("processProperties"));
        assertEquals("obj_first",props.getString("versionId"));
        assertNotEquals("obj_old",props.getString("processGroupId"));
        assertNotEquals(props.getString("processGroupId"),JSON.parseObject(other.getString("processProperties")).getString("processGroupId"));
        assertTrue(java.util.Collections.disjoint(first.getJSONObject("elements").keySet(),other.getJSONObject("elements").keySet()));
    }
}
