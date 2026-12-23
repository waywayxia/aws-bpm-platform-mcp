package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.model.*;
import com.awspaas.user.apps.tools.mcpserver.service.McpConfigSeeder.ToolSeed;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ToolSyncTest {
    static final String YES="SYNC_SELECTED_TOOLS";
    static ToolSeed seed(String code,String text) {
        return new ToolSeed(code,code,1,true,false,text,"{\"type\":\"object\"}","{\"type\":\"object\"}");
    }
    static McpCapabilitySnapshot snapshot(List<McpCapabilityDefinition> list) {
        return new McpCapabilitySnapshot("r","b","v1","",list);
    }
    @Test void actualCatalogAndRepeatPreview() {
        var seeds=McpConfigSeeder.seeds();
        var all=seeds.stream().map(s->ToolSync.desired(s,null)).toList();
        var before=snapshot(all.stream().filter(d->!d.actionCode().equals("diagnostic.transaction.snapshot")).toList());
        var p=ToolSync.plan(before,Map.of(),seeds);
        assertEquals(List.of("diagnostic.transaction.snapshot"),p.added());
        assertEquals(p.id(),ToolSync.plan(before,Map.of(),McpConfigSeeder.seeds()).id());
        assertTrue(p.changed().isEmpty());
        var after=ToolSync.project(before,p,p.select(p.id(),p.added().get(0),YES));
        assertEquals(all.size(),after.capabilities().size());
        assertTrue(ToolSync.plan(after,Map.of(),seeds).added().isEmpty());
    }
    @Test void preserveCustomAndDisabled() {
        var s=snapshot(List.of(ToolSync.desired(seed("custom","local"),null)));
        var p=ToolSync.plan(s,Map.of("off","off"),List.of(seed("off","off"),seed("add","new")));
        assertEquals(Set.of("custom"),p.onlyPublished());
        assertEquals(List.of("add"),p.added());
        for(String codes:List.of("off","custom","","add,add","add,custom"))
            assertThrows(McpServiceException.class,()->p.select(p.id(),codes,YES));
        assertThrows(McpServiceException.class,()->p.select(p.id(),"add",""));
        assertThrows(McpServiceException.class,()->p.select("old","add",YES));
        assertSame(s.capabilities().get(0),ToolSync.project(s,p,p.select(p.id(),"add",YES)).findByActionCode("custom"));
    }
    @Test void updatesKeepLocalPolicyAndDetectDrift() {
        var d=ToolSync.desired(seed("a","old"),null);
        var row=new McpCapabilityDefinition("id","b","a","a","old","4",true,d.inputSchema(),d.outputSchema(),true,false,false,false,"perm",17,63,1);
        var s=snapshot(List.of(row));
        var p=ToolSync.plan(s,Map.of(),List.of(seed("a","new"),seed("b","new")));
        assertEquals(List.of("description"),p.changed().get("a"));
        var after=ToolSync.project(s,p,p.select(p.id(),"a",YES));
        assertNull(after.findByActionCode("b"));
        var edited=after.findByActionCode("a");
        assertEquals("perm",edited.permissionCode()); assertEquals(63,edited.timeoutSeconds());
        assertEquals(17,edited.maxPageSize()); assertEquals("4",edited.version());
        assertNotEquals(p.id(),ToolSync.plan(after,Map.of(),List.of(seed("a","new"),seed("b","new"))).id());
        assertNotEquals(p.id(),ToolSync.plan(s,Map.of(),List.of(seed("a","changed"),seed("b","new"))).id());
    }
    @Test void conflict() {
        var s=snapshot(List.of()); var a=seed("a","abc");
        assertThrows(McpServiceException.class,()->ToolSync.plan(s,Map.of(),List.of(a,a)));
        var p=ToolSync.plan(s,Map.of("off","a"),List.of(a));
        assertThrows(McpServiceException.class,()->ToolSync.project(s,p,List.of(a)));
    }
}
