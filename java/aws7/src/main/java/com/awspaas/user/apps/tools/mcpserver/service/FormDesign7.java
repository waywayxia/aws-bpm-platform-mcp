package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import java.util.function.BiFunction;
import java.util.regex.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph7.*;
import static com.awspaas.user.apps.tools.mcpserver.service.FormDescribe7.issue;

/** Projection of one designer response. Never evaluate rules or expose executable payloads. */
final class FormDesign7 {
    private final Map<String,JSONObject> bos;
    private final BiFunction<String,String,JSONObject> readDictionary;
    private final Map<String,JSONObject> dictionaries=new HashMap<>();
    private final Map<String,String> placement=new LinkedHashMap<>();
    private final Map<String,JSONObject> targets=new HashMap<>();
    private final Set<String> ambiguous=new HashSet<>();
    private final JSONArray issues=new JSONArray(), tables=new JSONArray(), rules=new JSONArray();
    private final JSONArray scripts=new JSONArray(), bindings=new JSONArray();
    private String app, fid;
    private int layoutCount;
    private final ImpactReferences7 impact;

    FormDesign7(Map<String,JSONObject> bos,BiFunction<String,String,JSONObject> reader) {
        this(bos,reader,null);
    }
    FormDesign7(Map<String,JSONObject> bos,BiFunction<String,String,JSONObject> reader,ImpactReferences7 impact) {
        this.impact=impact;
        this.bos=bos;this.readDictionary=reader;
    }

    JSONObject describe(JSONObject fc,String appId) {
        app=appId;fid=text(fc,"id");
        table(fc,false);
        for (Object raw:array(fc,"grids")) table((JSONObject)raw,true);
        JSONObject embedded=fc.getJSONObject("fieldGrids");
        if (embedded!=null) for (String key:new TreeSet<>(embedded.keySet())) {
            if (embedded.get(key) instanceof JSONObject grid) table(grid,true);
            else issue(issues,"UNRESOLVED_GRID",key,"字段子表格式无法解析");
        }
        Set<String> seen=new HashSet<>();
        JSONArray layout=layout(array(fc,"layout"),seen,0);
        for (var entry:placement.entrySet()) if (!seen.contains(entry.getKey()))
            issue(issues,"NOT_IN_LAYOUT",entry.getValue(),"PC 布局树未定位该项，请核对容器及隐藏字段");
        Object containers=fc.get("containers");
        if (containers instanceof Map<?,?> m && !m.isEmpty() || containers instanceof List<?> l && !l.isEmpty())
            issue(issues,"CONTAINER_LAYOUT",fid,"有独立容器配置，仅递归解析 layout.children");
        events(fc);
        JSONObject result=new JSONObject(true);
        result.put("tables",tables);result.put("layout",layout);result.put("rules",rules);
        result.put("scripts",scripts);result.put("bindings",bindings);result.put("issues",issues);
        return result;
    }

    private void bind(String bo,String key,String type,String name) {
        if (bo.isBlank() || key.isBlank()) {issue(issues,"MISSING_TARGET_ID",name,"缺少事件目标原生 ID");return;}
        String id=bo+":"+key;
        JSONObject ref=new JSONObject(true);ref.put("type",type);ref.put("target",name);
        if (targets.putIfAbsent(id,ref)!=null) {
            ambiguous.add(id);issue(issues,"AMBIGUOUS_TARGET",name,"同一 BO 下的事件目标不唯一");
        }
    }

