package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class Gateway7Test {
    private static JSONObject build(String type, String extra, String child) {
        var spec = JSON.parseObject("{appId:'test',title:'费用',tasks:[{title:'发起',branch:{type:'" + type
                + "',paths:[{" + extra + "tasks:[{title:'财务'" + child + "}]},{default:true,label:'常规',tasks:[{title:'部门'}]}]}},{title:'归档'}]}");
        return ProcessDefineBuilder.build(spec, null, "obj_gw").define().getJSONObject("elements");
    }
    private static JSONObject props(JSONObject el) {
        var attr = el.getJSONArray("dataAttributes").toJavaList(JSONObject.class).stream()
                .filter(a -> "AWSProperties".equals(a.getString("name"))).findFirst().orElseThrow();
        return JSON.parseObject(ProcessDefineBuilder.urlDecode(attr.getString("value")));
    }
    @Test void gatewayDefaultsReferenceActualLinks() {
        for (String type : List.of("exclusive", "inclusive")) {
            var elements = build(type, "condition:{boName:'BO_EU_X',field:'AMOUNT',fieldTitle:'金额',op:'>=',value:'100'},", "");
            int defaults = 0;
            for (var el : elements.values().stream().map(JSONObject.class::cast).toList()) {
                if (!(type+"Gateway").equals(el.getString("name"))) continue;
                var out = props(el).getJSONArray("outgoing");
                if (out.size() == 2 || type.equals("inclusive")) {
                    String id = out.getJSONObject(out.size()-1).getString("id");
                    assertEquals(id, el.getString("defaultLine"));
                    assertEquals(id, props(el).getString("defaultSequenceFlow"));
                    assertTrue(props(elements.getJSONObject(id)).getJSONArray("conditionItem").isEmpty());
                    defaults++;
                }
                if (out.size()==2) assertEquals("金额", props(elements.getJSONObject(out.getJSONObject(0).getString("id")))
                        .getJSONArray("conditionItem").getJSONObject(0).getString("itemTitle"));
            }
            assertEquals(type.equals("inclusive") ? 2 : 1, defaults);
        }
    }
    @Test void refusesSilentRouteChanges() {
        assertThrows(McpServiceException.class, () -> build("inclusive", "default:true,", ""));
        assertThrows(McpServiceException.class, () -> build("bad", "", ""));
        assertThrows(McpServiceException.class, () -> build("parallel", "", ""));
        assertThrows(McpServiceException.class, () -> build("exclusive", "", ",branch:{paths:[]}"));
    }
}
