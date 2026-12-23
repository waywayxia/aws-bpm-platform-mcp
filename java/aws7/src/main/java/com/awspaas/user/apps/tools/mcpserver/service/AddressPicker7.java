package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.*;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.util.*;

/** Native PC user and department controls. Resolve the actual main BO at plan and apply. */
final class AddressPicker7 {
    private AddressPicker7() {}
    private static void require(boolean condition,String message) {
        if (!condition) throw new McpServiceException("INVALID_ADDRESS_PICKER",message);
    }
    static void validate(JSONObject request,boolean creation) {
        for (Object raw:ProcessGraph7.array(request,"fields")) if (raw instanceof JSONObject field && field.containsKey("addressPicker")) {
            require(creation,"仅支持新建表单时指定 addressPicker");
            component(field);
        }
    }
    static String component(JSONObject field) {
        require(field.get("addressPicker") instanceof JSONObject,"addressPicker 须为对象");
        JSONObject picker=field.getJSONObject("addressPicker");
        require(Set.of("type","multiple").containsAll(picker.keySet()) && (!picker.containsKey("multiple") || picker.get("multiple") instanceof Boolean),"选择器仅支持 type 和布尔 multiple");
        require(Collections.disjoint(field.keySet(),Set.of("componentId","component","componentSetting")),"选择器不能混用组件设置");
        for (String key:List.of("type","fieldType")) if(field.containsKey(key))require("TEXT".equalsIgnoreCase(field.getString(key)),"选择器使用 TEXT 字段");
        String type=picker.getString("type");require("user".equals(type)||"dept".equals(type),"选择器 type 仅支持 user 或 dept");
        return "user".equals(type)?"AWSUI.AddressUser":"AWSUI.AddressDepartment";
    }
    static JSONObject settings(JSONObject field,String label) {
        component(field);JSONObject picker=field.getJSONObject("addressPicker"),s=new JSONObject(true);
        String type=picker.getString("type");s.put("label",label);s.put("addressType",type);s.put("leafType",type);
        s.put("range","department");s.put("choiceType",picker.getBooleanValue("multiple")?"multiple":"single");
        s.put("deptRange","all");s.put("isLiveSearch",true);s.put("clearable",true);s.put("customSource",false);
        s.put("delimiter",",");s.put("separator",",");s.put("isAdvMode",true);s.put("isDisplayMap",false);
        s.put("dataSource",new JSONObject(Map.of("type","")));return s;
    }
    static String resolve(UserContext user,String app,String formId,JSONObject route){
        require(route.keySet().equals(Set.of("type","field")) && route.get("field") instanceof String,"formUser 仅传 type 和 field");
        String name=route.getString("field").toUpperCase(Locale.ROOT);
        require(name.matches("[A-Z][A-Z0-9_]{0,127}") && formId!=null && !formId.isBlank(),"需要有效表单和主表字段名");
        var form=FormCache.getInstance().getModel(formId);
        require(form!=null && !form.isDeleted() && ApplyPolicy.isAppAllowed(form.getAppId()) && form.getAppId().equals(app),"请选择同应用表单");
        JSONObject fc=FormDescribe7.designer(user.getSessionId(),app,formId,new JSONObject(Map.of("categoryName",form.getCategoryName())),new PlatformCmdClient());
        var bo=BOCache.getInstance().getModel(fc.getString("boDefId"));
        require(bo!=null && !bo.isDeleted() && app.equals(bo.getAppId()) && bo.getBoItems().stream().anyMatch(c->!c.isDeleted() && name.equalsIgnoreCase(c.getName()) && "TEXT".equals(c.getColumnType()) && "ENTITY".equals(c.getPersistenceType())),"需要主表持久化文本列");
        return qualified(fc,bo.getName(),name);
    }
    static String qualified(JSONObject fc,String bo,String name){
        int found=0;
        for(Object raw:ProcessGraph7.array(fc,"fields"))if(raw instanceof JSONObject f && name.equalsIgnoreCase(f.getString("fieldName"))){
            JSONObject s=f.getJSONObject("componentSetting");
            require(!f.getBooleanValue("isSysField") && "AWSUI.AddressUser".equals(f.getString("componentId")) && s!=null && "single".equals(s.getString("choiceType")) && !s.getBooleanValue("customSource"),"formUser 只能使用主表原生单选人员 UID 字段");
            found++;
        }
        require(found==1,"未找到唯一的主表人员字段");return bo+"."+name;
    }
}
