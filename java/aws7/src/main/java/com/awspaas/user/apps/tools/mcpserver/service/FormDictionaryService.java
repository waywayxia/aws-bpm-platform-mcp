package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.*;
import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.*;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 7 designer JSON binding, scoped to existing main-table dictionary controls. */
public final class FormDictionaryService {
    private final PlatformCmdClient platform=new PlatformCmdClient();
    private final KeyDictionaryService dictionaries=new KeyDictionaryService();
    private static final Set<String> TEXT_COMPONENTS=Set.of("AWSUI.Text","AWSUI.ComboBox","AWSUI.GridDictionary");

    public synchronized Map<String,Object> execute(UserContext user,String action,Map<String,Object> payload) {
        KeyDictionaryService.admin(user);
        String formId=KeyDictionaryService.required(payload.get("formDefId"),"formDefId");
        FormModel model=FormCache.getInstance().getModel(formId);
        if(model==null||model.isDeleted())throw new McpServiceException("MODEL_NOT_FOUND","表单不存在");
        String app=model.getAppId();if(!ApplyPolicy.isAppAllowed(app))throw new McpServiceException("APP_NOT_ALLOWED","表单应用不在apply白名单");
        JSONObject nativeDefine=read(user,model),fc=nativeDefine.getJSONObject("formConfig");
        if("form.configure.grid_dictionary".equals(action)) {
            if(payload.containsKey("targetGrid"))return reference(user,model,nativeDefine,payload);
            for(String filter:List.of("ownerField","departmentField","positiveField","enabledField"))if(payload.containsKey(filter))
                throw KeyDictionaryService.invalid("候选过滤参数仅适用于 targetGrid");
        }
        String fieldName=identifier(payload.get("fieldName"));JSONObject field=find(fc.getJSONArray("fields"),"fieldName",fieldName);
        if(field==null||field.getBooleanValue("isSysField")||!"TEXT".equals(field.getString("fieldType"))||!TEXT_COMPONENTS.contains(field.getString("componentId")))throw KeyDictionaryService.invalid("触发字段须为主表文本/列表/关联选择组件");
        BOModel target=BOCache.getInstance().getModel(fc.getString("boDefId"));
        if(target==null)throw new McpServiceException("MODEL_NOT_FOUND","主BO不存在");
        String component,title=ModelPlanService.text(field.get("label"));JSONObject settings=field.getJSONObject("componentSetting");
        if(settings==null)settings=new JSONObject(true);else settings=JSON.parseObject(settings.toJSONString());
        boolean created=false;
        JSONObject pendingGrid=null;
        Map<String,Object> result=new LinkedHashMap<>();result.put("appId",app);result.put("formDefId",formId);result.put("fieldName",fieldName);
        if(action.equals("form.configure.key_dictionary")) {
            boolean depends=false;
            var context=com.actionsoft.sdk.local.SDK.getAppAPI().getAppContext(app);
            if(context!=null&&context.getRequires()!=null)for(var requirement:context.getRequires())
                if("com.actionsoft.apps.dict".equals(requirement.getAppId()))depends=true;
            if(!depends)throw new McpServiceException("DICTIONARY_DEPENDENCY_REQUIRED","业务应用须先在应用配置声明关联依赖com.actionsoft.apps.dict；否则列表取数为空。此工具不修改应用依赖");
            String key=KeyDictionaryService.key(payload.get("dictKey"));
            Map<String,Object> dictionary=dictionaries.execute(user,"dictionary.get",Map.of("appId",app,"dictKey",key));
            if(Boolean.TRUE.equals(dictionary.get("isTree")))throw KeyDictionaryService.invalid("最小列表入口仅支持平面字典");
            component="AWSUI.ComboBox";
            JSONObject source=new JSONObject(true);source.put("type","KEYDICT");source.put("name","关联字典");source.put("dictAppId",app);source.put("keydict",key);source.put("codeRule","");source.put("filterField","");source.put("filterMethod","");source.put("filterValue","");source.put("showFilterField",false);source.put("config",new JSONObject(true));
            if(payload.containsKey("parentField")) {
                String parent=identifier(payload.get("parentField"));
                JSONObject upstream=find(fc.getJSONArray("fields"),"fieldName",parent);
                if(parent.equals(fieldName) || upstream==null || !"AWSUI.ComboBox".equals(upstream.getString("componentId")))
                    throw KeyDictionaryService.invalid("上级须为同一主表另一单选基础字典");
                JSONObject cfg=upstream.getJSONObject("componentSetting");
                JSONObject ds=cfg.getJSONObject("dataSource");
                if(ds==null || !"KEYDICT".equals(ds.getString("type")) || cfg.getBooleanValue("multiple") || !app.equals(ds.getString("dictAppId")) || cfg.containsKey("cascade"))
                    throw KeyDictionaryService.invalid("仅支持同应用两级单选基础字典");
                var master=dictionaries.execute(user,"dictionary.get",Map.of("appId",app,"dictKey",ds.getString("keydict")));
                cascade(settings,source,parent,(JSONArray)master.get("items"),(JSONArray)dictionary.get("items"));
            }
            JSONObject oldSource=settings.getJSONObject("dataSource");
            if(sourceConflict(oldSource,source,field.getString("componentId")))throw KeyDictionaryService.conflict("字段已绑定不同数据源，需在原生设计器明确修改");
            if("AWSUI.GridDictionary".equals(field.getString("componentId")))throw KeyDictionaryService.conflict("触发字段已是关联选择组件");
            settings.put("dataSource",source);settings.put("multiple",false);settings.put("separator",",");settings.put("placeholder","请选择");settings.put("isAdvance",false);settings.put("display","");
            result.put("dictKey",key);result.put("optionCount",((JSONArray)dictionary.get("activeItems")).size());
        } else {
            if("AWSUI.ComboBox".equals(field.getString("componentId")))throw KeyDictionaryService.conflict("触发字段已是列表组件");
            String sourceName=identifier(payload.get("sourceBo"));BOModel source=BOCache.getInstance().getModelByEntityName(sourceName);
            if(source==null||source.isDeleted()||!app.equals(source.getAppId())||!sourceName.startsWith("BO_EU_")||!"TABLE".equals(source.getEntityType())||!com.actionsoft.bpms.bo.design.util.BOUtil.isLocal(source.getTarget()))throw KeyDictionaryService.invalid("sourceBo须为同应用本地BO_EU_实体表");
            List<JSONObject> columns=columns(payload,source,target,fieldName);
            for(JSONObject column:columns) {
                String targetName=column.getString("targetName");
                if(!targetName.isEmpty()&&find(fc.getJSONArray("fields"),"fieldName",targetName)==null)
                    throw KeyDictionaryService.invalid("回填目标必须存在于当前主表，不能只有BO列："+targetName);
            }
            String sql=sql(sourceName,columns);
            int size=pageSize(payload.get("pageSize"));
            String dictTitle=payload.containsKey("title")?KeyDictionaryService.required(payload.get("title"),"title"):title;
            if(dictTitle.length()>100)throw KeyDictionaryService.invalid("title最多100字符");
            String name="dic_"+UUID.nameUUIDFromBytes((app+":"+formId+":"+fieldName).getBytes(StandardCharsets.UTF_8)).toString().replace("-","")+".xml";
            String currentName=ModelPlanService.text(settings.get("dictionryName"));
            if(!currentName.isEmpty()&&!name.equals(currentName))throw KeyDictionaryService.conflict("字段已绑定其他关联选择字典");
            JSONObject desired=grid(app,model,fc,name,dictTitle,sql,size,columns,user.getUID());
            JSONObject existing=readGrid(user,app,name);
            if(existing!=null) {
                if(!sameGrid(existing,desired))throw KeyDictionaryService.conflict("字典文件已存在但配置不同；不覆盖已有查询或映射");
            } else {
                pendingGrid=desired;created=true;
            }
            component="AWSUI.GridDictionary";
            settings.put("dictionryName",name);settings.put("dictionaryNameInfo",new JSONObject(Map.of("appId",app,"id",name.substring(0,name.length()-4),"title",dictTitle,"categoryName",model.getCategoryName())));settings.put("mode","dialog");settings.put("multiple",false);settings.put("separator",",");settings.put("isAllowSearch",true);settings.put("isFuzzySearch",true);settings.put("isDefaultSelectData",true);settings.put("display","");settings.put("placeholder","请选择");settings.put("dictionaryExtConditions",new JSONArray());settings.put("clearField",String.join(",",columns.stream().map(c->c.getString("targetName")).filter(s->!s.isEmpty()).toList()));
            result.put("dictionaryName",name);result.put("dictionaryId",desired.getString("id"));result.put("created",created);result.put("pageSize",size);result.put("sourceBo",sourceName);result.put("columns",columns);
        }
        settings.put("label",title);
        settings.putIfAbsent("prefix",new JSONObject(Map.of("icon","","color","")));
        settings.putIfAbsent("suffix",new JSONObject(Map.of("icon","","color","")));
        settings.putIfAbsent("prepend","");settings.putIfAbsent("append","");
        BOItemModel boField=boField(target,fieldName);
        JSONObject boSetting=ModelPlanService.text(boField.getComponentSetting()).isEmpty()?new JSONObject():JSON.parseObject(boField.getComponentSetting());
        if (sourceConflict(boSetting.getJSONObject("dataSource"),settings.getJSONObject("dataSource"),boField.getComponentId()))
            throw KeyDictionaryService.conflict("BO字段已配置不同数据源；原生取数按BO字段读取，不能覆盖");
        String boDictionary=ModelPlanService.text(boSetting.get("dictionryName"));
        if(!boDictionary.isEmpty()&&!boDictionary.equals(settings.getString("dictionryName")))
            throw KeyDictionaryService.conflict("BO字段已绑定其他关联选择字典");
        // The native BO display save may add platform defaults such as hrefSelect=false.
        boolean boChanged=!component.equals(boField.getComponentId())||!containsSettings(boSetting,settings);
        // All target and BO binding conflicts are checked before the first resource write.
        if(pendingGrid!=null) {
            saveGrid(user,pendingGrid);
            JSONObject checkedGrid=readGrid(user,app,pendingGrid.getString("dictName"));
            if(checkedGrid==null||!sameGrid(checkedGrid,pendingGrid))throw new McpServiceException("DICTIONARY_PARTIAL","字典已保存但配置回读未确认；先核对设计器后以相同参数重试");
        }
        if(boChanged) {
            Map<String,String> params=new LinkedHashMap<>();params.put("boDefId",target.getId());params.put("mapId",boField.getId());params.put("componentId",component);
            params.put("componentSetting",Base64.getEncoder().encodeToString(settings.toJSONString().getBytes(StandardCharsets.UTF_8)));
            params.put("columnWidth",String.valueOf(boField.getColumnWidth()));params.put("inputWidth","");params.put("inputHeight","");params.put("componentExtendCode",ModelPlanService.text(boField.getComponentExtendCode()));params.put("tooltip",ModelPlanService.text(boField.getTooltip()));params.put("displayRule",ModelPlanService.text(boField.getDisplayRule()));
            platform.call(user.getSessionId(),"CONSOLE_M_BO_DESIGN_DISPLAY_SAVE",params);
            BOItemModel checkedBo=boField(BOCache.getInstance().getModel(target.getId()),fieldName);
            JSONObject actual=JSON.parseObject(checkedBo.getComponentSetting());
            if(!component.equals(checkedBo.getComponentId())||!containsSettings(actual,settings))throw new McpServiceException("DICTIONARY_PARTIAL","BO显示配置已写入但回读不一致；先核对再重试");
            settings=actual;
        } else {
            settings=boSetting;
        }
        result.put("boFieldShared",true);result.put("boChanged",boChanged);
        boolean changed=!component.equals(field.getString("componentId"))||!settings.equals(field.getJSONObject("componentSetting"));
        if(changed) {
            field.put("componentId",component);field.put("componentSetting",settings);
            patchLayout(fc.getJSONArray("layout"),field.getString("id"),component);patchLayout(fc.getJSONArray("layoutMobile"),field.getString("id"),component);
            nativeDefine.put("isCreate",false);nativeDefine.put("deleteField",new JSONObject(true));nativeDefine.put("renameFlat",new JSONObject(true));
            platform.call(user.getSessionId(),"CONSOLE_M_FORM_DESIGNER_SAVE",Map.of("appId",app,"categoryName",model.getCategoryName(),"id",formId,"formItemId","","extParam","","define",nativeDefine.toJSONString().replace(" ","\\u0020")));
        }
        JSONObject checked=find(read(user,model).getJSONObject("formConfig").getJSONArray("fields"),"fieldName",fieldName);
        if(checked==null||!component.equals(checked.getString("componentId"))||!settings.equals(checked.getJSONObject("componentSetting")))throw new McpServiceException("DICTIONARY_PARTIAL","表单绑定回读不一致；检查设计器后再重试");
        result.put("component",component);result.put("changed",changed);result.put("verified",true);return result;
    }
    private Map<String,Object> reference(UserContext user,FormModel form,JSONObject context,Map<String,Object> payload){
        var plan=GridReference7.plan(form,context.getJSONObject("formConfig"),payload,user.getUID());
        JSONObject dict=plan.dictionary();String file=dict.getString("dictName"),app=form.getAppId();
        JSONObject current=readGrid(user,app,file,"createCD");
        if(current!=null && !sameGrid(current,dict))throw KeyDictionaryService.conflict("关联录入映射或筛选有变化，请先核对原配置");
        if(current==null){
            saveGrid(user,dict);JSONObject saved=readGrid(user,app,file,"createCD");
            if(saved==null || !sameGrid(saved,dict))throw new McpServiceException("DICTIONARY_PARTIAL","关联录入字典已提交，回读不一致");
        }
        if(!plan.bound()){
            plan.buttons().add(plan.button());context.put("isCreate",false);context.put("deleteField",new JSONObject());context.put("renameFlat",new JSONObject());
            platform.call(user.getSessionId(),"CONSOLE_M_FORM_DESIGNER_SAVE",Map.of("appId",app,"categoryName",form.getCategoryName(),"id",form.getId(),"formItemId","","extParam","","define",context.toJSONString().replace(" ","\\u0020")));
            if(!GridReference7.plan(form,read(user,form).getJSONObject("formConfig"),payload,user.getUID()).bound())
                throw new McpServiceException("DICTIONARY_PARTIAL","关联录入按钮未通过回读");
        }
        return Map.of("verified",true,"created",current==null,"changed",!plan.bound(),"dictionaryName",file,"targetGrid",dict.getString("target"),"buttonId",plan.button().getString("id"),"pageSize",dict.getIntValue("page"));
    }
    private JSONObject read(UserContext user,FormModel form) {
        JSONObject data=platform.call(user.getSessionId(),"CONSOLE_M_FORM_DESIGNER_PLUS_GETJSON",Map.of("appId",form.getAppId(),"formDefId",form.getId(),"categoryName",form.getCategoryName(),"formTitle","","formItemId","","templateId","","extParam",""));
        JSONObject context=data.getJSONObject("formContext");if(context==null||context.getJSONObject("formConfig")==null)throw new McpServiceException("FORM_BASELINE_REQUIRED","无法读取表单基线");return context;
    }
    private JSONObject readGrid(UserContext user,String app,String name) {
        return readGrid(user,app,name,"dic");
    }
    private JSONObject readGrid(UserContext user,String app,String name,String type) {
        JSONObject d=platform.call(user.getSessionId(),"CONSOLE_M_XMLDICT_MAIN_PAGE_JSON",Map.of("appId",app,"type",type,"dictName",name,"isCreateNotSaveModel","false"));
        if(d.getJSONObject("dataSourceConfig")==null||d.getJSONObject("dataSourceConfig").isEmpty())return null;
        d.remove("sid");return d;
    }
    private void saveGrid(UserContext user,JSONObject grid) {
        Map<String,String> params=new LinkedHashMap<>();grid.forEach((k,v)->params.put(k,v instanceof JSONObject||v instanceof JSONArray?JSON.toJSONString(v):String.valueOf(v)));
        params.put("dataSourceConfig",Base64.getEncoder().encodeToString(params.get("dataSourceConfig").getBytes(StandardCharsets.UTF_8)));
        platform.call(user.getSessionId(),"CONSOLE_M_XMLDICT_FILE_SAVE_CONTENT",params);
    }
    static JSONObject grid(String app,FormModel form,JSONObject fc,String name,String title,String sql,int page,List<JSONObject> cols,String uid) {
        JSONObject g=new JSONObject(true);g.put("appId",app);g.put("id",name.substring(0,name.length()-4));g.put("dictName",name);g.put("dictTitle",title);g.put("categoryName",form.getCategoryName());g.put("dictType","dic");g.put("designVersion",2);g.put("page",page);g.put("isPaging",true);g.put("isAllowPage",true);g.put("isDefaultSelectData",true);g.put("isShowChoose",false);g.put("isSaveForm",false);g.put("isCheckNotNull",false);g.put("isAftersaveAlert",false);g.put("wordWrap",false);g.put("isCreateNotSaveModel",true);g.put("administrator",uid);g.put("createUser",uid);g.put("jsBefore","");g.put("jsAfter","");g.put("loadAfter","");g.put("target","");g.put("configParam",new JSONObject(true));g.put("targetInfo",new JSONObject(true));
        g.put("dataSourceConfig",new JSONObject(Map.of("dataSourceType","sqlDataSource","formDataSetting",new JSONObject(),"boDataSetting",new JSONObject(),"sqlDataSetting",new JSONObject(Map.of("label","本地数据源","type","local","value","AWSDBData","sql",sql)),"ccDataSetting",new JSONObject(),"dataFlowDataSetting",new JSONObject())));
        g.put("targetSourceConfig",new JSONObject(Map.of("formSourceSetting",new JSONObject(Map.of("id",fc.getString("boDefId"),"name",fc.getString("boDefName"),"categoryName",form.getCategoryName(),"appId",app,"formID",form.getId())),"dwSourceSetting",new JSONObject(),"dsSourceSetting",new JSONObject(),"targetSourceType","formTargetSource")));
        g.put("columnFields",new JSONArray(new ArrayList<Object>(cols)));return g;
    }
    static boolean sameGrid(JSONObject a,JSONObject b) {
        for(String k:List.of("appId","id","dictTitle","page","dataSourceConfig","targetSourceConfig","isDefaultSelectData"))if(!Objects.equals(a.get(k),b.get(k)))return false;
        JSONArray aa=a.getJSONArray("columnFields"),bb=b.getJSONArray("columnFields");if(aa==null||aa.size()!=bb.size())return false;
        for(int i=0;i<aa.size();i++)for(String k:List.of("name","targetName","title","nameType","filter","hidden","exact"))if(!Objects.equals(aa.getJSONObject(i).get(k),bb.getJSONObject(i).get(k)))return false;
        return true;
    }
    static List<JSONObject> columns(Map<String,Object> payload,BOModel source,BOModel target,String trigger) {
        JSONArray input=JSON.parseArray(JSON.toJSONString(payload.get("columns")));if(input==null||input.isEmpty()||input.size()>30)throw KeyDictionaryService.invalid("columns需1至30列");
        List<JSONObject> out=new ArrayList<>();Set<String> seen=new HashSet<>(),targets=new HashSet<>();boolean visible=false;
        for(Object value:input) {
            if(!(value instanceof JSONObject item))throw KeyDictionaryService.invalid("列必须是对象");
            String name=identifier(item.get("source"));BOItemModel field=boField(source,name);if(field==null||!seen.add(name))throw KeyDictionaryService.invalid("源字段不存在或重复");
            String destination=ModelPlanService.text(item.get("target"));
            if(!destination.isEmpty()){destination=identifier(destination);BOItemModel targetField=boField(target,destination);if(targetField==null||!targets.add(destination))throw KeyDictionaryService.invalid("目标字段不存在或重复");if(!Set.of("TEXT","NUMBER").contains(targetField.getColumnType())||!targetField.getColumnType().equals(field.getColumnType()))throw KeyDictionaryService.invalid("最小映射仅支持同类型的文本或数字字段");}
            boolean hidden=item.getBooleanValue("hidden");visible|=!hidden;String label=ModelPlanService.text(item.get("title"));if(label.isEmpty())label=field.getTitle();
            JSONObject c=new JSONObject(true);c.put("name",name);c.put("targetName",destination);c.put("targetTitle",label);c.put("title",label);c.put("nameType","NUMBER".equals(field.getColumnType())?"数值":"文本");c.put("uicomponent","文本");c.put("uiref",new JSONObject(true));c.put("filter",item.containsKey("searchable")?item.getBooleanValue("searchable"):!hidden);c.put("hidden",hidden);c.put("exact",false);c.put("width","150");c.put("DWID","");out.add(c);
        }
        if((trigger!=null && !targets.contains(trigger))||!visible)throw KeyDictionaryService.invalid("至少一列回填触发字段且至少一列可见");return out;
    }
    static String sql(String bo,List<JSONObject> cols){return "SELECT "+String.join(",",cols.stream().map(c->identifier(c.get("name"))).toList())+" FROM "+identifier(bo)+" ORDER BY "+identifier(cols.get(0).get("name"))+",ID";}
    static int pageSize(Object value){if(value==null)return 10;String s=String.valueOf(value);if(!s.matches("[1-9][0-9]?")||Integer.parseInt(s)>50)throw KeyDictionaryService.invalid("pageSize为1至50");return Integer.parseInt(s);}
    static String identifier(Object value){String s=KeyDictionaryService.required(value,"标识").toUpperCase(Locale.ROOT);if(!s.matches("[A-Z][A-Z0-9_]{0,127}"))throw KeyDictionaryService.invalid("字段/BO名称格式错误");return s;}
    static BOItemModel boField(BOModel model,String name){if(model.getBoItems()==null)return null;for(BOItemModel item:model.getBoItems())if(!item.isDeleted()&&name.equalsIgnoreCase(item.getName())&&!FormDefineBuilder.SYSTEM_FIELDS.contains(name))return item;return null;}
    static void cascade(JSONObject settings,JSONObject source,String parent,JSONArray masters,JSONArray children) {
        Set<String> codes=new HashSet<>();for(Object m:masters)codes.add(((JSONObject)m).getString("code"));
        if(children.isEmpty() || children.stream().anyMatch(c->!codes.contains(((JSONObject)c).getString("parentCode"))))
            throw KeyDictionaryService.invalid("下级选项缺少有效的上级编码 EXTTEXT1");
        source.put("filterField","EXTTEXT1");source.put("filterMethod","=");source.put("showFilterField",true);
        source.put("filterValue","$["+parent+"]");settings.put("cascade",new JSONArray(new ArrayList<>(List.of(parent))));
    }
    static boolean sourceConflict(JSONObject actual,JSONObject expected,String component) {
        if(actual==null || ModelPlanService.text(actual.get("type")).isEmpty())return false;
        if("AWSUI.Text".equals(component)&&"NORMAL".equals(actual.getString("type")))return false;
        return !Objects.equals(actual,expected);
    }
    static boolean containsSettings(JSONObject actual,JSONObject expected){if(actual==null)return false;for(String k:expected.keySet())if(!Objects.equals(actual.get(k),expected.get(k)))return false;return true;}
    static JSONObject find(JSONArray rows,String key,String value){if(rows!=null)for(Object row:rows)if(row instanceof JSONObject o&&value.equals(o.getString(key)))return o;return null;}
    static void patchLayout(JSONArray rows,String fieldId,String component){if(rows==null)return;for(Object row:rows)if(row instanceof JSONObject o){if(fieldId.equals(o.getString("id")))o.put("componentId",component);patchLayout(o.getJSONArray("children"),fieldId,component);}}
}