    private void table(JSONObject config,boolean grid) {
        if (tables.size()>=100) throw large();
        String bid=text(config,"boDefId"),name=text(config,"boDefName"),item=text(config,grid?"id":"formItemDefId");
        JSONObject table=pick(config,"boDefId","boTitle","pageLimit","pageModel");
        table.put("boName",name);table.put("itemId",item);table.put("grid",grid);tables.add(table);
        JSONObject bo=bos.get(bid);
        Map<String,JSONObject> definitions=new LinkedHashMap<>();
        if (bo==null) issue(issues,"MISSING_BO",name,"表单项没有匹配到已绑定 BO 元数据");
        else {
            if (!name.equals(text(bo,"name"))) issue(issues,"BO_NAME_MISMATCH",name,"设计器表名与 BO 元数据不一致");
            for(Object raw:array(bo,"items")) if (raw instanceof JSONObject col) definitions.put(text(col,"name"),col);
        }
        bind(bid,"actions",grid?"GRID":"FORM",name);
        if (grid) {
            if (!item.isBlank() && placement.put(item,name)!=null)
                issue(issues,"DUPLICATE_LAYOUT_ID",name,"多个字段或子表使用同一布局 ID");
            JSONObject settings=obj(config,"gridSetting");
            table.put("gridOptions",pick(settings,"componentId","title","isSave","isAutoAddRow","freezeCols","displayTitle"));
            JSONArray buttons=new JSONArray();table.put("buttons",buttons);
            for (Object raw:array(settings,"customButtons")) if (raw instanceof JSONObject button) {
                buttons.add(pick(button,"id","btnName"));
                if (!text(button,"id").isEmpty()) bind(bid,"actions__button__"+text(button,"id"),"GRID_BUTTON",name+"."+text(button,"btnName"));
            }
        }
        JSONArray fields=new JSONArray();table.put("fields",fields);
        Set<String> names=new HashSet<>();
        for (Object raw:array(config,grid?"columnModel":"fields")) {
            if (!(raw instanceof JSONObject col) || col.getBooleanValue("isSysField")) continue;
            String field=text(col,"fieldName"),id=text(col,"id"),ref=name+"."+field;
            if (!names.add(field)) issue(issues,"DUPLICATE_FIELD",ref,"同一表内重复字段");
            JSONObject def=definitions.get(field);
            if (bo!=null && def==null) issue(issues,"UNKNOWN_FIELD",ref,"字段不在当前 BO 定义中");
            JSONObject f=pick(col,"id","label","componentId","fieldType","fieldLength","editable","isHidden");
            f.put("name",field);if (def!=null) f.put("boTitle",text(def,"title"));
            JSONObject security=obj(col,"security");
            for (String flag:List.of("display","required","readonly")) {
                Object value=security.containsKey(flag)?security.get(flag):col.get("display".equals(flag)?"isDisplay":flag);
                if (value instanceof Boolean) f.put(flag,value);
            }
            if (!grid && !id.isBlank() && placement.put(id,ref)!=null)
                issue(issues,"DUPLICATE_LAYOUT_ID",ref,"多个字段或子表使用同一布局 ID");
            bind(bid,id,grid?"GRID_FIELD":"FIELD",ref);
            source(col,f,ref,bid,definitions.keySet());fields.add(f);
        }
        for (String key:definitions.keySet()) if (!names.contains(key))
            issue(issues,"BO_FIELD_NOT_LISTED",name+"."+key,"BO 字段未出现在设计器业务列清单中");
        summarizeRules(config,name);
    }

