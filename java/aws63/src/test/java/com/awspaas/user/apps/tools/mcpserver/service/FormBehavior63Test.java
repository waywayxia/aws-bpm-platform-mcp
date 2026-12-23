package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FormBehavior63Test {
    private static final String HTML="<html><body>[#A][#B][#C][#Grid1][#Actionsoft]</body></html>";
    private static final String REQUEST="{when:{field:'A',equals:'ASSET'},then:{show:['B'],required:['B'],readonly:['C']},else:{hide:['B'],clear:['B']}}";
    private static FormRules63.Binding main(String raw) {
        FormRules63.Binding m=new FormRules63.Binding("m","BO_MAIN",raw,false);
        for(String f:Arrays.asList("A","B","C")) {m.types.put(f,"TEXT");m.components.put(f,"AWSUI.Text");}
        m.components.put("A","AWSUI.ComboBox");return m;
    }
    private static FormUpdateService.Prepared plan(String config, String raw, String html) {
        FormRules63.Binding grid=new FormRules63.Binding("g","BO_GRID","",true);grid.types.put("QTY","NUMBER");
        return FormBehavior63.prepare(Arrays.asList(main(raw),grid),JSON.parseObject(config),html);
    }
    @Test void compileBothAndReapply() {
        FormUpdateService.Prepared first=plan(REQUEST,"",HTML);
        JSONObject patch=first.spec.getJSONObject("rulePatch");
        assertEquals(3,patch.getIntValue("added"));
        assertEquals(2,FormUpdateService.changes(first.spec).size());
        assertEquals(2,first.spec.getJSONArray("managedScripts").size());
        String doc=patch.getString("document");
        assertEquals("!=",JSON.parseObject(doc).getJSONArray("displayRule").getJSONObject(0).getJSONArray("expressions").getJSONObject(0).getString("juge"));
        assertTrue(FormUpdateService.changes(plan(REQUEST,doc,first.after).spec).isEmpty());
        assertEquals(1,FormUpdateService.changes(plan(REQUEST,doc,HTML).spec).size());
        assertThrows(McpServiceException.class,()->plan(REQUEST.replace("clear:['B']","clear:['C']"),doc,first.after));
    }
    @Test void onlyExplicitClearCreatesScript() {
        FormUpdateService.Prepared plain=plan(REQUEST.replace(",clear:['B']",""),"",HTML);
        assertEquals(HTML,plain.after);assertFalse(plain.spec.containsKey("managedScripts"));
        FormUpdateService.Prepared clear=plan("{when:{field:'A',equals:'X'},then:{clear:['B']}}","",HTML);
        assertFalse(clear.spec.containsKey("rulePatch"));assertTrue(clear.after.contains("el.readOnly"));
    }
    @Test void preserveGridEvents() {
        FormScripts63.Targets t=new FormScripts63.Targets();t.grids.put("BO_GRID",Collections.singleton("QTY"));
        String prior=FormScripts63.patch(HTML,JSON.parseObject("{scripts:[{id:'keeper',action:'afteredit',target:{type:'GRID_FIELD',boName:'BO_GRID',fieldName:'QTY'},code:'return true;'}]}"),t,new JSONObject());
        assertEquals(3,FormScripts63.inspect(plan(REQUEST,"",prior).after).size());
    }
    @Test void invalidBehavior() {
        for(String bad:Arrays.asList("{}",REQUEST.replace("ASSET","@formula"),REQUEST.replace("ASSET","empty"),
            REQUEST.replace("'C'","'Z'"),REQUEST.replace("'C'","'A'"),REQUEST.replace("'C'","'B'"),
            REQUEST.replace("show:","hide:"),REQUEST.replace("clear:","erase:"),REQUEST.replace("'C'","'C','C'"),
            REQUEST.replace("hide:","show:"),REQUEST.replace("then:","other:")))
            assertThrows(McpServiceException.class,()->plan(bad,"",HTML),bad);
        FormRules63.Binding m=main("");m.multi.add("A");
        assertThrows(McpServiceException.class,()->FormBehavior63.prepare(Collections.singletonList(m),JSON.parseObject(REQUEST),HTML));
    }
}
