package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BoIndexes7Test {
    private JSONObject base() {
        return JSON.parseObject("{entityType:'TABLE',items:[{name:'SKU',columnType:'TEXT',persistenceType:'ENTITY'},"+
                "{name:'LOT',columnType:'TEXT',persistenceType:'ENTITY'}],indexes:[{name:'auto',type:'INDEX',items:'BINDID'}]}");
    }
    private JSONObject request(String rows) { return JSON.parseObject("{indexes:["+rows+"]}"); }
    @Test void orderedAndIdempotent() {
        JSONObject before=base(), spec=request("{fields:['lot','sku'],unique:true,comment:'批次唯一'}");
        JSONObject after=BoIndexes7.target(spec,before);
        assertEquals(1,before.getJSONArray("indexes").size());
        assertEquals("LOT,SKU",after.getJSONArray("indexes").getJSONObject(1).getString("items"));
        assertEquals(after,BoIndexes7.target(spec,after));
        BoIndexes7.verify(before,after,spec);
        after.getJSONArray("indexes").remove(0);
        assertThrows(McpServiceException.class,()->BoIndexes7.verify(before,after,spec));
    }
    @Test void invalidSpecs() {
        for (String s : new String[]{"","{fields:[]}","{fields:['ID']}","{fields:['SKU','sku']}","{fields:['X']}",
                "{fields:['SKU'],unique:'true'}","{fields:['SKU'],name:'A'}","{fields:['SKU']},{fields:['SKU']}",
                "{fields:['SKU'],unique:true},{fields:['LOT','SKU']}","{fields:['SKU DESC']}"})
            assertThrows(McpServiceException.class,()->BoIndexes7.target(request(s),base()),s);
    }
    @Test void tableOnly() {
        JSONObject spec=request("{fields:['SKU']}");
        JSONObject b=base(); b.put("entityType","VIEW");
        assertThrows(McpServiceException.class,()->BoIndexes7.target(spec,b));
        JSONObject mixed=base(); mixed.getJSONArray("items").getJSONObject(0).put("encrypt",true);
        assertThrows(McpServiceException.class,()->BoIndexes7.target(spec,mixed));
        mixed.getJSONArray("items").getJSONObject(1).put("persistenceType","VIRTUAL");
        assertThrows(McpServiceException.class,()->BoIndexes7.target(request("{fields:['LOT']}"),mixed));
        spec.put("replaceFields",true);
        assertThrows(McpServiceException.class,()->BoIndexes7.target(spec,base()));
    }
    @Test void createAndConflict() {
        JSONObject create=request("{fields:['SKU']}");
        create.put("fields",JSON.parseArray("[{name:'SKU',type:'TEXT'}]"));
        JSONObject target=BoIndexes7.target(create,null);
        assertEquals("INDEX",target.getJSONArray("indexes").getJSONObject(0).getString("type"));
        target.put("entityType","TABLE");
        assertThrows(McpServiceException.class,()->BoIndexes7.target(request("{fields:['SKU'],unique:true}"),target));
        assertThrows(McpServiceException.class,()->BoIndexes7.target(request("{fields:['SKU'],comment:'new'}"),target));
    }
}
