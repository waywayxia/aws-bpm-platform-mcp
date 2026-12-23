package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import java.util.regex.*;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph63.*;
import static com.awspaas.user.apps.tools.mcpserver.service.FormDescribe63.*;
import static com.awspaas.user.apps.tools.mcpserver.service.GridDictionaryService.value;

/** Summarize the component configuration, without running SQL or retrieving dictionary rows. */
final class FormComponents63 {
    private static final Pattern LOCAL=Pattern.compile("(?i)^SELECT\\s+[A-Z_0-9, ]+\\s+FROM\\s+(BO_EU_[A-Z0-9_]+)(?:\\s+WHERE\\s+([A-Z0-9_]+)\\s*=\\s*'\\$([A-Z0-9_]+)')?(?:\\s+ORDER BY\\s+[A-Z_0-9, ]+)?$");
    private final String sid,app;
    private final Map<String,Element> dictionaries=new HashMap<>();
    FormComponents63(String sid,String app) {this.sid=sid;this.app=app;}

    JSONObject component(JSONObject field,String bo,Map<String,Set<String>> names,JSONObject multiple,JSONArray issues) {
        String name=text(field,"name"),id=text(field,"componentId"),key=bo+"."+name;
        JSONObject settings=config(field,"componentSetting",issues,key),out=new JSONObject(true);
        try {
            switch (id) {
                case "AWSUI.ComboBox": case "AWSUI.RadioGroups": case "AWSUI.CheckboxGroups":
                    out.putAll(pick(settings,"dataType","multiple","separator"));
                    String type=text(settings,"dataType");
                    if ("dictKey".equals(type)) {
                        out.putAll(pick(settings,"dictKey","dictkeyField","dkFieldS","dkFieldValue"));
                        if (text(settings,"dictKey").isEmpty()) issue(issues,"MISSING_DICT_KEY",key,"基础字典缺少标识");
                    } else if ("sampleText".equals(type)) {
                        JSONArray options=new JSONArray();
                        for (String pair:text(settings,"data").split("\\|")) {
                            String[] kv=pair.split(":",2);JSONObject item=new JSONObject(true);
                            item.put("code",kv[0]);item.put("label",kv.length==2?kv[1]:kv[0]);options.add(item);
                        }
                        out.put("options",options);
                    } else if ("localJDBC".equals(type)) {
                        local(out,text(settings.getJSONObject("data"),"sql"),issues,key);
                        if (settings.get("mapping") instanceof JSONObject) out.put("mapping",pick(settings.getJSONObject("mapping"),"source","target"));
                        out.putAll(pick(settings,"display"));
                        if (out.containsKey("parentField")) target(text(out,"parentField"),bo,key,names,issues);
                    } else issue(issues,"UNKNOWN_CHOICE_SOURCE",key,"选项来源需核对组件配置");
                    break;
                case "AWSUI.Address":
                    String mode=text(settings,"addressType");out.put("addressType",mode);
                    JSONObject opts=settings.getJSONObject("addressSetting");
                    if (opts!=null) out.putAll(pick(opts,"choiceType","delimiter","leafType","range"));
                    boolean dept="dept".equals(mode);
                    String[] source=text(settings,dept?"deptSourceField":"sourceField").split(",",-1);
                    String[] dest=text(settings,dept?"deptTargetField":"targetField").split(",",-1);
                    if (source.length!=dest.length) issue(issues,"MAPPING_LENGTH",key,"地址簿源列与回填字段数量不一致");
                    JSONArray mapping=new JSONArray();
                    for (int i=0;i<Math.min(source.length,dest.length);i++) {
                        JSONObject column=new JSONObject(true);column.put("source",source[i].trim());column.put("target",dest[i].trim());
                        mapping.add(column);target(dest[i].trim(),bo,key,names,issues);
                    }
                    out.put("mapping",mapping);break;
                case "AWSUI.GridDictionary":
                    out.putAll(pick(settings,"multiple","mode","separator","sourceAppId"));
                    String file=text(settings,"dictionryName");out.put("dictionary",file);
                    if (settings.getBooleanValue("multiple")) {
                        if (multiple.containsKey(name)) out.put("gridMapping",multiple.get(name));
                        else issue(issues,"MULTI_MAPPING_UNCONFIRMED",key,"未识别标准多选子表回填配置，请查自定义脚本");
                    }
                    if (!app.equals(text(settings,"sourceAppId")) || !file.matches("[a-zA-Z0-9_-]+\\.xml")) {
                        issue(issues,"DICTIONARY_SCOPE",key,"仅展开同应用标准字典定义");break;
                    }
                    if (!dictionaries.containsKey(file)) {
                        if (dictionaries.size()>=24) {issue(issues,"DICTIONARY_LIMIT",key,"本次已读取 24 份字典");break;}
                        dictionaries.put(file,new GridDictionaryService(new PlatformCmdClient()).read(sid,app,file));
                    }
                    Element root=dictionaries.get(file);
                    if (root==null || !"dictionary".equals(root.getTagName())) {issue(issues,"MISSING_DICTIONARY",key,"字典定义未找到");break;}
                    out.put("title",value(root,"title"));out.put("pageSize",value(root,"page"));
                    local(out,value(root,"data"),issues,key);
                    JSONArray columns=new JSONArray();
                    for (Node n=root.getFirstChild();n!=null;n=n.getNextSibling()) {
                        if (!(n instanceof Element) || !"field".equals(n.getNodeName())) continue;
                        Element col=(Element)n;JSONObject row=new JSONObject(true);
                        row.put("source",value(col,"name"));row.put("title",value(col,"title"));row.put("target",value(col,"targetName"));
                        row.put("hidden",Boolean.parseBoolean(value(col,"hidden")));row.put("searchable",Boolean.parseBoolean(value(col,"filter")));
                        columns.add(row);target(value(col,"targetName"),bo,key,names,issues);
                    }
                    out.put("columns",columns);
                    if (out.containsKey("gridMapping")) {
                        JSONObject map=out.getJSONObject("gridMapping");
                        JSONArray expected=map.getJSONArray("columns");
                        boolean same=columns.size()==expected.size();
                        for(int i=0;same && i<columns.size();i++) {
                            JSONObject actual=columns.getJSONObject(i), planned=expected.getJSONObject(i);
                            same=text(actual,"source").equals(text(planned,"source")) && actual.getBooleanValue("hidden")==planned.getBooleanValue("hidden")
                                    && text(actual,"target").equals(i==map.getIntValue("keyIndex")?name:"");
                        }
                        if (!same) issue(issues,"GRID_MAPPING_DRIFT",key,"字典列顺序、隐藏键或回填目标与多选事件不一致");
                    }
                    break;
                case "AWSUI.File":out.putAll(pick(settings,"fileCount","fileMaxSize","anyFile","isEncrypt","manualSort"));break;
                default: break;
            }
        } catch (McpServiceException e) {issue(issues,"DICTIONARY_READ_FAILED",key,"读取字典定义失败，请核对来源");}
        catch (RuntimeException e) {issue(issues,"INVALID_COMPONENT",key,"组件设置无法完整解析");}
        return out;
    }
    static void local(JSONObject out,String sql,JSONArray issues,String key) {
        Matcher m=LOCAL.matcher(sql.trim());
        if (!m.matches()) {issue(issues,"CUSTOM_DATA_SOURCE",key,"来源超出简单单表查询范围，不推测取数逻辑");return;}
        out.put("sourceBo",m.group(1));
        if (m.group(2)!=null) {out.put("sourceParentField",m.group(2));out.put("parentField",m.group(3));}
    }
    private static void target(String field,String bo,String scope,Map<String,Set<String>> names,JSONArray issues) {
        if (!field.isEmpty() && !names.getOrDefault(bo,Collections.emptySet()).contains(field))
            issue(issues,"MAPPING_TARGET_MISSING",scope,"级联或映射目标字段不存在 "+field);
    }
}
