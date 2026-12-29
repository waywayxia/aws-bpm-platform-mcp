package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BoImpactGuard7Test {
    private JSONObject base(){return JSON.parseObject("{forms:{f:'original'},processes:{p:'process'},windows:{w:'view'}}");}
    @Test void compareAndBlockStale(){
        var errors=new ArrayList<String>();
        BoImpactGuard7.requireSame(base(),base());
        BoImpactGuard7.compare(base(),base(),errors);
        assertTrue(errors.isEmpty());
        var changed=JSON.parseObject("{forms:{f:'new'},processes:{},windows:{w:'view',z:'other'}}");
        assertThrows(McpServiceException.class,()->BoImpactGuard7.requireSame(base(),changed));
        assertThrows(McpServiceException.class,()->BoImpactGuard7.requireSame(null,changed));
        BoImpactGuard7.compare(base(),changed,errors);
        assertEquals(List.of("BO_RELATED_DRIFT: forms/f CHANGED","BO_RELATED_DRIFT: processes/p REMOVED","BO_RELATED_DRIFT: windows/z ADDED"),errors);
    }
    @Test void boundedReport(){
        var next=base();var errors=new ArrayList<String>();
        for(int i=0;i<30;i++) next.getJSONObject("forms").put("id"+i,"private");
        BoImpactGuard7.compare(base(),next,errors);
        assertEquals(17,errors.size());assertFalse(errors.toString().contains("private"));
    }
}
