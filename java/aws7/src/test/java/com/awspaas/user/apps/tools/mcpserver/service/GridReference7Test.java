package com.awspaas.user.apps.tools.mcpserver.service;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class GridReference7Test {
    @Test void enabledOnly(){
        assertEquals("SELECT ID,SKU FROM BO_EU_X WHERE ENABLED='Y' ORDER BY SKU,ID",
            GridReference7.sql("BO_EU_X",List.of("SKU"),Map.of("enabledField","ENABLED")));
        assertThrows(McpServiceException.class,()->GridReference7.sql("BO_EU_X",List.of("SKU"),Map.of("enabledField","bad.name")));
    }
    @Test void contractAndFilters(){
        assertEquals(4,DictionaryToolSeeds.seeds().size());
        assertEquals("SELECT ID,SKU,BALANCE FROM BO_EU_X WHERE OWNER_UID='@uid' AND DEPT='@departmentId()' AND BALANCE>0 ORDER BY SKU,ID",
                GridReference7.sql("BO_EU_X",List.of("SKU","BALANCE"),Map.of("ownerField","OWNER_UID","departmentField","DEPT","positiveField","BALANCE")));
        assertThrows(McpServiceException.class,()->GridReference7.sql("BO_EU_X",List.of("SKU"),Map.of("ownerField","bad.name")));
        assertEquals("refRecord",GridReference7.button("选择","test.xml","a","分类","id").getJSONObject("op").getString("action"));
    }
}
