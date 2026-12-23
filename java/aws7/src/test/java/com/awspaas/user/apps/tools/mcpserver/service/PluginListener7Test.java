package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginListener7Test {
    static final String ID="com.awspaas.user.apps.probe", CLASS=ID+".Plugins";
    JSONObject page=new JSONObject();
    int writes,checks;
    PluginListener7Test(){
        for(String field:List.of("appName","versionNo","buildNo","tablePrefix","parentAppId","overview","details")) page.put(field,field);
        page.put("appId",ID);page.put("pluginListener","");page.put("require",List.of());page.put("categoryVisible",true);page.put("isIconFont",false);
    }
    Map<String,Object> args(String old,String value){return Map.of("appId",ID,"expectedPluginListener",old,"pluginListener",value,"confirm","UPDATE_APP_PLUGIN_LISTENER");}
    Map<String,Object> update(Map<String,Object> input,boolean drift){
        return PluginListenerConfigSupport.update(ID,input,true,()->page,v->checks++,body->{
            writes++;page.put("pluginListener",body.getString("pluginListener"));
            if(drift)page.put("parentAppId","changed");
            return JSONObject.parseObject("{\"result\":\"ok\"}");
        });
    }
    @Test void registerThenClear(){
        assertEquals(true,update(args("",CLASS),false).get("verified"));
        assertEquals(false,update(args(CLASS,CLASS),false).get("changed"));
        assertEquals(true,update(args(CLASS,""),false).get("verified"));
        assertEquals("",page.get("pluginListener"));assertEquals(2,writes);assertEquals(1,checks);
    }
    @Test void rejectBeforeWrite(){
        for(var input:List.of(args(CLASS,""),args("",ID+".Other"),args(""," "),Map.<String,Object>of("confirm","UPDATE_APP_PLUGIN_LISTENER"),Map.<String,Object>of()))
            assertThrows(McpServiceException.class,()->update(input,false));
        page.put("appId","wrong");assertThrows(McpServiceException.class,()->update(args("",CLASS),false));assertEquals(0,writes);
        for(String allow:List.of("",ID+"x","*")) assertThrows(McpServiceException.class,()->PluginListenerConfigSupport.allow(ID,allow));
        PluginListenerConfigSupport.allow(ID,"other, "+ID);
    }
    @Test void driftIsUnknown(){var out=update(args("",CLASS),true);assertEquals(false,out.get("verified"));assertEquals("OUTCOME_UNKNOWN",out.get("status"));assertEquals(1,writes);}
}
