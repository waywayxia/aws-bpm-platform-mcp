package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.util.DBSql;
import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLObject;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.expr.SQLMethodInvokeExpr;
import com.alibaba.druid.sql.ast.expr.SQLVariantRefExpr;
import com.alibaba.druid.sql.ast.statement.SQLSelectQueryBlock;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.dialect.mysql.ast.statement.MySqlSelectQueryBlock;
import com.alibaba.druid.sql.visitor.SQLASTVisitorAdapter;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import java.sql.*;
import java.util.*;

/** Local COMMON BO views: SQL determines the schema; no table DDL or field-map save. */
final class BoViewService {
    private static final List<String> SYSTEM_TEXT=Arrays.asList("ID","ORGID","BINDID","CREATEUSER","UPDATEUSER","PROCESSDEFID");
    private static final Set<String> ALLOWED=new HashSet<>(Arrays.asList("appId","name","title","categoryName","entityType","target","viewType","viewSql"));
    private BoViewService() { }
    static boolean isView(Object requested,ModelSnapshot base){
        if(base!=null&&base.content() instanceof Map&&"VIEW".equalsIgnoreCase(ModelPlanService.text(((Map<?,?>)base.content()).get("entityType"))))return true;
        return requested instanceof Map&&"VIEW".equalsIgnoreCase(ModelPlanService.text(((Map<?,?>)requested).get("entityType")));
    }
    static JSONObject prepare(Object requested,ModelSnapshot base,boolean creating){
        JSONObject input=JSON.parseObject(JSON.toJSONString(requested));
        if(input==null)throw error("INVALID_ARGUMENT","视图参数必须是对象");
        for(String key:input.keySet())if(!ALLOWED.contains(key))throw error("BO_VIEW_INVALID_ARGUMENT","视图字段由SQL自动生成，不支持参数："+key);
        JSONObject root=base==null?new JSONObject(true):JSON.parseObject(JSON.toJSONString(base.content()));
        if(!creating&&!"VIEW".equalsIgnoreCase(root.getString("entityType")))throw error("BO_TYPE_UNSUPPORTED","不能将已有TABLE改为VIEW");
        if(input.containsKey("entityType")&&!"VIEW".equalsIgnoreCase(input.getString("entityType")))throw error("BO_TYPE_UNSUPPORTED","不能将已有VIEW改为其他类型");
        for(String key:Arrays.asList("appId","name")){
            String value=ModelPlanService.text(input.get(key));
            if(!creating&&!value.isEmpty()&&!value.equalsIgnoreCase(root.getString(key)))throw error("BO_BINDING_MISMATCH","视图更新须沿用原应用和实体名称");
            if(creating)root.put(key,value);
        }
        root.put("name",ModelPlanService.text(root.get("name")).toUpperCase(Locale.ROOT));
        if(ModelPlanService.text(root.get("appId")).isEmpty()||!root.getString("name").matches("VIEW_[A-Z0-9_]{1,115}"))throw error("INVALID_ARGUMENT","视图需要appId和完整VIEW_实体名");
        if(creating&&root.getString("name").length()>30)throw error("INVALID_ARGUMENT","平台新建视图实体名不能超过30字符");
        // An override cannot turn an existing remote/special view into a supported local COMMON view.
        if(!creating){
            String oldTarget=ModelPlanService.text(root.get("target")),oldType=ModelPlanService.text(root.get("viewType"));
            if((!oldTarget.isEmpty()&&!"_local".equals(oldTarget))||(!oldType.isEmpty()&&!"COMMON".equals(oldType)))
                throw error("BO_TYPE_UNSUPPORTED","不支持转换已有远程或特殊类型视图");
        }
        String target=input.containsKey("target")?ModelPlanService.text(input.get("target")):ModelPlanService.text(root.get("target"));
        if(!target.isEmpty()&&!"_local".equals(target))throw error("BO_TYPE_UNSUPPORTED","本接口只支持本地COMMON视图");
        String viewType=input.containsKey("viewType")?ModelPlanService.text(input.get("viewType")):ModelPlanService.text(root.get("viewType"));
        if(viewType.isEmpty())viewType="COMMON";
        if(!"COMMON".equals(viewType))throw error("BO_TYPE_UNSUPPORTED","本接口只支持viewType=COMMON");
        for(String key:Arrays.asList("title","categoryName"))if(input.containsKey(key))root.put(key,ModelPlanService.text(input.get(key)));
        if(ModelPlanService.text(root.get("title")).isEmpty())root.put("title",root.getString("name"));
        if(ModelPlanService.text(root.get("categoryName")).isEmpty())throw error("MISSING_CATEGORY_NAME","新建视图必须指定categoryName，更新可沿用原分类");
        root.put("entityType","VIEW");root.put("target",creating?"_local":ModelPlanService.text(root.get("target")));root.put("viewType",viewType);
        String sql=input.containsKey("viewSql")?ModelPlanService.text(input.get("viewSql")):ModelPlanService.text(root.get("viewSql"));
        sql=validatedSql(sql);root.put("viewSql",sql);
        JSONArray columns=inspect(sql);root.put("viewColumns",columns);
        JSONArray items=new JSONArray();Map<String,JSONObject> prior=new HashMap<>();JSONArray old=root.getJSONArray("items");
        if(old!=null)for(Object item:old){JSONObject field=(JSONObject)item;prior.put(field.getString("name").toUpperCase(Locale.ROOT),field);}
        for(Object value:columns){JSONObject col=(JSONObject)value;String name=col.getString("name");JSONObject field=prior.containsKey(name)?JSON.parseObject(prior.get(name).toJSONString()):new JSONObject(true);
            field.put("name",name);if(!field.containsKey("title"))field.put("title",name);field.put("columnType",col.getString("type"));field.put("length",col.getString("length"));items.add(field);
        }
        root.put("items",items);return root;
    }
    static void checkSource(JSONObject desired){
        JSONArray actual=inspect(desired.getString("viewSql"));
        if(!ModelSnapshotService.checksum(actual).equals(ModelSnapshotService.checksum(desired.getJSONArray("viewColumns"))))throw error("STALE_BASELINE","视图SQL的来源字段结构已变化，请重新生成计划");
    }
    static void requirePhysicalNameAvailable(String name){
        try(Connection c=DBSql.open()){
            for(String pattern:Arrays.asList(name,name.toLowerCase(Locale.ROOT))){
                try(ResultSet rows=c.getMetaData().getTables(c.getCatalog(),null,pattern,null)){
                    while(rows.next())if(name.equalsIgnoreCase(rows.getString("TABLE_NAME")))throw error("MODEL_ALREADY_EXISTS","数据库已存在同名实体，不能以CREATE覆盖："+name);
                }
            }
        }catch(McpServiceException e){throw e;}catch(SQLException e){throw new McpServiceException("BO_VIEW_METADATA_FAILED","无法确认视图名称是否空闲",e);}
    }
    static String entitySuffix(String name,String prefix){
        String head="VIEW_"+prefix.toUpperCase(Locale.ROOT)+"_";
        if(!name.startsWith(head)||name.length()==head.length())throw error("INVALID_ARGUMENT","视图名称必须以"+head+"开头");
        return name.substring(head.length());
    }
    static String validatedSql(String sql){
        String value=sql==null?"":sql.trim();if(value.endsWith(";"))value=value.substring(0,value.length()-1).trim();
        if(value.isEmpty()||value.length()>200000)throw error("BO_VIEW_INVALID_SQL","viewSql必填，长度不能超过200000");
        try{
            List<SQLStatement> statements=SQLUtils.parseStatements(value,"mysql");
            if(statements.size()!=1||!(statements.get(0)instanceof SQLSelectStatement))throw error("BO_VIEW_INVALID_SQL","viewSql只允许一条SELECT或UNION查询");
            statements.get(0).accept(new SQLASTVisitorAdapter(){
                @Override public void preVisit(SQLObject node){
                    if(node instanceof SQLSelectQueryBlock){SQLSelectQueryBlock q=(SQLSelectQueryBlock)node;if(q.getInto()!=null||q.isForUpdate())throw error("BO_VIEW_INVALID_SQL","视图SQL不能包含INTO或锁定子句");}
                    if(node instanceof MySqlSelectQueryBlock&&((MySqlSelectQueryBlock)node).isLockInShareMode())throw error("BO_VIEW_INVALID_SQL","视图SQL不能锁定数据");
                    if(node instanceof SQLVariantRefExpr)throw error("BO_VIEW_INVALID_SQL","视图SQL不能包含变量或参数占位符");
                    if(node instanceof SQLMethodInvokeExpr){String fn=((SQLMethodInvokeExpr)node).getMethodName().toLowerCase(Locale.ROOT);if(Arrays.asList("sleep","benchmark","load_file","get_lock","release_lock").contains(fn))throw error("BO_VIEW_INVALID_SQL","视图SQL包含不支持的函数");}
                }
            });
            // Serialise the checked AST: comments or a trailing delimiter cannot hide a second statement.
            return SQLUtils.toSQLString(statements.get(0),"mysql");
        }catch(McpServiceException e){throw e;}catch(RuntimeException e){throw error("BO_VIEW_INVALID_SQL","无法解析viewSql，请检查SELECT语法");}
    }
    static JSONArray inspect(String sql){
        try(Connection c=DBSql.open();PreparedStatement p=c.prepareStatement("SELECT * FROM ("+sql+") MCP_VIEW_SCHEMA WHERE 1=0")){
            p.setQueryTimeout(15);p.setMaxRows(1);
            try(ResultSet rs=p.executeQuery()){return columns(rs.getMetaData());}
        }catch(McpServiceException e){throw e;}catch(Exception e){throw new McpServiceException("BO_VIEW_SQL_INVALID","无法读取SQL结果字段，请核对来源表、别名及权限",e);}
    }
    static JSONArray columns(ResultSetMetaData m)throws SQLException{
        JSONArray cols=new JSONArray();Set<String> names=new HashSet<>();Map<String,JSONObject> byName=new HashMap<>();
        for(int i=1;i<=m.getColumnCount();i++){
            String name=m.getColumnLabel(i).toUpperCase(Locale.ROOT);if(!name.matches("[A-Z][A-Z0-9_]{0,127}")||!names.add(name))throw error("BO_VIEW_COLUMNS_INVALID","结果字段需为不重复的标识符，请使用显式AS别名："+name);
            String type=type(m.getColumnType(i)),length=String.valueOf(m.getPrecision(i));if("NUMBER".equals(type)&&m.getScale(i)>0)length+=","+m.getScale(i);
            JSONObject col=new JSONObject(true);col.put("name",name);col.put("type",type);col.put("length",length);cols.add(col);byName.put(name,col);
        }
        for(String name:SYSTEM_TEXT){JSONObject col=byName.get(name);if(col==null||!"TEXT".equals(col.getString("type")))throw error("BO_VIEW_COLUMNS_INVALID","SQL缺少平台公共文本字段或类型不符："+name);}
        for(String name:Arrays.asList("CREATEDATE","UPDATEDATE")){JSONObject col=byName.get(name);if(col==null||!"DATE".equals(col.getString("type")))throw error("BO_VIEW_COLUMNS_INVALID","SQL缺少平台公共日期字段或类型不符："+name);}
        if(!byName.containsKey("ISEND")||!"NUMBER".equals(byName.get("ISEND").getString("type")))throw error("BO_VIEW_COLUMNS_INVALID","SQL缺少平台公共数值字段ISEND");
        return cols;
    }
    private static String type(int jdbc){
        switch(jdbc){case Types.DATE:case Types.TIME:case Types.TIMESTAMP:return "DATE";
            case Types.DECIMAL:case Types.NUMERIC:case Types.BIGINT:case Types.INTEGER:case Types.SMALLINT:case Types.FLOAT:case Types.DOUBLE:return "NUMBER";
            default:return "TEXT";}
    }
    static boolean verify(JSONObject expected,JSONObject observed,List<String> errors){
        ReadbackReport report=new ReadbackReport("BO_VIEW",errors);
        for(String key:Arrays.asList("name","title","appId","categoryName","entityType","viewType"))report.check(key,expected.get(key),observed.get(key));
        report.check("viewSql",validatedSql(expected.getString("viewSql")),validatedSql(observed.getString("viewSql")));
        report.check("target",ModelPlanService.text(expected.get("target")).replace("_local",""),ModelPlanService.text(observed.get("target")).replace("_local",""));
        JSONArray planned=expected.getJSONArray("viewColumns"),items=observed.getJSONArray("items");
        report.check("columns.count",planned.size(),items.size());
        for(int i=0;i<Math.min(planned.size(),items.size());i++){
            JSONObject a=planned.getJSONObject(i),b=items.getJSONObject(i);report.check("columns["+i+"].name",a.get("name"),b.get("name"));report.check("columns["+i+"].type",a.get("type"),b.get("columnType"));
        }
        try{report.check("physicalColumns",ModelSnapshotService.checksum(planned),ModelSnapshotService.checksum(inspect("SELECT * FROM "+expected.getString("name"))));}
        catch(McpServiceException e){errors.add(e.errorCode()+": "+e.getMessage());return false;}
        return report.verified();
    }
    private static McpServiceException error(String code,String message){return new McpServiceException(code,message);}
}
