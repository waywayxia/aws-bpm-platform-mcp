package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import java.util.regex.*;
import org.mozilla.javascript.Parser;
import org.mozilla.javascript.ast.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph63.*;
import static com.awspaas.user.apps.tools.mcpserver.service.FormDescribe63.*;

/** Design metadata only. Managed hooks are checked against their canonical block; other JS is never run. */
final class FormHooks63 {
    private FormHooks63() {}
    private static final Pattern SCRIPT=Pattern.compile("(?is)<!--.*?-->|<script\\b([^>]*)>(.*?)</script\\s*>");
    private static final Pattern CLEAR=Pattern.compile("var active=\\(String\\(ui\\('([A-Z0-9_]+)'\\)\\)==='([^']*)'\\);.*?var fields=active\\?(\\[[^]]*\\]):(\\[[^]]*\\]);",Pattern.DOTALL);
    private static final Set<String> GROUPS=new LinkedHashSet<>(Arrays.asList("displayRule","requiredRule","modifyRule","calcRule"));

    static JSONObject inspect(String html,Map<String,Set<String>> names,Set<String> main,List<String> grids,JSONArray layout,JSONArray issues) {
        JSONObject result=new JSONObject(true), mappings=new JSONObject(true);
        JSONArray managed=new JSONArray(),other=new JSONArray(),clear=new JSONArray();
        Set<String> slots=new HashSet<>();for(Object c:layout) slots.add(((JSONObject)c).getString("slot"));
        try {
            LinkedHashMap<String,JSONObject> block=FormScripts63.readBlock(html);
            for (JSONObject entry:block.values()) {
                JSONObject hook=pick(entry,"id","action","name");
                JSONObject target=entry.getJSONObject("target");String id=text(entry,"id"),code=entry.getString("code");
                hook.put("target",pick(target,"type","fieldName","boName"));hook.put("codeSha256",ModelSnapshotService.checksum(code));
                managed.add(hook);
                String type=text(target,"type"),bo=text(target,"boName"),field=text(target,"fieldName");
                if (("FIELD".equals(type) && (!main.contains(field) || !slots.contains(field))) ||
                        (type.startsWith("GRID") && (!grids.contains(bo) || !names.containsKey(bo) ||
                            ("GRID_FIELD".equals(type) && !names.get(bo).contains(field)))))
                    issue(issues,"SCRIPT_TARGET_MISSING",id,"事件引用的控件、子表或列不存在");
                if (id.startsWith("dict63.") && id.endsWith(".init")) {
                    try {
                        JSONObject cfg=GridMulti63.readConfig(code);
                        String source=text(cfg,"field"),grid=text(cfg,"grid");
                        if (!id.equals("dict63."+ModelSnapshotService.checksum(source).substring(0,16)+".init") || !grids.contains(grid))
                            throw new IllegalArgumentException();
                        JSONObject map=pick(cfg,"keyIndex","keyTarget","pageLimit");map.put("targetGrid",grid);
                        JSONArray cols=new JSONArray();
                        for (Object c:array(cfg,"columns")) {
                            JSONObject column=pick((JSONObject)c,"source","target","hidden","number");cols.add(column);
                            if (!text(column,"target").isEmpty() && !names.get(grid).contains(text(column,"target")))
                                issue(issues,"MAPPING_TARGET_MISSING",source,"多选回填目标列不存在");
                        }
                        map.put("uniqueField",cols.getJSONObject(cfg.getIntValue("keyIndex")).getString("source"));
                        map.put("columns",cols);mappings.put(source,map);
                    } catch(RuntimeException e) {issue(issues,"GRID_MAPPING_UNKNOWN",id,"多选脚本与已知生成格式不匹配");}
                }
                if (id.startsWith("behavior63.") && id.endsWith(".change")) {
                    Matcher m=CLEAR.matcher(code);
                    if (m.find() && field.equals(m.group(1))) {
                        JSONObject rule=new JSONObject(true);rule.put("field",field);rule.put("equals",m.group(2));
                        rule.put("thenClear",JSON.parseArray(m.group(3)));rule.put("elseClear",JSON.parseArray(m.group(4)));clear.add(rule);
                    } else issue(issues,"CLEAR_RULE_UNKNOWN",id,"清空规则脚本格式无法确认");
                }
            }
            if (!block.isEmpty()) html=html.substring(0,html.indexOf(FormScripts63.START))+html.substring(html.indexOf(FormScripts63.END)+FormScripts63.END.length());
        } catch (RuntimeException e) {
            managed.clear();mappings.clear();clear.clear();issue(issues,"FORM_SCRIPT_CONFLICT","pc","受管事件块无法完整校验，请先人工核对模板");
        }
        Matcher scripts=SCRIPT.matcher(html);
        while (scripts.find()) {
            if (scripts.group(1)==null) continue;
            String code=scripts.group(2).trim();
            if (code.matches("var\\s+userZoneOffset\\s*=\\s*-?\\d+(?:\\.\\d+)?\\s*;?")) continue;
            JSONObject item=new JSONObject(true);JSONArray hooks=new JSONArray();item.put("hooks",hooks);
            if (scripts.group(1).matches("(?is).*\\bsrc\\s*=.*")) item.put("external",true);
            else if (code.isEmpty()) continue;
            else {
                item.put("codeSha256",ModelSnapshotService.checksum(code));
                try {
                    if (code.length()>131072) throw new IllegalArgumentException();
                    AstRoot root=new Parser().parse(code,"pc",1);
                    root.visit(node->{
                        if (node instanceof FunctionNode) {
                            FunctionNode f=(FunctionNode)node;String name=f.getName();AstNode parent=f.getParent();
                            if (parent instanceof Assignment) {
                                AstNode left=((Assignment)parent).getLeft();name=left.toSource();
                                if (left instanceof ElementGet) {
                                    ElementGet access=(ElementGet)left;
                                    if ("window".equals(access.getTarget().toSource()) && access.getElement() instanceof StringLiteral)
                                        name=((StringLiteral)access.getElement()).getValue();
                                }
                            }
                            if (name.startsWith("window.")) name=name.substring(7);
                            if (name.matches("formOnload|formSave|auditMenuChange|[A-Za-z0-9_]+_(GridReadyEvent|load|afteredit|beforeedit|rowsinserted|rowremoved|refresh|saveafter|cellclick|celleditkeydown|rowselect)|(?:AWSGrid|FrmDialog|dynamicRule)\\.[A-Za-z0-9_]+")) hooks.add(name);
                        }
                        if (node instanceof FunctionCall) fieldHook((FunctionCall)node,hooks,main);
                        return true;
                    });
                } catch (RuntimeException | StackOverflowError e) {item.put("unparsed",true);}
            }
            other.add(item);
        }
        if (!other.isEmpty()) issue(issues,"CUSTOM_SCRIPT","pc","发现非受管脚本，静态钩子列表不涵盖动态注册或执行结果");
        result.put("managed",managed);result.put("other",other);result.put("clearRules",clear);result.put("multiMappings",mappings);return result;
    }