    private static JSONObject obj(JSONObject parent,String key) {
        JSONObject v=object(parent.get(key));return v==null?new JSONObject():v;
    }
    private void source(JSONObject col,JSONObject field,String ref,String bid,Set<String> fields) {
        JSONObject settings=obj(col,"componentSetting"),ds=obj(settings,"dataSource");
        String type=text(ds,"type");
        if (!"AWSUI.GridDictionary".equals(text(col,"componentId"))) {
            if (!type.isEmpty()) {
                field.put("source",pick(ds,"type","dictAppId","keydict"));
                if (!Set.of("KEYDICT","NORMAL").contains(type)) issue(issues,"SOURCE_TYPE_ONLY",ref,"仅识别数据源类型，未解析取数配置");
            }
            return;
        }
        JSONObject info=obj(settings,"dictionaryNameInfo");
        String file=text(settings,"dictionryName"),owner=text(info,"appId");
        if (owner.isEmpty()) owner=app;
        JSONObject src=new JSONObject(true);src.put("type","GRID_DICTIONARY");field.put("source",src);
        if (!owner.equals(app) || !file.matches("[A-Za-z0-9_-]{1,128}\\.xml")) {
            issue(issues,"UNRESOLVED_DICTIONARY",ref,"仅回读本应用且有明确文件名的网格字典");return;
        }
        src.put("file",file);
        if (!dictionaries.containsKey(file)) {
            if (dictionaries.size()>=16) {issue(issues,"DICTIONARY_LIMIT",ref,"最多查询 16 份字典元数据");return;}
            try { dictionaries.put(file,readDictionary.apply(owner,file)); }
            catch (McpServiceException ex) {
                if ("FORBIDDEN".equals(ex.errorCode())) throw ex;
                dictionaries.put(file,null);
            }
        }
        JSONObject dict=dictionaries.get(file);
        if (dict==null || !owner.equals(text(dict,"appId")) || !file.equals(text(dict,"id")+".xml")) {
            issue(issues,"UNRESOLVED_DICTIONARY",ref,"未读取到匹配的字典定义");return;
        }
        JSONObject target=obj(obj(dict,"targetSourceConfig"),"formSourceSetting");
        if (!fid.equals(text(target,"formID")) || !bid.equals(text(target,"id"))) {
            issue(issues,"DICTIONARY_TARGET_MISMATCH",ref,"字典目标与本表单或 BO 不一致，不推断回填");return;
        }
        src.putAll(pick(dict,"dictTitle","page","isPaging"));
        JSONObject dataSource=obj(dict,"dataSourceConfig");src.put("sourceType",text(dataSource,"dataSourceType"));
        JSONObject settingsSql=obj(dataSource,"sqlDataSetting");
        String sql=text(settingsSql,"sql");
        GridProjection7.Projection projection=null;
        if (!sql.isEmpty()) {
            src.put("sqlChecksum",ModelSnapshotService.checksum(sql));
            Matcher simple=SIMPLE_SQL.matcher(sql);
            boolean local="local".equals(text(settingsSql,"type")) && "AWSDBData".equals(text(settingsSql,"value"));
            boolean legacy=text(settingsSql,"type").isEmpty() && text(settingsSql,"value").isEmpty();
            if ((legacy || local) && simple.matches() && ImpactReferences7.directProjection(sql)) {
                src.put("sourceBo",simple.group(1));
            } else {
                if (local && "sqlDataSource".equals(text(dataSource,"dataSourceType")))
                    projection=GridProjection7.project(sql);
                // Predicate and expression dependencies remain review leads.
                if (impact!=null && impact.mentionsBo(sql) && (impact.whole || impact.mentions(sql) || sql.contains("*")))
                    src.put("sqlReview",true);
            }
        }
        JSONArray columns=new JSONArray();src.put("columns",columns);
        int traced=0;
        for (Object raw:array(dict,"columnFields")) if (raw instanceof JSONObject column) {
            String dest=text(column,"targetName");
            JSONObject mapping=pick(column,"name","targetName","title","hidden","filter");
            if (projection!=null) {
                var origin=projection.lookup(text(column,"name"));
                if (origin!=null) {
                    mapping.put("sourceBo",origin.table());mapping.put("sourceField",origin.field());traced++;
                }
            }
            columns.add(mapping);
            if (!dest.isEmpty() && !fields.contains(dest)) issue(issues,"UNKNOWN_MAPPING",ref,"回填目标不在本表字段清单");
        }
        if (!sql.isEmpty() && !src.containsKey("sourceBo")) {
            if (traced==0) issue(issues,"SQL_SOURCE_UNRESOLVED",ref,"未确认直接投影列来源");
            else if (traced<columns.size()) issue(issues,"SQL_SOURCE_PARTIAL",ref,"部分输出列为表达式或来源不明确，按列核对");
        }
    }
    private static final Pattern SIMPLE_SQL=Pattern.compile("(?i)SELECT\\s+[a-z0-9_, ]+\\s+FROM\\s+(BO_[a-z0-9_]+)(?:\\s+ORDER BY\\s+[a-z0-9_, ]+)?");

    private JSONArray layout(JSONArray input,Set<String> seen,int depth) {
        if (depth>20) throw large();
        JSONArray rows=new JSONArray();
        for (Object raw:input) {
            if (++layoutCount>3000) throw large();
            if (!(raw instanceof JSONObject row)) {issue(issues,"INVALID_LAYOUT",fid,"布局项不是对象");continue;}
            JSONObject cell=pick(row,"id","uiStructure","componentId","fieldName","totalPart","numPart");rows.add(cell);
            String id=text(row,"id");
            if (placement.containsKey(id)) {
                cell.put("target",placement.get(id));
                if(!seen.add(id)) issue(issues,"DUPLICATE_LAYOUT",id,"布局重复引用同一对象");
            } else if (Set.of("item","grid").contains(text(row,"uiStructure"))) issue(issues,"UNKNOWN_LAYOUT_ITEM",id,"布局引用未匹配字段或子表");
            if (row.containsKey("children")) cell.put("children",layout(array(row,"children"),seen,depth+1));
        }
        return rows;
    }

