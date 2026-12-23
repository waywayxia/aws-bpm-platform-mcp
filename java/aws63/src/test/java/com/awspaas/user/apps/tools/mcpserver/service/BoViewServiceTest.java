package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import org.junit.jupiter.api.Test;
import javax.sql.rowset.RowSetMetaDataImpl;
import java.sql.Types;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

final class BoViewServiceTest {
    @Test void allowsJoinUnionAndOptionalTrailingDelimiter(){
        for(String sql:Arrays.asList(
                "SELECT A.ID, B.REQNO FROM BO_EU_A A INNER JOIN BO_EU_B B ON A.BINDID=B.BINDID",
                "SELECT ID FROM BO_EU_A UNION ALL SELECT ID FROM BO_EU_B;",
                "SELECT A.* FROM BO_EU_A A LEFT JOIN (SELECT BINDID FROM BO_EU_B UNION ALL SELECT BINDID FROM BO_EU_C) B ON A.BINDID=B.BINDID")){
            String canonical=BoViewService.validatedSql(sql);assertTrue(canonical.startsWith("SELECT"));assertEquals(canonical,BoViewService.validatedSql(canonical));
        }
    }
    @Test void rejectsWritesMultipleStatementsSideEffectsVariablesAndLocks(){
        for(String sql:Arrays.asList("", "DELETE FROM BO_EU_A", "CREATE VIEW V AS SELECT * FROM BO_EU_A", "SELECT * FROM BO_EU_A;DROP TABLE BO_EU_A", "SELECT * INTO OUTFILE '/tmp/file' FROM BO_EU_A", "SELECT * FROM BO_EU_A FOR UPDATE", "SELECT * FROM BO_EU_A LOCK IN SHARE MODE", "SELECT @value FROM BO_EU_A", "SELECT SLEEP(2) FROM BO_EU_A", "SELECT BENCHMARK(1000,1) FROM BO_EU_A", "SELECT LOAD_FILE('/etc/passwd') FROM BO_EU_A", "SELECT * FROM BO_EU_A WHERE ID=?")){
            assertThrows(McpServiceException.class,()->BoViewService.validatedSql(sql),sql);
        }
    }
    @Test void suffixUsesActualAppPrefixAndCannotRenameOtherApps(){
        assertEquals("MCP_VIEW_TEST",BoViewService.entitySuffix("VIEW_EU_MCP_VIEW_TEST","EU"));
        assertThrows(McpServiceException.class,()->BoViewService.entitySuffix("VIEW_OTHER_MCP_TEST","EU"));
        assertThrows(McpServiceException.class,()->BoViewService.entitySuffix("VIEW_EU_","EU"));
    }
    @Test void derivesNamesTypesLengthsAndScaleWithAllPlatformColumns()throws Exception{
        RowSetMetaDataImpl meta=metadata();JSONArray cols=BoViewService.columns(meta);
        assertEquals(10,cols.size());assertEquals("ID",cols.getJSONObject(0).getString("name"));assertEquals("TEXT",cols.getJSONObject(0).getString("type"));
        assertEquals("DATE",cols.getJSONObject(3).getString("type"));assertEquals("NUMBER",cols.getJSONObject(8).getString("type"));assertEquals("18,2",cols.getJSONObject(9).getString("length"));
    }
    @Test void rejectsMissingDuplicateInvalidAliasesAndWrongSystemTypes()throws Exception{
        RowSetMetaDataImpl missing=metadata();missing.setColumnLabel(1,"OTHER");assertThrows(McpServiceException.class,()->BoViewService.columns(missing));
        RowSetMetaDataImpl duplicate=metadata();duplicate.setColumnLabel(10,"id");assertThrows(McpServiceException.class,()->BoViewService.columns(duplicate));
        RowSetMetaDataImpl alias=metadata();alias.setColumnLabel(10,"amount + tax");assertThrows(McpServiceException.class,()->BoViewService.columns(alias));
        RowSetMetaDataImpl id=metadata();id.setColumnType(1,Types.INTEGER);assertThrows(McpServiceException.class,()->BoViewService.columns(id));
        RowSetMetaDataImpl date=metadata();date.setColumnType(4,Types.VARCHAR);assertThrows(McpServiceException.class,()->BoViewService.columns(date));
        RowSetMetaDataImpl end=metadata();end.setColumnType(9,Types.VARCHAR);assertThrows(McpServiceException.class,()->BoViewService.columns(end));
    }
    @Test void rejectsConvertingExistingRemoteOrSpecialViewsBeforeSqlInspection(){
        for(String[] pair:Arrays.asList(new String[]{"remote-db","COMMON"},new String[]{"_local","SPECIAL"})){
            com.alibaba.fastjson.JSONObject content=new com.alibaba.fastjson.JSONObject();
            content.put("appId","com.example.app");content.put("name","VIEW_EU_TEST");content.put("entityType","VIEW");content.put("target",pair[0]);content.put("viewType",pair[1]);
            com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot base=new com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot("BO","id","VIEW_EU_TEST","json","","",content,null,"");
            com.alibaba.fastjson.JSONObject patch=new com.alibaba.fastjson.JSONObject();patch.put("target","_local");patch.put("viewType","COMMON");patch.put("viewSql","SELECT * FROM BO_EU_TEST");
            assertThrows(McpServiceException.class,()->BoViewService.prepare(patch,base,false));
        }
    }
    @Test void rejectsUnknownFieldPatchesAndOverlongCreateNamesBeforeSqlInspection(){
        com.alibaba.fastjson.JSONObject patch=new com.alibaba.fastjson.JSONObject();patch.put("fields",new com.alibaba.fastjson.JSONArray());
        assertThrows(McpServiceException.class,()->BoViewService.prepare(patch,null,true));
        patch.clear();patch.put("name","VIEW_EU_TOO_LONG_ENTITY_NAME_20261210");patch.put("appId","com.example.app");patch.put("entityType","VIEW");
        assertThrows(McpServiceException.class,()->BoViewService.prepare(patch,null,true));
    }
    private RowSetMetaDataImpl metadata()throws Exception{
        String[] names={"id","ORGID","BINDID","CREATEDATE","CREATEUSER","UPDATEDATE","UPDATEUSER","PROCESSDEFID","ISEND","AMOUNT"};
        RowSetMetaDataImpl m=new RowSetMetaDataImpl();m.setColumnCount(names.length);
        for(int i=1;i<=names.length;i++){m.setColumnLabel(i,names[i-1]);m.setColumnName(i,names[i-1]);m.setPrecision(i,36);m.setColumnType(i,Types.VARCHAR);}
        m.setColumnType(4,Types.TIMESTAMP);m.setColumnType(6,Types.DATE);m.setColumnType(9,Types.INTEGER);m.setPrecision(9,1);m.setColumnType(10,Types.DECIMAL);m.setPrecision(10,18);m.setScale(10,2);return m;
    }
}
