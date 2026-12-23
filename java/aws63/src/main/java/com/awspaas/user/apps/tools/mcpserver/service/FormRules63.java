package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Classic 6.3 form item rules. One item per native save, append only. */
final class FormRules63 {
    private static final List<String> GROUPS = Arrays.asList("displayRule", "requiredRule", "modifyRule", "calcRule");
    private FormRules63() {}

    static final class Binding {
        final String id, name, raw;
        final boolean grid;
        final Map<String,String> types = new HashMap<>();
        final Map<String,String> components = new HashMap<>();
        final Set<String> multi = new HashSet<>();
        Binding(String id, String name, String raw, boolean grid) {
            this.id=id; this.name=name; this.raw=raw==null?"":raw; this.grid=grid;
        }
        String field(Object value, boolean numeric) {
            String key = identifier(value);
            String type = types.get(key);
            if (!("NUMBER".equals(type) || "MONEY".equals(type) || (!numeric && "TEXT".equals(type))))
                throw invalid("字段不存在或类型不支持："+name+"."+key);
            return name+"."+key;
        }
    }

    static JSONObject prepare(JSONObject content, Object patch, String template) {
        return compile(bindings(content,template),patch);
    }

    static List<Binding> bindings(JSONObject content,String template) {
        List<Binding> bindings = new ArrayList<>();
        for (Object value : content.getJSONArray("items")) {
            JSONObject item=(JSONObject)value;
            boolean grid=item.getBooleanValue("grid");
            if (grid) {
                String setting=item.getString("gridSetting");
                if (setting==null || !setting.trim().startsWith("{") ||
                        !"grid".equals(JSON.parseObject(setting).getString("renderType"))) continue;
            }
            BOModel bo=BOCache.getInstance().getModel(item.getString("boModelId"));
            if (bo==null || bo.isDeleted()) throw invalid("无法读取表单绑定的 BO");
            Binding b=new Binding(item.getString("id"),identifier(bo.getName()),item.getString("ruleControl"),grid);
            for (BOItemModel col : bo.getBoItems()) {
                if (col==null || col.isDeleted() || col.isFileStorage()) continue;
                String name=col.getName().toUpperCase(Locale.ROOT);
                String slot="[#"+name+"]";
                if (grid || (template.contains(slot) && template.indexOf(slot)==template.lastIndexOf(slot))) {
                    b.types.put(name,col.getColumnType());
                    b.components.put(name,col.getComponentId());
                    if ("AWSUI.ComboBox".equals(col.getComponentId())) {
                        try {
                            JSONObject options=JSON.parseObject(col.getComponentSetting());
                            if (options==null || options.getBooleanValue("multiple")) b.multi.add(name);
                        } catch (RuntimeException ignored) { b.multi.add(name); }
                    }
                }
            }
            bindings.add(b);
        }
        return bindings;
    }

    static JSONObject compile(List<Binding> bindings, Object patch) {
        JSONObject input=object(patch);
        keys(input,"boName","add");
        Binding b=resolve(bindings,input.containsKey("boName")?identifier(input.get("boName")):null);
        JSONObject rules=read(b.raw);
        String before=ModelSnapshotService.checksum(rules);
        int added=0;
        for (Object entry : list(input,"add")) {
            JSONObject rule=object(entry);
            String kind=rule.getString("kind");
            int index=Arrays.asList("hide","required","readonly").indexOf(kind);
            String group=index<0?"calcRule":GROUPS.get(index);
            String target=b.field(rule.get("target"),index<0);
            JSONObject next=index<0?calculation(bindings,b,rule,kind,target):condition(b,rule,index,target);
            JSONArray bucket=rules.getJSONArray(group);
            boolean duplicate=false;
            for (Object previous : bucket) {
                JSONObject old=object(previous);
                if (old.equals(next)) { duplicate=true; continue; }
                if (index<0) {
                    if (target.equalsIgnoreCase(old.getString("targetField"))) throw conflict(target);
                } else {
                    for (Object action : list(old,"rules")) {
                        JSONObject act=object(action);
                        String dest=act.getString(index==0?"domId":"dom");
                        if (dest==null || act.containsKey("domIdArr")) throw invalid("请在设计器核对已有规则的目标结构");
                        if (target.equalsIgnoreCase(dest) || target.equalsIgnoreCase(b.name+"."+dest)) throw conflict(target);
                    }
                }
            }
            if (!duplicate) { bucket.add(next); added++; }
        }
        checkCycles(bindings,b,rules);
        JSONObject out=new JSONObject(true);
        out.put("itemId",b.id); out.put("boName",b.name); out.put("added",added);
        out.put("before",before); out.put("after",ModelSnapshotService.checksum(rules));
        // Keep the serialized native document intact, including nulls and unrecognized properties.
        out.put("document",JSON.toJSONString(rules,SerializerFeature.WriteMapNullValue));
        return out;
    }

