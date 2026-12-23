package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.time.Duration;
import java.util.*;
import java.nio.ByteBuffer;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Fixed read-only native requests, bounded before JSON parsing. */
final class DiagnosticNativeClient {
    static final int MAX_BYTES=2*1024*1024;
    private static final Set<String> COMMANDS=Set.of("CONSOLE_LOG_N_LOG_FILE_LIST","CONSOLE_LOG_N_LOG_INFO","CONSOLE_SLA_JSON_MVCRESOURCE");
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    JSONObject call(String sid,String command,Map<String,String> params){
        if(!COMMANDS.contains(command))throw new McpServiceException("INVALID_ARGUMENT","不支持的诊断命令");
        Map<String,String> data=new LinkedHashMap<>();data.put("cmd",command);data.put("sid",sid);data.putAll(params);
        StringJoiner body=new StringJoiner("&");data.forEach((k,v)->body.add(encode(k)+"="+encode(v)));
        HttpRequest request=HttpRequest.newBuilder(URI.create(PlatformCmdClient.baseUrl()+PlatformCmdClient.cmdPath()))
                .timeout(Duration.ofSeconds(15)).header("Content-Type","application/x-www-form-urlencoded; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        try {
            LimitedBody subscriber=new LimitedBody(MAX_BYTES);
            HttpResponse<byte[]> response;
            try{response=HTTP.send(request,info->subscriber);}
            catch(IOException e){if(subscriber.tooLarge)throw new McpServiceException("DIAGNOSTIC_RESPONSE_TOO_LARGE","原生诊断响应超过2MB，停止读取");throw e;}
            if(response.statusCode()!=200)throw new McpServiceException("DIAGNOSTIC_UNAVAILABLE","原生诊断请求未成功");
            JSONObject root;
            try{root=JSON.parseObject(new String(response.body(),StandardCharsets.UTF_8));}catch(RuntimeException e){throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","原生诊断返回非JSON");}
            if(root==null || !"ok".equals(root.getString("result")))throw new McpServiceException("DIAGNOSTIC_UNAVAILABLE","原生诊断拒绝或失败；核对管理员会话和7平台入口");
            return root;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new McpServiceException("DIAGNOSTIC_UNAVAILABLE","诊断请求被中断");}
        catch(IOException e){throw new McpServiceException("DIAGNOSTIC_UNAVAILABLE","诊断请求连接失败或超时");}
    }
    /** Complete the body future only after the bounded body, so HttpRequest timeout covers it. */
    static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        final int max;final ByteArrayOutputStream bytes=new ByteArrayOutputStream();final CompletableFuture<byte[]> result=new CompletableFuture<>();Flow.Subscription subscription;volatile boolean tooLarge;
        LimitedBody(int max){this.max=max;}
        public CompletionStage<byte[]> getBody(){return result;}
        public void onSubscribe(Flow.Subscription value){subscription=value;value.request(1);}
        public void onNext(List<ByteBuffer> buffers){
            for(ByteBuffer buffer:buffers){if(buffer.remaining()>max-bytes.size()){tooLarge=true;subscription.cancel();result.completeExceptionally(new IOException("response limit"));return;}
                byte[] chunk=new byte[buffer.remaining()];buffer.get(chunk);bytes.writeBytes(chunk);}
            subscription.request(1);
        }
        public void onError(Throwable error){result.completeExceptionally(error);}
        public void onComplete(){result.complete(bytes.toByteArray());}
    }
    private static String encode(String v){return URLEncoder.encode(v==null?"":v,StandardCharsets.UTF_8);}
}
