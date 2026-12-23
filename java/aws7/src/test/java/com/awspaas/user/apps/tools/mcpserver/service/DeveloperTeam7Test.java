package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeveloperTeam7Test {
    private final Map<String,String> before=Map.of("old","B");
    private final Map<String,String> permissions=new HashMap<>(before);
    private final AtomicInteger writes=new AtomicInteger();
    private Map<String,Object> apply(boolean created,boolean visible,Runnable write){
        var result=new HashMap<String,Object>(Map.of("appId","new","created",created,"verified",true,"status","VERIFIED"));
        return DeveloperTeam7.associate("team",before,result,()->Map.copyOf(permissions),()->{
            writes.incrementAndGet();write.run();
        },()->visible);
    }
    @Test void omittedOrInvalid(){
        assertNull(DeveloperTeam7.requested(Map.of()));
        assertEquals("awsteam",DeveloperTeam7.requested(Map.of("developerTeamId","awsteam")));
        for(String id:List.of("","  ","a,b","a/b","x".repeat(65)))
            assertThrows(McpServiceException.class,()->DeveloperTeam7.requested(Map.of("developerTeamId",id)));
    }
    @Test void requireOneValidTeam(){
        var teams=JSON.parseArray("[{id:'team',valid:true,appsPermissions:{old:'B'}}]");
        assertEquals(before,DeveloperTeam7.permissions(teams,"team"));
        assertThrows(McpServiceException.class,()->DeveloperTeam7.permissions(teams,"other"));
        teams.add(teams.get(0));assertThrows(McpServiceException.class,()->DeveloperTeam7.permissions(teams,"team"));
        teams.remove(1);teams.getJSONObject(0).put("valid",false);
        assertThrows(McpServiceException.class,()->DeveloperTeam7.permissions(teams,"team"));
    }
    @Test void appendOnceAndVerifyLostResponse(){
        var first=apply(true,true,()->{
            permissions.put("new","AB");throw new McpServiceException("TIMEOUT","test");
        });
        assertEquals(true,first.get("verified"));assertEquals(true,first.get("teamResponseUnconfirmed"));
        assertEquals("AB",first.get("developerTeamPermission"));
        assertEquals(true,apply(false,true,()->fail()).get("verified"));assertEquals(1,writes.get());
    }
    @Test void noRetroactiveGrant(){
        var r=apply(false,true,()->fail());assertEquals("EXISTING_APP_NOT_ASSIGNED",r.get("errorCode"));
        assertEquals(false,r.get("verified"));assertEquals(0,writes.get());
    }
    @Test void driftBlocksAppend(){
        permissions.put("old","A");assertEquals("TEAM_CHANGED",apply(true,true,()->fail()).get("errorCode"));
        assertEquals(0,writes.get());
    }
    @Test void requireBothReads(){
        assertEquals("TEAM_ASSIGNMENT_UNVERIFIED",apply(true,true,()->{}).get("errorCode"));
        assertEquals("MODELING_NOT_VISIBLE",apply(true,false,()->permissions.put("new","AB")).get("errorCode"));
        permissions.remove("new");
        assertEquals("TEAM_CHANGED",apply(true,true,()->permissions.remove("old")).get("errorCode"));
    }
}