    // Only literal jQuery selectors and literal event names can be inferred here.
    private static void fieldHook(FunctionCall call,JSONArray hooks,Set<String> main) {
        if (!(call.getTarget() instanceof PropertyGet)) return;
        PropertyGet property=(PropertyGet)call.getTarget();
        String action=property.getProperty().getIdentifier();
        if (!(property.getTarget() instanceof FunctionCall)) return;
        FunctionCall selector=(FunctionCall)property.getTarget();
        if (!(selector.getTarget() instanceof Name) || !Arrays.asList("$","jQuery").contains(((Name)selector.getTarget()).getIdentifier())
                || selector.getArguments().size()!=1 || call.getArguments().isEmpty()) return;
        AstNode target=selector.getArguments().get(0);
        if ("on".equals(action) || "bind".equals(action)) {
            List<AstNode> args=call.getArguments();
            if (args.size()<2 || !(args.get(0) instanceof StringLiteral)) return;
            action=((StringLiteral)args.get(0)).getValue().split("[.]",2)[0];
            if (args.size()>=3 && args.get(1) instanceof StringLiteral) target=args.get(1);
        }
        if (!(target instanceof StringLiteral) || !Arrays.asList("change","input","focus","blur","keydown","click").contains(action)) return;
        String id=((StringLiteral)target).getValue();
        if (id.startsWith("#") && main.contains(id.substring(1))) hooks.add(id+"."+action);
    }

    static void rules(JSONObject item,String name,Map<String,Set<String>> names,JSONArray rules,JSONArray issues) {
        JSONObject groups=config(item,"ruleControl",issues,name);
        for (String key:Arrays.asList("conditionControl","calcFormula","summaryControl","jsEvent","validate","formatValidate")) {
            if (!Arrays.asList("","[]","{}").contains(text(item,key))) issue(issues,"EXTRA_ITEM_SETTINGS",name+"."+key,"存在额外表单项配置，需查原始模型");
        }
        for (String key:groups.keySet()) if (!GROUPS.contains(key)) issue(issues,"UNKNOWN_RULE_GROUP",name+"."+key,"未识别规则分组");
        for (String key:GROUPS) {
            try {
                for (Object raw:array(groups,key)) {
                    JSONObject source=(JSONObject)raw,rule=new JSONObject(true);rule.put("boName",name);rule.put("kind",key);
                    if ("calcRule".equals(key)) {
                        rule.putAll(pick(source,"targetField","changeField","calctime"));
                        String formula=text(source,"formula");
                        if (formula.matches("[A-Za-z_0-9. ()@,+*/%-]{1,512}") && !formula.toLowerCase(Locale.ROOT).contains("sql")) rule.put("formula",formula);
                        else {rule.put("formulaConfigured",true);issue(issues,"CUSTOM_FORMULA",name,"复杂表达式只标记存在，不返回正文");}
                        reference(text(source,"targetField"),name,names,issues);
                        for(Object field:array(source,"changeField")) reference(String.valueOf(field),name,names,issues);
                    } else {
                        JSONArray when=new JSONArray(),actions=new JSONArray();
                        for (Object v:array(source,"expressions")) {
                            JSONObject exp=(JSONObject)v,clause=pick(exp,"type","fieldType","juge");
                            if ("field".equals(exp.get("type"))) {
                                clause.putAll(pick(exp,"expression","value"));reference(text(exp,"expression"),name,names,issues);
                            } else issue(issues,"CUSTOM_CONDITION",name,"条件含非字段表达式，需查原图");
                            when.add(clause);
                        }
                        for (Object v:array(source,"rules")) {
                            JSONObject action=pick((JSONObject)v,"domId","dom","display","required","modify","domType");
                            String target=text(action,action.containsKey("domId")?"domId":"dom");
                            reference(target,name,names,issues);actions.add(action);
                        }
                        rule.put("when",when);rule.put("actions",actions);
                    }
                    rules.add(rule);
                }
            } catch (RuntimeException ex) {issue(issues,"INVALID_RULE",name+"."+key,"规则结构无法完整解析");}
        }
    }
    private static void reference(String value,String fallback,Map<String,Set<String>> names,JSONArray issues) {
        String[] p=value.split("\\.",2);String bo=p.length==1?fallback:p[0];
        if (!names.getOrDefault(bo,Collections.emptySet()).contains(p[p.length-1])) issue(issues,"RULE_FIELD_MISSING",value,"规则引用的 BO 或字段未绑定");
    }
}
