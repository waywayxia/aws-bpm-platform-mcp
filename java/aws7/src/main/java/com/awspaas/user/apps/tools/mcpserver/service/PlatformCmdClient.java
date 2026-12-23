package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 以调用方会话自调用平台 {@code /r/jd} cmd。
 *
 * <p>apply 需要走平台设计器命令写模型，而设计器命令只能通过 HTTP cmd 调。这里用
 * {@link com.actionsoft.bpms.server.UserContext#getSessionId()} 作为 SID 自调用，
 * 只允许服务端写死的白名单 cmd；不接受客户端传入的 cmd 名。
 *
 * <p>基址可用系统属性 {@code mcp.platform.baseUrl} 或环境变量
 * {@code MCP_PLATFORM_BASE_URL} 覆盖，默认 {@code http://127.0.0.1:8088}。
 */
public final class PlatformCmdClient {
    private final int requestTimeout;
    public PlatformCmdClient(){requestTimeout=0;}
    PlatformCmdClient(int seconds){requestTimeout=Math.max(1,Math.min(seconds,120));}


    private static final String DEFAULT_BASE_URL = "http://127.0.0.1:8088";
    private static final String DEFAULT_CMD_PATH = "/r/jd";
    private static final int DEFAULT_TIMEOUT_SECONDS = 30;

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    /** 调用 cmd 并返回 {@code data} 对象；失败抛 {@link McpServiceException}。 */
    public JSONObject call(String sid, String command, Map<String, String> params) {
        JSONObject root = callEnvelope(sid, command, params);
        Object data = root.get("data");
        if (data instanceof JSONObject object) {
            return object;
        }
        if (data instanceof Map<?, ?> map) {
            JSONObject object = new JSONObject(true);
            map.forEach((key, value) -> object.put(String.valueOf(key), value));
            return object;
        }
        return new JSONObject(true);
    }

    /**
     * 调用 cmd 并返回**完整信封**（含 {@code result} 与 {@code msg}）。
     *
     * <p>与 {@link #call} 的区别：{@code call} 只返回 {@code data}，拿不到顶层
     * {@code msg}。有些命令的成功判据正是 {@code msg}——例如
     * {@code PROCESS_REMOVE} 以 {@code msg == "删除成功"} 表示真的删了，
     * 而失败时 {@code result} **同样是 {@code ok}**。这类场景必须用本方法。
     */
    public JSONObject callEnvelope(String sid, String command, Map<String, String> params) {
        String body = post(sid, command, params);
        JSONObject root;
        try {
            root = JSON.parseObject(body);
        } catch (RuntimeException e) {
            throw new McpServiceException(
                    "PLATFORM_BAD_RESPONSE", "平台命令返回非 JSON 对象: " + command, e);
        }
        checkResult(root, command);
        return root;
    }

    /**
     * 调用返回裸数组的 cmd（如 {@code CONSOLE_M_BO_DESIGN_MAP_GET_MAP_LIST_JSON}）。
     * 同时兼容 {@code {"result":"ok","data":[...]}} 形态。
     */
    public JSONArray callArray(String sid, String command, Map<String, String> params) {
        String body = post(sid, command, params);
        Object parsed;
        try {
            parsed = JSON.parse(body);
        } catch (RuntimeException e) {
            throw new McpServiceException(
                    "PLATFORM_BAD_RESPONSE", "平台命令返回非 JSON: " + command, e);
        }
        if (parsed instanceof JSONArray array) {
            return array;
        }
        if (parsed instanceof JSONObject root) {
            checkResult(root, command);
            Object data = root.get("data");
            if (data instanceof JSONArray array) {
                return array;
            }
            if (data instanceof java.util.List<?> list) {
                JSONArray array = new JSONArray();
                array.addAll(list);
                return array;
            }
        }
        return new JSONArray();
    }

    private void checkResult(JSONObject root, String command) {
        if (root == null) {
            throw new McpServiceException("PLATFORM_BAD_RESPONSE", "平台命令返回空响应");
        }
        String result = String.valueOf(root.getOrDefault("result", "")).trim();
        if (!result.isEmpty() && !"ok".equalsIgnoreCase(result) && !"warning".equalsIgnoreCase(result)) {
            String errorCode = String.valueOf(root.getOrDefault("errorCode", "")).trim();
            String message = String.valueOf(root.getOrDefault("msg", "")).trim();
            throw new McpServiceException(
                    errorCode.isEmpty() ? "PLATFORM_CMD_FAILED" : errorCode,
                    message.isEmpty() ? "平台命令执行失败: " + command : message);
        }
    }

    /**
     * 调用返回**非 JSON 响应体**的 cmd，返回原始文本。
     *
     * <p>少数命令（如 {@code CONSOLE_M_PROCESS_DESIGNER_CHECKOUT_STATE_UPDATE}）
     * 直接返回裸值（{@code "1"}）而不是 JSON 信封。这类命令只关心「有没有抛错」，
     * 用本方法可以避免误报 {@code PLATFORM_BAD_RESPONSE}。
     */
    public String callRaw(String sid, String command, Map<String, String> params) {
        return post(sid, command, params);
    }

    public String callPage(String sid,String command,Map<String,String> params) {
        String path=cmdPath();path=path.endsWith("/jd")?path.substring(0,path.length()-3)+"/w":"/r/w";
        return post(sid,command,params,path);
    }

    private String post(String sid, String command, Map<String, String> params) {
        return post(sid,command,params,cmdPath());
    }

    private String post(String sid,String command,Map<String,String> params,String path) {
        if (sid == null || sid.isBlank()) {
            throw new McpServiceException("UNAUTHENTICATED", "缺少调用方会话，无法调用平台命令");
        }
        if (command == null || command.isBlank()) {
            throw new McpServiceException("INVALID_ARGUMENT", "平台命令名不能为空");
        }
        Map<String, String> form = new LinkedHashMap<>();
        form.put("cmd", command);
        form.put("sid", sid);
        if (params != null) {
            form.putAll(params);
        }

        String url = baseUrl() + path;
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(requestTimeout>0?requestTimeout:timeoutSeconds()))
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(encode(form), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new McpServiceException("PLATFORM_UNAVAILABLE", "无法连接平台命令入口: " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new McpServiceException("PLATFORM_UNAVAILABLE", "调用平台命令被中断", e);
        }
        return response.body();
    }

    private static String encode(Map<String, String> form) {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(encodeValue(entry.getKey()))
                    .append('=')
                    .append(encodeValue(entry.getValue()));
        }
        return body.toString();
    }

    private static String encodeValue(String value) {
        // 空格统一编码成 %20；平台只对 payload 去空白，普通参数会保留空格。
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String baseUrl() {
        String value = System.getProperty("mcp.platform.baseUrl");
        if (blank(value)) {
            value = System.getenv("MCP_PLATFORM_BASE_URL");
        }
        if (blank(value)) {
            value = DEFAULT_BASE_URL;
        }
        return value.trim().replaceAll("/+$", "");
    }

    static String cmdPath() {
        String value = System.getProperty("mcp.platform.cmdPath");
        if (blank(value)) {
            value = System.getenv("MCP_PLATFORM_CMD_PATH");
        }
        if (blank(value)) {
            value = DEFAULT_CMD_PATH;
        }
        value = value.trim();
        return value.startsWith("/") ? value : "/" + value;
    }

    private static int timeoutSeconds() {
        try {
            String value = System.getProperty("mcp.platform.timeoutSeconds");
            if (blank(value)) {
                value = System.getenv("MCP_PLATFORM_TIMEOUT_SECONDS");
            }
            return blank(value) ? DEFAULT_TIMEOUT_SECONDS : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
