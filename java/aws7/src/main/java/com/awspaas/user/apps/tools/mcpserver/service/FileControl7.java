package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Native 7 PC attachment display. fileMaxSize is in MiB, not bytes. */
final class FileControl7 {
    private FileControl7() {}
    static void defaults(JSONObject settings) {
        if(ModelPlanService.text(settings.get("uploadField")).isEmpty())settings.put("uploadField","CREATEUSER,CREATEDATE,FILESIZE");
        settings.putIfAbsent("uiType","anyFile");
        settings.putIfAbsent("fileCount","1");
        settings.putIfAbsent("fileMaxSize","10");
        settings.putIfAbsent("sortField","CREATEDATE");
        settings.putIfAbsent("sortType","asc");
    }
}