    private static JSONObject condition(Binding b, JSONObject spec, int index, String target) {
        if (b.grid) throw invalid("条件规则仅支持主表，子表只支持行内计算");
        if (index==1) keys(spec,"kind","target","when","tip");
        else keys(spec,"kind","target","when");
        JSONArray fields=new JSONArray(), expressions=new JSONArray();
        for (Object item : list(spec,"when")) {
            JSONObject test=object(item); keys(test,"field","op","value");
            String source=b.field(test.get("field"),false);
            String op=test.containsKey("op")?test.getString("op"):"=";
            boolean number=!"TEXT".equals(b.types.get(identifier(test.get("field"))));
            if (!(number?Arrays.asList("=","!=",">",">=","<","<="):Arrays.asList("=","!=" )).contains(op))
                throw invalid("比较符与字段类型不匹配");
            String value=literal(test.get("value"));
            if (number && !value.matches("-?[0-9]+(?:\\.[0-9]+)?")) throw invalid("数字条件需要十进制常量");
            if (!fields.contains(source)) fields.add(source);
            expressions.add(obj("type","field","expression",source,"juge",op,"value",value,"fieldType",number?"number":"string"));
        }
        JSONObject action;
        if (index==0) action=obj("dom","field","display","hide","domId",target,"labelName","","dwMap","");
        else if (index==1) action=obj("dom",target,"domType","field","required","required","formItemModelId","",
                "tip",spec.containsKey("tip")?literal(spec.get("tip")):"请填写必填项");
        else action=obj("dom",target,"modify","readonly");
        JSONObject result=obj("expressions",expressions,"fields",fields,"rules",array(action));
        if (index==1) result.put("ruleGrids",new JSONArray());
        if (index==2) result.put("ruleFields",array(target));
        return result;
    }

    private static JSONObject calculation(List<Binding> all, Binding b, JSONObject rule, String kind, String target) {
        String formula;
        JSONArray sources;
        if ("sum".equals(kind)) {
            keys(rule,"kind","target","sourceBo","field");
            Binding detail=resolve(all,identifier(rule.get("sourceBo")));
            if (b.grid || !detail.grid) throw invalid("sum 仅支持把已绑定的 Ajax 明细汇总至主表");
            String field=detail.field(rule.get("field"),true);
            formula="SUM("+field+")"; sources=array(field);
        } else {
            keys(rule,"kind","target","left","right");
            int operator=Arrays.asList("add","subtract","multiply").indexOf(kind);
            if (operator<0) throw invalid("不支持的计算类型");
            String left=b.field(rule.get("left"),true), right=b.field(rule.get("right"),true);
            formula=left+"+-*".charAt(operator)+right;
            sources=left.equals(right)?array(left):array(left,right);
        }
        return obj("targetField",target,"formula",formula,"changeField",sources,"calctime",array("changecalc","afterloadcalc"));
    }

