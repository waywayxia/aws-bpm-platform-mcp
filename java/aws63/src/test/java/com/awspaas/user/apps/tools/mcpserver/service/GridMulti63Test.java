package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GridMulti63Test {
    private static final String HTML="<html><body>[#PICK][#OTHER][#Grid1][#Actionsoft]</body></html>";
    private static final String CONFIG="{field:'PICK',grid:'BO_EU_LIST',boId:'grid-id',keyIndex:0,keyTarget:'SKU',separator:'；',pageLimit:0,columns:[{source:'CODE',target:'SKU',number:false}]}";
    private static FormScripts63.Targets targets() {
        FormScripts63.Targets t=new FormScripts63.Targets();t.fields.addAll(Arrays.asList("PICK","OTHER"));
        t.grids.put("BO_EU_LIST",Collections.singleton("SKU"));return t;
    }
    @Test void optionalByDefaultAndExplicitWhenEnabled() {
        assertFalse(GridMulti63.enabled(new JSONObject()));
        assertTrue(GridMulti63.enabled(JSON.parseObject("{multiple:true,targetGrid:'BO',uniqueField:'CODE'}")));
        for(String bad:Arrays.asList("{multiple:true}","{uniqueField:'CODE'}","{multiple:'true'}","{multiple:false,targetGrid:'BO'}"))
            assertThrows(McpServiceException.class,()->GridMulti63.enabled(JSON.parseObject(bad)));
    }
    @Test void keepsExistingEventsAndReusesTheSamePatch() {
        String old=FormScripts63.patch(HTML,JSON.parseObject("{scripts:[{id:'keep',action:'load',code:'window.example=1;'}]}"),targets(),new JSONObject());
        String next=GridMulti63.patch(old,JSON.parseObject(CONFIG),targets());
        assertEquals(5,FormScripts63.inspect(next).size());assertTrue(next.contains("window.example=1;"));
        assertEquals(next,GridMulti63.patch(next,JSON.parseObject(CONFIG),targets()));
        assertThrows(McpServiceException.class,()->GridMulti63.patch(next,JSON.parseObject(CONFIG.replace("SKU","SKU2")),targets()));
        assertThrows(McpServiceException.class,()->GridMulti63.patch(next,JSON.parseObject(CONFIG.replace("PICK","OTHER")),targets()));
    }
    @Test void missingFieldBeforeMutation() {
        assertThrows(McpServiceException.class,()->GridMulti63.patch(HTML.replace("[#PICK]",""),JSON.parseObject(CONFIG),targets()));
    }
}
