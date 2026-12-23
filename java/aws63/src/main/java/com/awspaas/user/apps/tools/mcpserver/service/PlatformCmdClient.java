package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
    private final int lifecycleTimeoutSeconds;

    public PlatformCmdClient() { this.lifecycleTimeoutSeconds = 0; }

    /** Lifecycle commands can take longer than ordinary model reads. */
    public PlatformCmdClient(int timeoutSeconds) {
        this.lifecycleTimeoutSeconds = Math.max(1, Math.min(180, timeoutSeconds));
    }

    /** Native AMC upload pipeline; never write apps/install or extract packages ourselves. */
    public void uploadAppPackage(String sid, String mode, String fileName, byte[] bytes) {
        String boundary = "McpApp" + java.util.UUID.randomUUID().toString().replace("-", "");
        Map<String, String> params = appFileParams(sid, mode, fileName);
        String endpoint = fileEndpoint("uf") + "?" + encode(params);
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(endpoint).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(120000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            connection.setRequestProperty("Referer", baseUrl() + "/portal/");
            byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                    + fileName + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
            byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(head.length + bytes.length + tail.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(head); out.write(bytes); out.write(tail);
            }
            if (connection.getResponseCode() != 200) {
                throw new McpServiceException("PACKAGE_UPLOAD_FAILED", "平台安装包上传失败，请核对会话及平台日志");
            }
            JSONObject response = JSON.parseObject(readAll(connection.getInputStream()));
            JSONObject data = response.getJSONObject("data");
            if (data == null || !"ok".equals(data.getString("result"))) {
                throw new McpServiceException("PACKAGE_UPLOAD_FAILED", "平台拒绝安装包，请核对格式及安装条件");
            }
        } catch (IOException | com.alibaba.fastjson.JSONException e) {
            throw new McpServiceException("PACKAGE_UPLOAD_FAILED", "安装包上传结果未知，请检查待处理包后再试", e);
        } finally { if (connection != null) connection.disconnect(); }
    }

    public byte[] readDistributedApp(String sid, String appId, int maxBytes) {
        Map<String, String> map=appFileParams(sid,"INSTALL",appId+".app");
        map.put("appId",appId); map.put("groupValue","distFile"); map.put("fileValue",appId);
        return readAppFile(map,maxBytes);
    }

    private byte[] readAppFile(Map<String,String> params, int maxBytes) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(fileEndpoint("df") + "?"
                    + encode(params)).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(120000);
            if (connection.getResponseCode() != 200) {
                throw new McpServiceException("PACKAGE_NOT_FOUND", "平台待处理区未找到可读取安装包");
            }
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int size;
                while ((size = in.read(buffer)) != -1) {
                    if (out.size() + size > maxBytes) throw new McpServiceException("PACKAGE_TOO_LARGE", "安装包超过本接口大小限制");
                    out.write(buffer, 0, size);
                }
                return out.toByteArray();
            }
        } catch (IOException e) {
            throw new McpServiceException("PACKAGE_NOT_FOUND", "无法读取平台待处理安装包", e);
        } finally { if (connection != null) connection.disconnect(); }
    }

    private static Map<String, String> appFileParams(String sid, String mode, String name) {
        if (blank(sid)) throw new McpServiceException("UNAUTHENTICATED", "安装包操作需要会话");
        if (!("INSTALL".equals(mode) || "UPGRADE".equals(mode))
                || !name.matches("[a-z][a-z0-9]*(?:\\.[a-z][a-z0-9]*)+\\.app")) {
            throw new McpServiceException("INVALID_ARGUMENT", "非法安装包名称或操作类型");
        }
        Map<String, String> map = new LinkedHashMap<>();
        map.put("sid", sid); map.put("appId", "_bpm.platform"); map.put("repositoryName", "!appresource");
        map.put("groupValue", "amc"); map.put("fileValue", "INSTALL".equals(mode) ? "installApp" : "upgradeApp");
        map.put("fileName", name); map.put("attachment", "true");
        return map;
    }

    private static String fileEndpoint(String kind) {
        String path = cmdPath();
        if (!path.endsWith("/jd")) throw new McpServiceException("INVALID_PLATFORM_CMD_PATH", "安装包通道要求命令路径以 /jd 结束");
        return baseUrl() + path.substring(0, path.length() - 2) + kind;
    }


    private static final String DEFAULT_BASE_URL = "http://127.0.0.1:8088";
    private static final String DEFAULT_CMD_PATH = "/portal/r/jd";
    private static final int DEFAULT_TIMEOUT_SECONDS = 30;
    private static final int CONNECT_TIMEOUT_MILLIS = 10000;


    /** 调用 cmd 并返回 {@code data} 对象；失败抛 {@link McpServiceException}。 */
    public JSONObject call(String sid, String command, Map<String, String> params) {
        JSONObject root = callEnvelope(sid, command, params);
        Object data = root.get("data");
        if ((data) instanceof JSONObject) {
            JSONObject object = (JSONObject) (data);
            return object;
        }
        if (data instanceof Map<?, ?>) {
            Map<?, ?> map = (Map<?, ?>) data;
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
        if ((parsed) instanceof JSONArray) {
            JSONArray array = (JSONArray) (parsed);
            return array;
        }
        if ((parsed) instanceof JSONObject) {
            JSONObject root = (JSONObject) (parsed);
            checkResult(root, command);
            Object data = root.get("data");
            if ((data) instanceof JSONArray) {
            JSONArray array = (JSONArray) (data);
                return array;
            }
            if (data instanceof java.util.List<?>) {
                java.util.List<?> list = (java.util.List<?>) data;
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
            // 平台 500 的真实原因常在 data.desc（形如 "xxxException: ...\nCaused by: ..."），
            // 只报 msg 会得到一句「内部错误(500)」，对排错毫无帮助。
            Object data = root.get("data");
            if (data instanceof JSONObject) {
                String desc = String.valueOf(((JSONObject) data).getOrDefault("desc", "")).trim();
                if (!desc.isEmpty() && !"null".equals(desc)) {
                    message = message.isEmpty() ? desc : message + " | " + desc;
                }
            }
            throw new McpServiceException(
                    errorCode.isEmpty() ? "PLATFORM_CMD_FAILED" : errorCode,
                    (message.isEmpty() ? "平台命令执行失败" : message) + " [" + command + "]");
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

    /** 调用控制台页面入口。部分设计器会在首次打开时初始化模型。 */
    String callPage(String sid, String command, Map<String, String> params) {
        String path = cmdPath();
        if (!path.endsWith("/jd")) {
            throw new McpServiceException("INVALID_PLATFORM_CMD_PATH", "数据窗口初始化需要以 /jd 结尾的命令路径");
        }
        return post(sid, command, params, path.substring(0, path.length() - 2) + "w");
    }

    private String post(String sid, String command, Map<String, String> params) {
        return post(sid, command, params, cmdPath());
    }

    private String post(String sid, String command, Map<String, String> params, String path) {
        if (sid == null || Compat.isBlank(sid)) {
            throw new McpServiceException("UNAUTHENTICATED", "缺少调用方会话，无法调用平台命令");
        }
        if (command == null || Compat.isBlank(command)) {
            throw new McpServiceException("INVALID_ARGUMENT", "平台命令名不能为空");
        }
        Map<String, String> form = new LinkedHashMap<>();
        form.put("cmd", command);
        form.put("sid", sid);
        if (params != null) {
            form.putAll(params);
        }

        String url = baseUrl() + path;
        byte[] body = encode(form).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout((lifecycleTimeoutSeconds > 0 ? lifecycleTimeoutSeconds : timeoutSeconds()) * 1000);
            connection.setDoOutput(true);
            connection.setRequestProperty(
                    "Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            connection.setRequestProperty("Accept", "application/json");
            // 6.3GA：设计器命令（如 BO_DESIGN_MAPS_SAVE）在缺少来源上下文时会抛
            // java.lang.IllegalArgumentException: No origin bean specified。
            // 浏览器直调不会触发，因为带了 Referer/Origin/UA；自调用必须补齐这些头，
            // 否则表现为「手动能存、apply 存不进」。
            connection.setRequestProperty("Referer", baseUrl() + "/portal/");
            connection.setRequestProperty("Origin", baseUrl());
            connection.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Chrome/120.0 Safari/537.36");
            connection.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            OutputStream out = connection.getOutputStream();
            try {
                out.write(body);
                out.flush();
            } finally {
                out.close();
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 400
                    ? connection.getErrorStream() : connection.getInputStream();
            String text = readAll(stream);
            if (status >= 400 && (text == null || text.trim().isEmpty())) {
                throw new McpServiceException("PLATFORM_UNAVAILABLE",
                        "平台命令入口返回 HTTP " + status + ": " + url);
            }
            return text == null ? "" : text;
        } catch (IOException e) {
            throw new McpServiceException("PLATFORM_UNAVAILABLE", "无法连接平台命令入口: " + url, e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String readAll(InputStream stream) throws IOException {
        if (stream == null) {
            return null;
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        try {
            while ((read = stream.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
        } finally {
            stream.close();
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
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
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            // UTF-8 恒可用，不可能走到这里。
            throw new McpServiceException("INVALID_ARGUMENT", "URL 编码失败", e);
        }
    }

    private static String baseUrl() {
        String value = System.getProperty("mcp.platform.baseUrl");
        if (blank(value)) {
            value = System.getenv("MCP_PLATFORM_BASE_URL");
        }
        if (blank(value)) {
            value = DEFAULT_BASE_URL;
        }
        return value.trim().replaceAll("/+$", "");
    }

    private static String cmdPath() {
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