    private static void checkCycles(List<Binding> bindings, Binding selected, JSONObject changed) {
        Map<String,Set<String>> graph=new HashMap<>();
        for (Binding b : bindings) {
            JSONObject doc=b==selected?changed:read(b.raw);
            for (Object value : doc.getJSONArray("calcRule")) {
                JSONObject calc=object(value);
                Set<String> deps=graph.computeIfAbsent(identifierPath(calc.getString("targetField")),k->new HashSet<>());
                if (!(calc.get("changeField") instanceof JSONArray)) throw invalid("既有公式缺少依赖清单");
                for (Object dep : calc.getJSONArray("changeField")) deps.add(identifierPath(String.valueOf(dep)));
            }
        }
        Set<String> stack=new HashSet<>(), done=new HashSet<>();
        for (String key : graph.keySet()) visit(graph,key,stack,done);
    }
    private static void visit(Map<String,Set<String>> graph,String node,Set<String> stack,Set<String> done) {
        if (done.contains(node)) return;
        if (!stack.add(node)) throw invalid("计算规则循环依赖："+node);
        for (String dep : graph.getOrDefault(node,Collections.emptySet())) visit(graph,dep,stack,done);
        stack.remove(node); done.add(node);
    }
    static Binding resolve(List<Binding> all,String name) {
        Binding found=null;
        for (Binding b : all) if (name==null?!b.grid:b.name.equals(name)) {
            if (found!=null) throw invalid("表单项绑定不唯一");
            found=b;
        }
        if (found==null) throw invalid("目标主表或 Ajax 子表未绑定");
        return found;
    }
    private static JSONObject read(String raw) {
        JSONObject rules;
        try { rules=raw.trim().isEmpty()?new JSONObject(true):JSON.parseObject(raw); }
        catch (RuntimeException ex) { throw invalid("既有 ruleControl 无法解析"); }
        if (rules==null) throw invalid("既有 ruleControl 非对象");
        for (String name : GROUPS) {
            if (!rules.containsKey(name)) rules.put(name,new JSONArray());
            if (!(rules.get(name) instanceof JSONArray)) throw invalid("既有规则分组格式不符："+name);
        }
        return rules;
    }
    static void save(PlatformCmdClient api, String sid, String formId, JSONObject patch) {
        Map<String,String> args=new LinkedHashMap<>();
        args.put("formDefId",formId); args.put("formItemDefId",patch.getString("itemId"));
        args.put("ruleControl",Base64.getEncoder().encodeToString(patch.getString("document").getBytes(StandardCharsets.UTF_8)));
        api.callEnvelope(sid,"CONSOLE_M_FORM_DESIGN_STORE_SAVE_DYNAMIC_RULE",args);
    }
    static void verify(JSONObject before,JSONObject after,JSONObject patch) {
        // 6.3 ships fastjson 1.2.71. Avoid the covariant clone() in 1.2.83.
        JSONObject expected=new JSONObject(new LinkedHashMap<>(before));
        expected.put("updateTime",after.get("updateTime"));
        JSONArray items=new JSONArray();
        expected.put("items",items);
        boolean matched=false;
        for (Object value : before.getJSONArray("items")) {
            JSONObject item=new JSONObject(new LinkedHashMap<>((JSONObject)value)); items.add(item);
            if (patch.getString("itemId").equals(item.getString("id"))) {
                matched=true; item.put("ruleControl",patch.getString("document"));
            }
        }
        if (!matched || !expected.equals(after))
            throw new McpServiceException("FORM_RULE_NOT_VERIFIED","规则或其他表单绑定回读不一致，请重新读取表单");
    }
    private static String identifierPath(String value) {
        if (value==null || !value.matches("[A-Za-z_][A-Za-z_0-9]*\\.[A-Za-z_][A-Za-z_0-9]*")) throw invalid("既有公式字段不是 BO.字段 格式");
        return value.toUpperCase(Locale.ROOT);
    }
    private static String identifier(Object value) {
        if (!(value instanceof String) || !value.toString().matches("[A-Za-z_][A-Za-z_0-9]*")) throw invalid("需要 BO 名或字段名");
        return value.toString().toUpperCase(Locale.ROOT);
    }
    static String literal(Object value) {
        if (!(value instanceof String) || !value.toString().matches("[\\p{L}\\p{N} _.,，。！-]{1,128}"))
            throw invalid("条件值和提示只接受普通文本或数字字符串");
        return value.toString();
    }
    private static JSONObject object(Object obj) {
        if (!(obj instanceof JSONObject)) throw invalid("规则项须为对象");
        return (JSONObject)obj;
    }
    private static JSONArray list(JSONObject obj,String name) {
        if (!(obj.get(name) instanceof JSONArray) || obj.getJSONArray(name).isEmpty()) throw invalid(name+" 须为非空数组");
        return obj.getJSONArray(name);
    }
    private static void keys(JSONObject obj,String... names) {
        if (!Arrays.asList(names).containsAll(obj.keySet())) throw invalid("规则包含不适用的参数");
    }
    private static JSONObject obj(Object... values) {
        JSONObject result=new JSONObject(true);
        for(int i=0;i<values.length;i+=2) result.put((String)values[i],values[i+1]);
        return result;
    }
    private static JSONArray array(Object... values) {return new JSONArray(new ArrayList<>(Arrays.asList(values)));}
    private static McpServiceException conflict(String target) {return new McpServiceException("FORM_RULE_CONFLICT","同类规则已有不同配置："+target);}
    private static McpServiceException invalid(String msg) {return new McpServiceException("INVALID_FORM_RULE",msg);}
}
