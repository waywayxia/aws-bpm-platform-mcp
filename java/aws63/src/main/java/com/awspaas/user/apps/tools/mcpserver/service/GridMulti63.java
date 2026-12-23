package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Preflight the complete PC script patch before creating a dictionary or touching BO settings. */
final class GridMulti63 {
    static final String SEPARATOR="；";
    final BOModel grid;
    final String unique;
    final int limit;
    final FormScripts63.Targets targets;
    private String before, after;
    private final String formId;

    static boolean enabled(Map<String,Object> payload) {
        if (payload.containsKey("multiple") && !(payload.get("multiple") instanceof Boolean))
            throw invalid("multiple 必须为布尔值");
        boolean multi=Boolean.TRUE.equals(payload.get("multiple"));
        if (!multi && (payload.containsKey("targetGrid") || payload.containsKey("uniqueField")))
            throw invalid("指定子表和唯一键时请使用 multiple=true");
        if (multi && (!payload.containsKey("targetGrid") || !payload.containsKey("uniqueField")))
            throw invalid("多选需要 targetGrid 和 uniqueField");
        return multi;
    }

    GridMulti63(FormModel form,String gridName,String key) {
        formId=form.getId(); unique=key;
        JSONObject content=(JSONObject)new ModelSnapshotService().discover("FORM",formId).content();
        targets=FormScripts63.Targets.from(content);
        if (!targets.grids.containsKey(gridName)) throw invalid("targetGrid 须是本表单唯一绑定的 Ajax 子表 BO");
        BOModel bo=BOCache.getInstance().getModelByEntityName(gridName);
        if (bo==null || bo.isDeleted() || !form.getAppId().equals(bo.getAppId()) || !gridName.startsWith("BO_EU_")
                || !"TABLE".equals(bo.getEntityType()) || !ModelPlanService.text(bo.getTarget()).isEmpty())
            throw invalid("目标子表须为同应用的本地业务表");
        grid=bo;
        FormItemModel binding=null;
        for (FormItemModel f:form.getFormItems()) if (f!=null && f.isGrid() && bo.getId().equals(f.getBoModelId())) {
            if (binding!=null) throw invalid("子表绑定重复");
            binding=f;
        }
        if (binding==null) throw invalid("找不到子表绑定");
        limit=binding.getPageLimit();
    }

    void prepare(String field,JSONArray columns,int index) {
        before=FormSourceService.requireTemplate(formId,"pc");
        JSONObject cfg=new JSONObject(true);
        cfg.put("field",field);cfg.put("grid",grid.getName());cfg.put("boId",grid.getId());cfg.put("columns",columns);
        cfg.put("keyIndex",index);cfg.put("keyTarget",columns.getJSONObject(index).getString("target"));
        cfg.put("separator",SEPARATOR);cfg.put("pageLimit",limit);
        after=patch(before,cfg,targets);
    }

    boolean install() {
        FormSourceService.replaceTemplate(formId,"pc",before,after);
        return !before.equals(after);
    }

    static String patch(String html,JSONObject cfg,FormScripts63.Targets targets) {
        String field=cfg.getString("field"), grid=cfg.getString("grid");
        String prefix="dict63."+ModelSnapshotService.checksum(field).substring(0,16)+".";
        String ref="window.mcpGridMulti63 && window.mcpGridMulti63['"+field+"']";
        JSONArray entries=new JSONArray();
        add(entries,prefix+"init","FORM",null,"load","("+script()+")("+cfg.toJSONString()+");");
        add(entries,prefix+"pick","FIELD",field,"change","var p="+ref+";if(p)p.changed();");
        add(entries,prefix+"row","GRID",grid,"rowsinserted","var p="+ref+";if(p)p.inserted(eventContext.rowIndex);");
        add(entries,prefix+"guard","FORM",null,"formSave","var p="+ref+";if(p && !p.save())return false;");
        JSONObject request=new JSONObject(), patch=new JSONObject(), spec=new JSONObject();
        patch.put("upsert",entries);request.put("scriptPatch",patch);
        String updated=FormScripts63.patch(html,request,targets,spec);
        for (Object v:FormScripts63.inspect(html)) {
            JSONObject old=(JSONObject)v;
            if (old.getString("id").startsWith(prefix)) {
                if (!spec.getJSONArray("managedScripts").contains(old)) throw conflict("原多选脚本或映射已变化，请先核对现有配置");
            } else if (old.getString("id").startsWith("dict63.") && "rowsinserted".equals(old.getString("action"))
                    && grid.equals(old.getJSONObject("target").getString("boName"))) {
                throw conflict("该子表已由其他多选字典管理");
            }
        }
        return updated;
    }
    private static void add(JSONArray entries,String id,String type,String name,String action,String code) {
        JSONObject e=new JSONObject(true),target=new JSONObject(true);target.put("type",type);
        if (name!=null) target.put(type.equals("FIELD")?"fieldName":"boName",name);
        e.put("id",id);e.put("action",action);e.put("target",target);e.put("code",code);entries.add(e);
    }
    /** Extract only the generated configuration. Never evaluate the initializer. */
    static JSONObject readConfig(String code) {
        String start="("+script()+")(";
        if (!code.startsWith(start) || !code.endsWith(");")) throw invalid("多选脚本不是当前生成格式");
        return JSON.parseObject(code.substring(start.length(),code.length()-2));
    }
    private static String script() {
        try (InputStream in=GridMulti63.class.getClassLoader().getResourceAsStream("mcp-grid-multi63.js")) {
            if (in==null) throw invalid("缺少多选回填脚本资源");
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;
            while ((n=in.read(buf))!=-1) out.write(buf,0,n);
            return new String(out.toByteArray(),StandardCharsets.UTF_8).trim();
        } catch(IOException ex) {throw invalid("读取多选脚本失败");}
    }
    private static McpServiceException invalid(String s){return new McpServiceException("INVALID_ARGUMENT",s);}
    private static McpServiceException conflict(String s){return new McpServiceException("GRID_DICTIONARY_CONFLICT",s);}
}
