package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class FieldAccess7Test {
    @Test void isolateSameNames(){
        var fields=Map.of("AMOUNT","main","BO_COST.AMOUNT","cost","BO_SHARE.AMOUNT","share");
        var spec=JSON.parseObject("{editable:['BO_COST.AMOUNT'],hidden:['BO_SHARE.AMOUNT']}");
        var permissions=FieldAccess7.compile(fields,spec,false);
        for(Object x:permissions){JSONObject p=(JSONObject)x;
            assertEquals("cost".equals(p.getString("boDefId")),p.getBooleanValue("modify"));
            assertEquals(!"share".equals(p.getString("boDefId")),p.getBooleanValue("display"));}
        assertThrows(McpServiceException.class,()->FieldAccess7.compile(fields,spec,true));
        for(String invalid:List.of("{editable:['OTHER']}","{editable:['AMOUNT'],hidden:['AMOUNT']}","{editable:['amount','AMOUNT']}"))
            assertThrows(McpServiceException.class,()->FieldAccess7.compile(fields,JSON.parseObject(invalid),false));
    }
    @Test void nativeUploadDefaults(){
        JSONObject s=JSON.parseObject("{fileCount:'3'}");FileControl7.defaults(s);
        assertEquals("3",s.getString("fileCount"));assertEquals("10",s.getString("fileMaxSize"));assertTrue(s.getString("uploadField").contains("FILESIZE"));
    }
}
