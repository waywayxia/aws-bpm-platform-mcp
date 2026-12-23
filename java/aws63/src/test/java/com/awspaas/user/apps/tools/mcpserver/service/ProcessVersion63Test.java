package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProcessVersion63Test {
    @Test void definitionIsNotTheLineage() {
        assertEquals("edit|obj_v1",ModelApplyService.editOperation(JSON.parseObject("{versionId:'obj_v1',versionNo:2}")));
        for (String invalid:new String[]{"{}","{versionId:' '}","{versionId:'a|b'}"})
            assertThrows(McpServiceException.class,()->ModelApplyService.editOperation(JSON.parseObject(invalid)));
    }
    @Test void selectByIdEvenWhenANewerDraftIsFirst() {
        JSONArray rows=JSON.parseArray("[{ID:'v2',versionStatus:0},{ID:'v1',versionStatus:'1'}]");
        assertEquals(1,ModelApplyService.versionStatusOf(rows,"v1"));
        assertEquals(0,ModelApplyService.versionStatusOf(rows,"v2"));
        assertEquals(-1,ModelApplyService.versionStatusOf(rows,"other"));
    }
    @Test void ambiguousOrInvalidResponseIsNotSuccess() {
        for(String value:new String[]{"[]","[{}]","[{ID:'v1',versionStatus:1},{ID:'v1',versionStatus:1}]",
                "[{ID:'v1',versionStatus:1.5}]","[{ID:'v1'}]","[{ID:'v2',versionStatus:1},{ID:'v1',versionStatus:'x'}]"})
            assertEquals(-1,ModelApplyService.versionStatusOf(JSON.parseArray(value),"v1"));
    }
    @Test void rejectOversizeToolDescriptionBeforeSavingSchemas() {
        String text = new String(new char[128]).replace('\0','字');
        McpConfigSeeder.checkToolText("DESCRIPTION",text,128);
        assertEquals("TOOL_TEXT_TOO_LONG",assertThrows(McpServiceException.class,
                ()->McpConfigSeeder.checkToolText("DESCRIPTION",text+"字",128)).errorCode());
    }
}
