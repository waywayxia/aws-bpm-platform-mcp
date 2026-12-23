package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class Collaboration63Test {
    @Test void fixed() {
        assertEquals("a b",Collaboration63.fixedUsers(JSON.parseObject("{users:['a','b']}")));
        for(String value:new String[]{"{}","{users:[]}","{users:['a b']}","{users:['a','a']}","{users:['']}","{users:[null]}"})
            assertThrows(McpServiceException.class,()->Collaboration63.fixedUsers(JSON.parseObject(value)));
    }
    @Test void classicDialogDefaults() {
        JSONObject result=JSON.parseObject("{dynamicBehaviorType:' 0',isDelegateTask:true}");
        Collaboration63.apply(new JSONObject(),result);
        JSONObject address=JSON.parseObject(new String(Base64.getDecoder().decode(result.getString("addressConfig")), StandardCharsets.UTF_8));
        assertTrue(address.getString("forRange").contains("adr_del"));
        assertNotNull(address.getJSONObject("filter").getJSONObject("addressSetting"));
        assertEquals(" 0",result.getString("dynamicBehaviorType"));assertTrue(result.getBooleanValue("isDelegateTask"));
    }
    @Test void explicitFlags() {
        JSONObject result=new JSONObject();
        Collaboration63.apply(JSON.parseObject("{sign:'parallel',collaboration:{addSign:true,manageParticipants:true}}"),result);
        assertEquals(" 2",result.getString("dynamicBehaviorType"));assertFalse(result.getBooleanValue("isDelegateTask"));
        assertEquals(true,result.get("addUser"));assertEquals(true,result.get("isRemoveUser"));
    }
    @Test void rejectAmbiguity() {
        for(String spec:new String[]{"{collaboration:{}}","{collaboration:{transfer:1}}","{collaboration:{manageParticipants:true}}","{collaboration:{transfer:true},dynamicBehaviorType:' 2'}","{collaboration:{transfer:true},signalWait:{}}"})
            assertThrows(McpServiceException.class,()->Collaboration63.validate(JSON.parseObject(spec)));
    }
}
