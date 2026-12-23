package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.awspaas.user.apps.tools.mcpserver.service.FormDictionaryService.*;
import static com.awspaas.user.apps.tools.mcpserver.service.KeyDictionaryService.invalid;

/** Native createCD definition and PC refRecord button. No caller SQL or script. */
final class GridReference7 {
    record Plan(JSONObject dictionary,JSONArray buttons,JSONObject button,boolean bound) {}
    static BOModel local(String app,String name){
        BOModel bo=BOCache.getInstance().getModelByEntityName(name);
        if(bo==null || bo.isDeleted() || !app.equals(bo.getAppId()) || !name.startsWith("BO_EU_")
                || !"TABLE".equals(bo.getEntityType()) || !com.actionsoft.bpms.bo.design.util.BOUtil.isLocal(bo.getTarget()))
            throw invalid("关联录入仅支持同应用本地 BO_EU_ 表");
        return bo;
    }
    static String sql(String table,List<String> names,Map<String,String> filters){
        List<String> clauses=new ArrayList<>();
        if(filters.containsKey("ownerField"))clauses.add(identifier(filters.get("ownerField"))+"='@uid'");
        if(filters.containsKey("departmentField"))clauses.add(identifier(filters.get("departmentField"))+"='@departmentId()'");
        if(filters.containsKey("positiveField"))clauses.add(identifier(filters.get("positiveField"))+">0");
        if(filters.containsKey("enabledField"))clauses.add(identifier(filters.get("enabledField"))+"='Y'");
        return "SELECT ID,"+String.join(",",names.stream().map(FormDictionaryService::identifier).toList())+" FROM "+identifier(table)
                +(clauses.isEmpty()?"":" WHERE "+String.join(" AND ",clauses))+" ORDER BY "+identifier(names.get(0))+",ID";
    }
    static JSONObject button(String title,String file,String app,String category,String id){
        JSONObject button=JSON.parseObject("""
          {position:'left',showPC:true,showMobile:false,btnType:'btn',type:'btn',params:{},isDisplay:true,isDisable:false,
           checkedAppears:false,useDisplay:false,useDisable:false,ui:{border:true,styleType:'default',size:'small',type:'common',
           prefix:{color:'',icon:''},suffix:{color:'',icon:''},radius:4},rule:{afterJavaScript:'',beforeJavaScript:'',
           display:{ruleCondition:[],ruleType:1,isAC:false},disable:{ruleCondition:[],ruleType:1,isAC:false},
           verify:{ruleCondition:[]},style:{ruleCondition:[]}},op:{action:'refRecord',config:{saveBO:false,autoInsert:false,
           repeatSelect:false,dict:{formCascadeField:{mainFormCascadeField:[],gridFormCascadeField:[]},isDefaultSelectData:true,
           isSaveForm:false,isCheckNotNull:true}}}}
          """);
        button.put("id","obj_"+id.replace("-",""));button.put("text",title);
        button.getJSONObject("op").getJSONObject("config").getJSONObject("dict").putAll(Map.of("fileName",file,"id",id,"appId",app,"categoryName",category,"dictTitle",title));
        return button;
    }
    static Plan plan(FormModel form,JSONObject fc,Map<String,Object> payload,String uid){
        if(payload.containsKey("fieldName"))throw invalid("targetGrid 与 fieldName 不能同时传");
        String app=form.getAppId(),name=identifier(payload.get("targetGrid")),src=identifier(payload.get("sourceBo"));
        BOModel target=local(app,name),source=local(app,src);
        if(name.equals(src))throw invalid("来源表和目标子表不能相同");
        JSONArray grids=ProcessGraph7.array(fc,"grids");
        JSONObject grid=find(grids,"boDefName",name);
        if(grid==null || !target.getId().equals(grid.getString("boDefId")) || grids.stream().filter(o->name.equals(((JSONObject)o).getString("boDefName"))).count()!=1)
            throw invalid("请指定唯一绑定的 Ajax 子表");
        JSONObject setting=grid.getJSONObject("gridSetting");
        if(setting==null || !"AWSUI.AjaxTable".equals(setting.getString("componentId")) || setting.getJSONObject("toolbar")==null)throw invalid("需要 Ajax 子表工具条");
        JSONObject toolbar=setting.getJSONObject("toolbar"),group=find(ProcessGraph7.array(toolbar,"customBtn"),"type","toolbarLeft");
        if(group==null || group.getJSONArray("list")==null)throw invalid("未找到子表左侧工具条");
        JSONArray buttons=group.getJSONArray("list");
        List<JSONObject> cols=columns(payload,source,target,null);List<String> names=new ArrayList<>();
        for(JSONObject c:cols){
            String dest=c.getString("targetName");
            if(dest.isEmpty() || find(grid.getJSONArray("columnModel"),"fieldName",dest)==null)throw invalid("关联录入各列须映射到子表实际字段");
            names.add(c.getString("name"));
        }
        Map<String,String> filters=new HashMap<>();
        for(String key:List.of("ownerField","departmentField","positiveField","enabledField"))if(payload.containsKey(key)){
            String column=identifier(payload.get(key));var field=boField(source,column);
            if(field==null || !(key.equals("positiveField")?"NUMBER":"TEXT").equals(field.getColumnType()))throw invalid("筛选字段不存在或类型不匹配");
            filters.put(key,column);
        }
        String title=payload.containsKey("title")?KeyDictionaryService.required(payload.get("title"),"title"):"关联录入";
        if(title.length()>60)throw invalid("标题过长");
        String id=UUID.nameUUIDFromBytes((app+":"+form.getId()+":"+grid.getString("id")+":refRecord").getBytes(StandardCharsets.UTF_8)).toString();
        String file=id+".xml";JSONObject btn=button(title,file,app,form.getCategoryName(),id);
        boolean bound=false;
        for(Object existing:buttons){JSONObject entry=(JSONObject)existing;
            if(btn.get("id").equals(entry.get("id")) || title.equals(entry.get("text"))){
                if(bound || !btn.get("op").equals(entry.get("op")) || !title.equals(entry.get("text")) || !btn.get("id").equals(entry.get("id")))
                    throw KeyDictionaryService.conflict("子表已有同名或不同设置的关联录入按钮");
                bound=true;
            }
        }
        cols.add(0,JSON.parseObject("{name:'ID',targetName:'未指定',title:'ID',targetTitle:'',nameType:'文本',width:'100',filter:false,hidden:true,DWID:'',uicomponent:'',exact:false,uiref:{},info:{}}"));
        JSONObject d=FormDictionaryService.grid(app,form,grid,file,title,sql(src,names,filters),pageSize(payload.get("pageSize")),cols,uid);
        d.put("dictType","createCD");d.put("target",name);d.put("isCheckNotNull",true);
        d.put("targetSourceConfig",JSON.parseObject(d.getJSONObject("targetSourceConfig").toJSONString()));
        d.getJSONObject("targetSourceConfig").getJSONObject("formSourceSetting").put("name",target.getTitle());
        if(!bound)toolbar.put("default",false);
        return new Plan(d,buttons,btn,bound);
    }
}
