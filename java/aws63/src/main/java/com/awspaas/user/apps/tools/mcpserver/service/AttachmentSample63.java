package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.commons.formfile.model.FormFileModel;
import com.actionsoft.bpms.commons.formfile.model.delegate.FormFile;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.exception.AWSException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Fixed fixtures only. Never accept a filesystem path, arbitrary BO, file ID or file contents. */
public final class AttachmentSample63 {
    static final String APP = "com.awspaas.user.apps.tools.mcpserver";
    static final String MAIN = "BO_EU_F63FILE_MAIN", LINE = "BO_EU_F63FILE_LINE";
    private static final int LIMIT = 1024 * 1024;
    private static final byte[] SAMPLE = "MCP63 attachment sample\n".getBytes(StandardCharsets.UTF_8);
    private static final String SAMPLE_SHA = digest(new ByteArrayInputStream(SAMPLE)).sha;
    private AttachmentSample63() {}

    public static Map<String,Object> inspect(ProcessInstance process, TaskInstance task, UserContext uploader, boolean required) {
        if (process == null || task == null || !APP.equals(process.getAppId()) || process.getId() == null
                || !process.getId().equals(task.getProcessInstId())) throw invalid("请使用附件验收流程的当前任务");
        String instance = process.getId();
        List<BO> rows = SDK.getBOAPI().query(MAIN,false).bindId(instance).listPage(0,2);
        if (rows == null || rows.size()!=1) throw invalid("请先保存唯一主表记录");
        BO main = rows.get(0);
        boolean uploaded = false;
        if (uploader != null) {
            List<FormFile> existing = files(main.getId(), "SDK_NOTE");
            if (existing.isEmpty()) {
                FormFileModel file = new FormFileModel();
                file.setAppId(APP);file.setProcessInstId(instance);file.setTaskInstId(task.getId());
                file.setBoId(main.getId());file.setBoName(MAIN);file.setBoItemName("SDK_NOTE");
                file.setCreateUser(uploader.getUID());file.setFileName("sdk-note.txt");file.setFileSize(SAMPLE.length);
                SDK.getBOAPI().upFile(file,new ByteArrayInputStream(SAMPLE));
                uploaded = true;
            }
        }
        List<Map<String,Object>> result = new ArrayList<>();
        read(result,instance,main,MAIN,"COVER_FILE",1,required);
        read(result,instance,main,MAIN,"SUPPORT_FILES",2,required);
        read(result,instance,main,MAIN,"SDK_NOTE",1,required || uploader != null);
        List<BO> lines = SDK.getBOAPI().query(LINE,false).bindId(instance).listPage(0,11);
        if (lines == null) lines=Collections.emptyList();
        if (lines.size()>10) throw invalid("本验收样例最多十行");
        if (required && lines.isEmpty()) throw invalid("至少需要一行明细及凭证");
        for (BO line : lines) read(result,instance,line,LINE,"RECEIPT",1,required);
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("uploaded",uploaded);out.put("lineCount",lines.size());out.put("files",result);return out;
    }

    private static List<FormFile> files(String id, String field) {
        List<FormFile> rows=SDK.getBOAPI().getFiles(id,field);
        return rows == null ? Collections.emptyList() : rows;
    }
    private static void read(List<Map<String,Object>> out,String instance,BO row,String table,String field,int max,boolean required) {
        List<FormFile> files=files(row.getId(),field);
        if (required && files.isEmpty()) throw invalid(field+" 缺少附件");
        if (files.size()>max) throw invalid(field+" 附件数量超限");
        for (FormFile file : files) {
            if (!APP.equals(file.getAppId()) || !instance.equals(file.getProcessInstId()) || !row.getId().equals(file.getBoId())
                    || !table.equals(file.getBoName()) || !field.equals(file.getBoItemName())) throw invalid(field+" 附件归属不符");
            String name=file.getFileName();
            if (name==null || !name.toLowerCase(Locale.ROOT).endsWith(".txt"))
                throw invalid(field+" 仅允许非空且不超过 1 MiB 的 txt 文件");
            Content content;
            try (InputStream in=SDK.getBOAPI().getFile(file.getId())) { content=digest(in); }
            catch (IOException e) {throw invalid(field+" 附件内容无法完整读取");}
            if ("SDK_NOTE".equals(field) && (!"sdk-note.txt".equals(name) || !content.sha.equals(SAMPLE_SHA)))
                throw invalid("SDK_NOTE 已有不同文件，未覆盖");
            Map<String,Object> summary=new LinkedHashMap<>();summary.put("field",field);summary.put("name",name);
            summary.put("bytes",content.bytes);summary.put("metadataBytes",file.getFileSize());summary.put("sha256",content.sha);out.add(summary);
        }
    }
    static final class Content {
        final long bytes;
        final String sha;
        Content(long bytes, String sha) { this.bytes=bytes;this.sha=sha; }
    }
    // A 20-byte PC upload has getFileSize()=32 here. Count the decoded bytes in the same pass as the digest.
    static Content digest(InputStream in) {
        if (in == null) throw invalid("附件为空或超限");
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] buf=new byte[8192];int n;long total=0;
            while ((n=in.read(buf))!=-1) {
                total+=n;if(total>LIMIT)throw invalid("附件实际内容超过 1 MiB");digest.update(buf,0,n);
            }
            if (total==0) throw invalid("附件内容为空");
            StringBuilder hex=new StringBuilder();for(byte b:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));return new Content(total,hex.toString());
        } catch (IOException | NoSuchAlgorithmException e) {throw invalid("读取附件摘要失败");}
    }
    private static AWSException invalid(String reason) { return new AWSException("附件核验未通过："+reason); }
}
