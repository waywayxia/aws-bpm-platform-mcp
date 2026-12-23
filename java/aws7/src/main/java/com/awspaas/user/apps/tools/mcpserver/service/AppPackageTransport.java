package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Native 7 file routes, fixed repositories only; no client-supplied URL/path. */
final class AppPackageTransport {
    private static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    void upload(String sid,String id,String mode,byte[] content) {
        Map<String,String> params=uploadParams(sid,id,mode);String boundary="McpApp"+UUID.randomUUID().toString().replace("-","");
        String head="--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+id+".app\"\r\nContent-Type: application/octet-stream\r\n\r\n";
        HttpRequest request=HttpRequest.newBuilder(endpoint("uf",params)).timeout(Duration.ofSeconds(90))
                .header("Content-Type","multipart/form-data; boundary="+boundary)
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(head,StandardCharsets.UTF_8),HttpRequest.BodyPublishers.ofByteArray(content),HttpRequest.BodyPublishers.ofString("\r\n--"+boundary+"--\r\n",StandardCharsets.UTF_8))).build();
        try {
            HttpResponse<InputStream> response=CLIENT.send(request,HttpResponse.BodyHandlers.ofInputStream());
            byte[] body=limited(response.body(),65536);
            if(response.statusCode()!=200)throw new McpServiceException("PACKAGE_UPLOAD_FAILED","平台上传入口拒绝请求");
            JSONObject envelope=JSON.parseObject(new String(body,StandardCharsets.UTF_8));JSONObject data=envelope.getJSONObject("data");
            if(data==null || !"ok".equals(data.getString("result")))throw new McpServiceException("PACKAGE_UPLOAD_FAILED","平台拒绝安装包，请检查格式与权限");
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new McpServiceException("PACKAGE_UPLOAD_UNKNOWN","上传被中断，先检查待处理包");}
        catch(IOException | com.alibaba.fastjson.JSONException e){throw new McpServiceException("PACKAGE_UPLOAD_UNKNOWN","上传结果未知，先检查待处理包");}
    }
    byte[] download(String sid,String id) {
        Map<String,String> params=distributionParams(id);params.put("sid",sid);
        HttpRequest request=HttpRequest.newBuilder(endpoint("df",params)).timeout(Duration.ofSeconds(60)).GET().build();
        try {
            HttpResponse<InputStream> response=CLIENT.send(request,HttpResponse.BodyHandlers.ofInputStream());
            if(response.statusCode()!=200){response.body().close();throw new McpServiceException("PACKAGE_DOWNLOAD_FAILED","平台分发文件下载失败");}
            return limited(response.body(),AppPackageMetadata.MAX_BYTES);
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new McpServiceException("PACKAGE_DOWNLOAD_FAILED","分发文件读取被中断");}
        catch(IOException e){throw new McpServiceException("PACKAGE_DOWNLOAD_FAILED","分发文件读取失败");}
    }
    String downloadPath(String id){return filePath("df")+"?"+encode(distributionParams(id));}
    private static Map<String,String> distributionParams(String id) {
        Map<String,String> p=new LinkedHashMap<>();p.put("appId",id);p.put("groupValue","distFile");p.put("fileValue",id);
        p.put("repositoryName","!appresource");p.put("fileName",id+".app");p.put("attachment","true");p.put("lastModified","0");return p;
    }
    private static Map<String,String> uploadParams(String sid,String id,String mode) {
        if(sid==null || sid.isBlank())throw new McpServiceException("UNAUTHENTICATED","文件通道需要会话");
        Map<String,String> p=new LinkedHashMap<>();p.put("sid",sid);p.put("appId","_platform.infra");p.put("groupValue","amc");
        p.put("fileValue",mode.equals("INSTALL")?"installApp":"upgradeApp");p.put("repositoryName","!appresource");p.put("extParam","");return p;
    }
    private static URI endpoint(String type,Map<String,String> params){return URI.create(PlatformCmdClient.baseUrl()+filePath(type)+"?"+encode(params));}
    private static String filePath(String type){String p=PlatformCmdClient.cmdPath();if(!p.endsWith("/jd"))throw new McpServiceException("INVALID_PLATFORM_CMD_PATH","文件通道需要/jd命令路径");return p.substring(0,p.length()-2)+type;}
    private static String encode(Map<String,String> values){StringJoiner out=new StringJoiner("&");values.forEach((k,v)->out.add(URLEncoder.encode(k,StandardCharsets.UTF_8)+"="+URLEncoder.encode(v,StandardCharsets.UTF_8)));return out.toString();}
    private static byte[] limited(InputStream in,int max)throws IOException {
        try(in;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(out.size()+n>max)throw new McpServiceException("PACKAGE_TOO_LARGE","文件超过本接口读取上限");out.write(buffer,0,n);}return out.toByteArray();}
    }
}
