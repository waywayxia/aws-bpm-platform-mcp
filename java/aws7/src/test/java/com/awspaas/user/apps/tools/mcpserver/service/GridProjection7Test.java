package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GridProjection7Test {
    @Test void directAliasesAndComputedColumns() {
        var p=GridProjection7.project("SELECT * FROM (SELECT a.CODE AS K,b.NAME AS V,CONCAT(a.CODE,b.NAME) AS EXPR FROM BO_A a LEFT JOIN BO_B b ON a.ID=b.ID WHERE a.OWNER='@uid') g ORDER BY K");
        assertNotNull(p);
        assertEquals(new GridProjection7.Origin("BO_A","CODE"),p.lookup("k"));
        assertEquals(new GridProjection7.Origin("BO_B","NAME"),p.lookup("V"));
        assertNull(p.lookup("EXPR"));
    }
    @Test void noGuessing() {
        for(String sql:new String[]{"SELECT X FROM BO_A a JOIN BO_B b ON a.ID=b.ID", "SELECT X AS A,Y AS A FROM BO_A", "SELECT X FROM BO_A UNION SELECT X FROM BO_B", "SELECT X FROM BO_A WHERE X='@other'", "SELECT X FROM external_table", "SELECT X FROM BO_A; SELECT X FROM BO_B"})
            assertNull(GridProjection7.project(sql),sql);
    }
    @Test void reverseLookupUsesPhysicalColumn() {
        JSONObject m=JSON.parseObject("{tables:[{boDefId:'m',boName:'MAIN',fields:[{name:'PICK',source:{columns:[{name:'K',sourceBo:'BO_A',sourceField:'CODE',targetName:'PICK'}]}}]}]}");
        JSONObject result=new ImpactReferences7("BO_A","a","CODE").form(m,new JSONObject());
        var ref=result.getJSONArray("references").getJSONObject(0);
        assertEquals("CODE",ref.getString("column"));assertEquals("K",ref.getString("output"));
        assertNull(new ImpactReferences7("BO_A","a","K").form(m,new JSONObject()));
    }
}
