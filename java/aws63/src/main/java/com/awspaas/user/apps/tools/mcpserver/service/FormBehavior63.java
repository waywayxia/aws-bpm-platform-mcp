package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** A single main-form equality. Native rules own presentation, only explicit transitions may erase values. */
final class FormBehavior63 {
    private FormBehavior63() {}
    private static final List<String> ACTIONS=Arrays.asList("show","hide","required","readonly","clear");
    private static final class Branch {
        final Map<String,Set<String>> targets=new LinkedHashMap<>();
        Branch(JSONObject input,FormRules63.Binding main,String source) {
            if(input==null || !ACTIONS.containsAll(input.keySet())) throw invalid("分支只支持 show、hide、required、readonly、clear");
            for(String action:ACTIONS) {
                Set<String> fields=new TreeSet<>();targets.put(action,fields);
                if(!input.containsKey(action))continue;
                Object value=input.get(action);
                if(!(value instanceof JSONArray) || ((JSONArray)value).isEmpty() || ((JSONArray)value).size()>40)
                    throw invalid("动作需要 1 至 40 个字段");
                for(Object field:(JSONArray)value) {
                    String name=normalize(main,field);
                    if(name.equals(source) || !fields.add(name))throw invalid("不能操作条件字段或重复声明："+name);
                    if("clear".equals(action) && (!"TEXT".equals(main.types.get(name)) || !"AWSUI.Text".equals(main.components.get(name))))
                        throw invalid("清空仅支持主表普通文本框："+name);
                }
            }
            rejectOverlap("show","hide"); rejectOverlap("required","hide"); rejectOverlap("required","clear");
            rejectOverlap("required","readonly"); rejectOverlap("readonly","clear");
        }
        void rejectOverlap(String a,String b) {
            if(!Collections.disjoint(get(a),get(b)))throw invalid("同一分支字段动作冲突："+a+" / "+b);
        }
        Set<String> get(String key){return targets.get(key);}
    }
    private static String normalize(FormRules63.Binding main,Object field) {
        main.field(field,false);return field.toString().toUpperCase(Locale.ROOT);
    }
    private static JSONObject object(Object v) {
        if(!(v instanceof JSONObject))throw invalid("条件联动配置需要对象");return (JSONObject)v;
    }
    static FormUpdateService.Prepared prepare(List<FormRules63.Binding> bindings,JSONObject input,String before) {
        if(!Arrays.asList("when","then","else").containsAll(input.keySet()) || !input.containsKey("then"))
            throw invalid("需要 when 与 then，可选 else");
        FormRules63.Binding main=FormRules63.resolve(bindings,null);
        JSONObject when=object(input.get("when"));
        if(when.size()!=2 || !when.containsKey("field") || !when.containsKey("equals"))throw invalid("when 只支持 field、equals");
        String source=normalize(main,when.get("field"));
        if(main.multi.contains(source) || !"TEXT".equals(main.types.get(source)) || !Arrays.asList("AWSUI.Text","AWSUI.ComboBox").contains(main.components.get(source)))
            throw invalid("条件字段仅支持主表文本或单选下拉");
        String value=FormRules63.literal(when.get("equals"));
        if(value.trim().isEmpty() || "empty".equals(value) || "空".equals(value))throw invalid("请指定非空的实际存储值");
        Branch yes=new Branch(object(input.get("then")),main,source);
        Branch no=new Branch(input.containsKey("else")?object(input.get("else")):new JSONObject(),main,source);
        JSONArray add=new JSONArray();
        for(int i=0;i<2;i++) {
            Branch current=i==0?yes:no, opposite=i==0?no:yes;
            for(String action:ACTIONS) if(!Collections.disjoint(current.get(action),opposite.get(action)))
                throw invalid("两个分支不能对同一字段设置相同动作："+action);
            Set<String> hide=new TreeSet<>(current.get("hide"));hide.addAll(opposite.get("show"));
            if(!Collections.disjoint(hide,current.get("required")))throw invalid("隐藏字段不能同时必填");
            for(String action:Arrays.asList("hide","required","readonly")) {
                for(String target:"hide".equals(action)?hide:current.get(action)) {
                    JSONObject test=new JSONObject(true);test.put("field",source);test.put("op",i==0?"=":"!=");test.put("value",value);
                    JSONArray conditions=new JSONArray();conditions.add(test);
                    JSONObject rule=new JSONObject(true);rule.put("kind",action);rule.put("target",target);rule.put("when",conditions);
                    add.add(rule);
                }
            }
        }
        if(add.size()>40)throw invalid("一次最多生成 40 条原生规则");
        JSONObject spec=new JSONObject(true);spec.put("behaviorPatch",input);spec.put("clientType","pc");spec.put("baseTemplateChecksum",ModelSnapshotService.checksum(before));
        if(!add.isEmpty()) {
            JSONObject patch=new JSONObject();patch.put("add",add);
            spec.put("rulePatch",FormRules63.compile(bindings,patch));
        }
        String after=before;
        if(!yes.get("clear").isEmpty() || !no.get("clear").isEmpty()) {
            FormScripts63.Targets targets=new FormScripts63.Targets();
            targets.fields.addAll(main.types.keySet());
            for(FormRules63.Binding b:bindings) if(b.grid && targets.grids.put(b.name,b.types.keySet())!=null)
                throw invalid("子表重复绑定，请先核对已有事件");
            after=withClear(before,targets,source,value,yes.get("clear"),no.get("clear"),spec);
        } else if(add.isEmpty()) throw invalid("请至少指定一项联动动作");
        spec.put("templateChecksum",ModelSnapshotService.checksum(after));
        return new FormUpdateService.Prepared(spec,before,after);
    }
    private static String withClear(String before,FormScripts63.Targets targets,String field,String value,
                                    Set<String> yes,Set<String> no,JSONObject spec) {
        String id="behavior63."+ModelSnapshotService.checksum(field).substring(0,16);
        String state="window['"+id+"']";
        String match="String(ui('"+field+"'))==='"+value+"'";
        String init="if ($('#readonly').val()!=='true') "+state+"=("+match+");";
        String change="if ($('#readonly').val()==='true' || typeof "+state+"!=='boolean')return;\n"
                +"var active=("+match+");if(active==="+state+")return;"+state+"=active;\n"
                +"var fields=active?"+JSONArray.toJSONString(yes)+":"+JSONArray.toJSONString(no)+";\n"
                +"for(var i=0;i<fields.length;i++){var el=document.getElementById(fields[i]);"
                +"if(el && !el.disabled && !el.readOnly && el.type!=='hidden' && el.value!=='')ui(fields[i],'');}";
        JSONArray entries=new JSONArray();entries.add(hook(id+".load","load",init,null));entries.add(hook(id+".change","change",change,field));
        JSONObject patch=new JSONObject(), request=new JSONObject();patch.put("upsert",entries);request.put("scriptPatch",patch);
        String html=FormScripts63.patch(before,request,targets,spec);
        for(Object entry:FormScripts63.inspect(before)) {
            JSONObject old=(JSONObject)entry;
            if(old.getString("id").startsWith(id+".") && !spec.getJSONArray("managedScripts").contains(old))
                throw new McpServiceException("FORM_RULE_CONFLICT","该条件字段已有不同的清空配置："+field);
        }
        return html;
    }
    private static JSONObject hook(String id,String action,String code,String field) {
        JSONObject hook=new JSONObject(true),target=new JSONObject(true);target.put("type",field==null?"FORM":"FIELD");
        if(field!=null)target.put("fieldName",field);
        hook.put("id",id);hook.put("action",action);hook.put("target",target);hook.put("code",code);return hook;
    }
    private static McpServiceException invalid(String msg){return new McpServiceException("INVALID_FORM_RULE",msg);}
}