    private void events(JSONObject fc) {
        JSONObject event=obj(fc,"event");
        if (event.isEmpty() && !obj(obj(fc,"config"),"event").isEmpty())
            issue(issues,"UNRESOLVED_EVENT_CONFIG",fid,"仅 config.event 有内容，无法按原生 event.relation 确认绑定");
        Set<String> ids=new HashSet<>(),linked=new HashSet<>();
        for (Object raw:array(event,"data")) {
            if (!(raw instanceof JSONObject script)) { issue(issues,"INVALID_SCRIPT_ID",fid,"脚本条目不是对象");continue; }
            String id=text(script,"id"),code=script.getString("code");
            if (id.isEmpty() || !ids.add(id)) issue(issues,"INVALID_SCRIPT_ID",id,"事件脚本 ID 为空或重复");
            JSONObject entry=pick(script,"id","name");
            entry.put("codeLength",code==null?0:code.length());
            entry.put("checksum",ModelSnapshotService.checksum(code==null?"":code));scripts.add(entry);
        }
        JSONObject relation=obj(event,"relation");
        for (String bo:new TreeSet<>(relation.keySet())) {
            JSONObject group=obj(relation,bo);
            for (String key:new TreeSet<>(group.keySet())) {
                int index=0;
                for (Object raw:array(group,key)) {
                    if (!(raw instanceof JSONObject action)) { issue(issues,"UNRESOLVED_BINDING",key,"事件绑定条目不是对象");continue; }
                    String id=text(action,"eventId"),target=bo+":"+key;
                    JSONObject item=pick(action,"actionId","eventId");item.put("order",++index);item.put("boDefId",bo);item.put("targetId",key);
                    if (targets.containsKey(target) && !ambiguous.contains(target)) item.putAll(targets.get(target));
                    else issue(issues,"UNRESOLVED_BINDING",target,"脚本绑定目标缺失或不唯一");
                    if (!ids.contains(id)) issue(issues,"MISSING_SCRIPT",id,"事件绑定引用了不存在的脚本");
                    linked.add(id);bindings.add(item);
                }
            }
        }
        for (String id:new TreeSet<>(ids)) if (!linked.contains(id)) issue(issues,"UNBOUND_SCRIPT",id,"脚本没有绑定事件");
    }

    private static final Pattern FIELD=Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*");
    private static JSONArray references(Object values) {
        JSONArray result=new JSONArray();
        for (Object value:values instanceof Collection<?> list?list:Collections.singletonList(values))
            if (value instanceof String ref && FIELD.matcher(ref).matches()) result.add(ref);
        return result;
    }
    private void summarizeRules(JSONObject config,String name) {
        JSONObject all=obj(config,"rules");
        for (String kind:new TreeSet<>(all.keySet())) {
            if (!(all.get(kind) instanceof JSONArray groups)) {issue(issues,"UNRESOLVED_RULE",name,"规则不是分组数组");continue;}
            for (Object raw:groups) if (raw instanceof JSONObject group) {
                JSONObject rule=pick(group,"id","discontentReverse");rule.put("type",kind);rule.put("boName",name);
                rule.put("dependencies",references(group.get("fields")));
                JSONArray conditions=new JSONArray(),effects=new JSONArray();rule.put("conditions",conditions);rule.put("effects",effects);
                boolean partial=false;
                for (Object v:array(group,"expressions")) if (v instanceof JSONObject expr) {
                    String ref=text(expr,"expression"),value=text(expr,"value");
                    if (!"field".equals(expr.get("type")) || expr.getBooleanValue("isAdv") || !FIELD.matcher(ref).matches()) {partial=true;continue;}
                    JSONObject test=pick(expr,"fieldType","juge");test.put("field",ref);
                    if (value.matches("-?[0-9]{1,38}(?:\\.[0-9]{1,18})?")) test.put("value",value);
                    else partial=true;
                    conditions.add(test);
                }
                for (Object v:array(group,"rules")) if (v instanceof JSONObject effect) {
                    JSONObject out=pick(effect,"domType","required","display","modify");
                    JSONArray refs=references(effect.get("dom"));if (refs.isEmpty()) partial=true;
                    out.put("targets",refs);effects.add(out);
                }
                if (conditions.isEmpty() || effects.isEmpty() || partial) issue(issues,"PARTIAL_RULE",name+":"+kind,"仅列可识别的规则依赖、数值条件及目标，不执行表达式");
                rules.add(rule);
            }
        }
    }
    private static McpServiceException large() {return new McpServiceException("FORM_TOO_LARGE","表单或布局超过解析上限");}
}
