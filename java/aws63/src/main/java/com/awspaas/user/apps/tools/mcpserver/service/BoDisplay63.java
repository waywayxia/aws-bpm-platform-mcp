package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class BoDisplay63 {
    private BoDisplay63() {}

    static JSONArray prepare(JSONArray fields, JSONObject base) {
        return prepare(fields,base,null);
    }
    static JSONArray prepare(JSONArray fields, JSONObject base, String appId) {
        fields=Choice63.prepare(fields,base,appId);
        // Compile file fields first so that address mappings cannot target a file control.
        return AddressPicker63.prepare(Attachment63.prepare(fields, base), base);
    }

    static BOItemModel find(BOModel bo, String name) {
        if (bo != null && !bo.isDeleted() && bo.getBoItems()!=null)
            for (BOItemModel field : bo.getBoItems()) if (field!=null && !field.isDeleted() && name.equalsIgnoreCase(field.getName())) return field;
        throw new McpServiceException("BO_FIELD_NOT_FOUND", "找不到 BO 字段：" + name);
    }
    // MAPS_SAVE creates the column. DISPLAY_SAVE needs the actual new mapId and Base64 JSON.
    static void bind(PlatformCmdClient api, String sid, String boId, JSONArray fields) {
        for (Object value : fields) {
            JSONObject field = (JSONObject)value;
            boolean file = field.containsKey("attachment");
            boolean choice = field.containsKey("choice");
            if (!file && !choice && !field.containsKey("addressPicker")) continue;
            String component = field.getString("componentId");
            String name = ModelPlanService.text(field.get("name")).toUpperCase(Locale.ROOT);
            BOItemModel item = find(BOCache.getInstance().getModel(boId),name);
            String settings = field.getString("componentSetting");
            if (matches(item,settings,component)) continue;
            Map<String,String> args = new LinkedHashMap<>();
            args.put("boDefId",boId);args.put("mapId",item.getId());args.put("componentId",component);
            args.put("componentSetting",Base64.getEncoder().encodeToString(settings.getBytes(StandardCharsets.UTF_8)));
            args.put("columnWidth",String.valueOf(item.getColumnWidth()));args.put("inputWidth","");args.put("inputHeight","");
            args.put("componentExtendCode",ModelPlanService.text(item.getComponentExtendCode()));
            args.put("tooltip",ModelPlanService.text(item.getTooltip()));args.put("displayRule",ModelPlanService.text(item.getDisplayRule()));
            api.callEnvelope(sid,"CONSOLE_M_BO_DESIGN_DISPLAY_SAVE",args);
            if (!matches(find(BOCache.getInstance().getModel(boId),name),settings,component))
                throw new McpServiceException(file ? "ATTACHMENT_READBACK_MISMATCH" : choice ? "CHOICE_READBACK_MISMATCH" : "ADDRESS_READBACK_MISMATCH", component+" 配置回读不符："+name);
        }
    }

    private static boolean matches(BOItemModel item, String settings, String component) {
        if (!component.equals(item.getComponentId())) return false;
        try { return JSON.parseObject(settings).equals(JSON.parseObject(item.getComponentSetting())); }
        catch (RuntimeException e) { return false; }
    }

}
