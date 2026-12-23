package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.*;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Flat dictionary create/read through the installed dictionary application's native ASLP. */
public final class KeyDictionaryService {
    static final String CALLER = "com.awspaas.user.apps.tools.mcpserver";
    private final PlatformCmdClient platform = new PlatformCmdClient();

    public synchronized Map<String,Object> execute(UserContext user,String action,Map<String,Object> payload) {
        admin(user);
        String appId=required(payload.get("appId"),"appId");
        if(!ApplyPolicy.isAppAllowed(appId))throw new McpServiceException("APP_NOT_ALLOWED","目标应用不在apply白名单");
        if(SDK.getAppAPI().getAppContext(appId)==null)throw new McpServiceException("APP_NOT_FOUND","目标应用不存在");
        String key=key(payload.get("dictKey"));
        JSONObject found=header(user,key);
        boolean created=false;
        if("dictionary.create".equals(action)) {
            JSONObject request=normalize(appId,payload);
            if(found!=null) {
                if(!appId.equals(found.getString("appId")))throw conflict("dictKey已属于其他应用");
                Map<String,Object> existing=read(user,appId,key,found);
                if(!request.getString("dictName").equals(found.getString("dictName"))
                        || found.getIntValue("isTree")!=0 || !sameItems(request.getJSONArray("items"),(JSONArray)existing.get("items")))
                    throw conflict("字典已存在但内容不同；本入口不覆盖已有维护数据，请通过原生维护页调整");
                existing.put("created",false);return existing;
            }
            JSONArray dictionaries=new JSONArray();dictionaries.add(request);
            JSONArray siblings=aslp(user,"queryKVDict",Map.of("appId",appId)).getJSONArray("list");
            for(Object value:siblings)if(value instanceof JSONObject sibling && request.getString("dictName").equals(sibling.getString("dictName")))
                throw conflict("同应用已存在同名字典，请使用已有dictKey");
            JSONObject response=aslp(user,"importDict",Map.of("action","install","data",new JSONObject(Map.of("kvDict",dictionaries)).toJSONString()));
            found=header(user,key);
            if(found==null || response.getIntValue("count")!=request.getJSONArray("items").size())
                throw new McpServiceException("DICTIONARY_PARTIAL","原生导入未完全确认；先用dictionary.get回读，不要重建或自动升级");
            created=true;
        }
        if(found==null)throw new McpServiceException("MODEL_NOT_FOUND","基础字典不存在");
        Map<String,Object> result=read(user,appId,key,found);
        if(created) {
            JSONArray expected=normalize(appId,payload).getJSONArray("items");
            if(!sameItems(expected,(JSONArray)result.get("items")))throw new McpServiceException("DICTIONARY_PARTIAL","字典已写入但选项回读不一致；保留现场并检查原生维护页/缓存");
            result.put("created",true);
        }
        return result;
    }
    Map<String,Object> read(UserContext user,String appId,String key,JSONObject found) {
        if(!appId.equals(found.getString("appId")))throw conflict("字典所属应用不匹配");
        JSONArray items=aslp(user,"queryKVData",Map.of("dictKey",key,"lang","cn","isActive",false)).getJSONArray("items");
        JSONArray enabled=aslp(user,"queryKVData",Map.of("dictKey",key,"lang","cn")).getJSONArray("items");
        Map<String,Object> result=new LinkedHashMap<>();result.put("appId",appId);result.put("dictKey",key);result.put("name",found.getString("dictName"));result.put("isTree",found.getIntValue("isTree")!=0);result.put("items",normalizeRead(items));result.put("activeItems",normalizeRead(enabled));result.put("verified",true);return result;
    }
    JSONObject header(UserContext user,String key) {
        JSONArray rows=aslp(user,"queryKVDict",Map.of("dictKey",key)).getJSONArray("list");
        return rows==null||rows.isEmpty()?null:rows.getJSONObject(0);
    }
    private JSONObject aslp(UserContext user,String name,Map<String,Object> payload) {
        return platform.call(user.getSessionId(),"API_CALL_ASLP",Map.of("sourceAppId",CALLER,"aslp","aslp://com.actionsoft.apps.dict/"+name,"params",JSON.toJSONString(payload).replace(" ","\\u0020"),"authentication",user.getSessionId()));
    }
    static JSONObject normalize(String appId,Map<String,Object> payload) {
        String key=key(payload.get("dictKey")),name=required(payload.get("name"),"name");
        if(name.length()>100)throw invalid("name最多100字符");
        JSONArray input=JSON.parseArray(JSON.toJSONString(payload.get("items")));
        if(input==null||input.isEmpty()||input.size()>100)throw invalid("items需要1至100个选项");
        JSONArray items=new JSONArray();Set<String> codes=new HashSet<>();int index=0;
        boolean cascade=input.stream().anyMatch(o->o instanceof JSONObject row && row.containsKey("parentCode"));
        for(Object value:input) {
            if(!(value instanceof JSONObject item))throw invalid("选项必须是对象");
            String code=required(item.get("code"),"items.code");
            if(!code.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")||!codes.add(code.toUpperCase(Locale.ROOT)))throw invalid("选项编码格式错误或重复");
            String title=required(item.get("name"),"items.name");if(title.length()>100)throw invalid("选项名称最多100字符");
            index++;int order=item.containsKey("order")?item.getIntValue("order"):index*10;
            boolean active=!item.containsKey("active")||item.getBooleanValue("active");
            JSONObject normalized=new JSONObject(true);normalized.put("dictKey",key);normalized.put("itemNo",code);normalized.put("cnName",title);normalized.put("enName","");normalized.put("big5Name","");normalized.put("orderIndex",order);normalized.put("isActive",active?1:0);normalized.put("isLeaf",1);normalized.put("pNo","");
            for(int i=1;i<=10;i++)normalized.put("extText"+i,"");for(int i=1;i<=5;i++)normalized.put("extInt"+i,0);for(int i=1;i<=3;i++)normalized.put("extDouble"+i,0);
            if (cascade) {
                String parent=required(item.get("parentCode"),"parentCode");
                if(!parent.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}"))throw invalid("上级编码格式错误");
                normalized.put("extText1",parent);
            }
            // The 2.1.1 importer dereferences both values with equals(""). Null fails after header creation.
            normalized.put("extDate1","");normalized.put("extDate2","");items.add(normalized);
        }
        JSONObject result=new JSONObject(true);result.put("appId",appId);result.put("dictKey",key);result.put("dictName",name);result.put("items",items);result.put("isTree",0);result.put("isSys",0);result.put("isCache",1);result.put("memo","");result.put("dictCategory","");result.put("componentSetting","");
        try(var in=KeyDictionaryService.class.getResourceAsStream("/key-dictionary-meta.json")) {
            if(in==null)throw new IllegalStateException("missing dictionary meta resource");
            result.put("dictMeta",JSON.parseObject(new String(in.readAllBytes(),StandardCharsets.UTF_8)));
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
        if (cascade) {
            JSONObject meta=result.getJSONObject("dictMeta").getJSONObject("optionsSet").getJSONObject("EXTTEXT1");
            meta.put("enabled","true");meta.put("title","上级编码");
        }
        return result;
    }
    static JSONArray normalizeRead(JSONArray rows) {
        JSONArray out=new JSONArray();if(rows==null)return out;
        for(Object value:rows)if(value instanceof JSONObject item){JSONObject r=new JSONObject(true);r.put("code",item.getString("ITEMNO"));r.put("name",item.getString("CNNAME"));r.put("order",item.getIntValue("ORDERINDEX"));r.put("active",item.getBooleanValue("ISACTIVE"));if(!ModelPlanService.text(item.get("EXTTEXT1")).isEmpty())r.put("parentCode",item.getString("EXTTEXT1"));out.add(r);}
        return out;
    }
    static boolean sameItems(JSONArray expected,JSONArray actual) {
        if(expected==null||actual==null||expected.size()!=actual.size())return false;
        Map<String,String> a=new TreeMap<>(),b=new TreeMap<>();
        for(Object v:expected){JSONObject r=(JSONObject)v;a.put(r.getString("itemNo"),r.getString("cnName")+"|"+r.getIntValue("orderIndex")+"|"+(r.getIntValue("isActive")==1)+"|"+ModelPlanService.text(r.get("extText1")));}
        for(Object v:actual){JSONObject r=(JSONObject)v;b.put(r.getString("code"),r.getString("name")+"|"+r.getIntValue("order")+"|"+r.getBooleanValue("active")+"|"+ModelPlanService.text(r.get("parentCode")));}
        return a.equals(b);
    }
    static void admin(UserContext user){if(!SDK.getPermAPI().isSystemAdministrator(user.getUID()))throw new McpServiceException("FORBIDDEN","字典建模需要管理员会话");}
    static String required(Object value,String name){String s=ModelPlanService.text(value);if(s.isEmpty())throw invalid("缺少"+name);return s;}
    static String key(Object value){String s=required(value,"dictKey");if(!s.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}"))throw invalid("dictKey须为字母数字点横线下划线");return s;}
    static McpServiceException invalid(String msg){return new McpServiceException("INVALID_ARGUMENT",msg);}
    static McpServiceException conflict(String msg){return new McpServiceException("DICTIONARY_CONFLICT",msg);}
}
