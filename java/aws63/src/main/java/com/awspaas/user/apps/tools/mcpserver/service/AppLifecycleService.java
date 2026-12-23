package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.apps.resource.AppContext;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** 6.3GA AMC application lifecycle, fixed native commands and SDK readback. */
public final class AppLifecycleService {
    public static final String PREFIX = "com.awspaas.user.apps.";
    public static final String SELF = PREFIX + "tools.mcpserver";
    public static final int MAX_PACKAGE_BYTES = 50 * 1024 * 1024;
    public static final int MAX_UPLOAD_BYTES = 700 * 1024;
    private static final java.util.concurrent.locks.ReentrantLock MUTATION_LOCK = new java.util.concurrent.locks.ReentrantLock();
    private static final String AMC = "CONSOLE_ADMIN_AMC_APPLICATION_";
    private final PlatformCmdClient platform = new PlatformCmdClient(120);

    public Map<String, Object> execute(UserContext user, String action, Map<String, Object> args) {
        if (!SDK.getPermAPI().isSystemAdministrator(user.getUID())) {
            throw new McpServiceException("FORBIDDEN", "应用生命周期操作需要系统管理员会话");
        }
        String appId = appId(required(args, "appId"));
        if ("app.get".equals(action)) return snapshot(appId);
        protect(appId);
        if (!MUTATION_LOCK.tryLock()) throw new McpServiceException("APP_OPERATION_BUSY","当前节点已有应用生命周期操作，请稍后查询状态再试");
        try {
            if ("app.create".equals(action)) return create(user, appId, args);
            if ("app.restart".equals(action)) return restart(user, appId);
            if ("app.distribute".equals(action)) return distribute(user, appId);
            if ("app.package.upload".equals(action)) return upload(user, appId, args);
            if ("app.install".equals(action) || "app.upgrade".equals(action)) return install(user, appId, args, "app.upgrade".equals(action));
            throw new McpServiceException("ACTION_NOT_IMPLEMENTED", "未知应用操作");
        } finally { MUTATION_LOCK.unlock(); }
    }

    public static String appId(String value) {
        if (!value.matches("com\\.awspaas\\.user\\.apps\\.[a-z][a-z0-9]*(?:\\.[a-z][a-z0-9]*)*")) {
            throw new McpServiceException("INVALID_ARGUMENT", "appId 必须是小写 com.awspaas.user.apps.* 应用标识，不接受路径或多个应用");
        }
        return value;
    }

    private static void protect(String id) {
        if (SELF.equals(id)) throw new McpServiceException("PROTECTED_APP","不能经 MCP 修改自身应用");
        AppContext context = SDK.getAppAPI().getAppContext(SELF);
        if (context == null) throw new McpServiceException("APP_CONTEXT_UNAVAILABLE","无法确认MCP应用上下文");
        Set<String> visited = new HashSet<>();
        while (context != null && visited.add(context.getId())) {
            if (id.equals(context.getId())) throw new McpServiceException("PROTECTED_APP", "不能经 MCP 修改自身应用或其父应用");
            context = context.getParentContext();
        }
        String allow = SDK.getAppAPI().getProperty(SELF, "mcp.app.allowedIds");
        if (allow != null && !allow.trim().isEmpty()
                && !Arrays.asList(allow.replace(" ", "").split(",")).contains(id)) {
            throw new McpServiceException("APP_NOT_ALLOWED", "应用不在 mcp.app.allowedIds 范围内");
        }
    }

    private Map<String, Object> create(UserContext user, String id, Map<String, Object> args) {
        String name = required(args, "name");
        if (name.length() > 100) throw new McpServiceException("INVALID_ARGUMENT", "应用名称最多100字符");
        String version = text(args, "version", "1.0.1");
        if (!version.matches("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,6}")) throw new McpServiceException("INVALID_ARGUMENT", "version 格式为主版本.次版本.构建号，例如1.0.1");
        AppContext existing = SDK.getAppAPI().getAppContext(id);
        if (existing != null) {
            if (!name.equals(existing.getName()) || !versionMatches(existing, version)) throw new McpServiceException("CONFLICT", "同ID应用已存在但名称或版本不同");
            Map<String, Object> result = snapshot(id); result.put("created", false); result.put("verified", true); return result;
        }
        JSONObject properties = new JSONObject(true);
        properties.put("appId", id); properties.put("appName", name); properties.put("versionNo", version);
        properties.put("resourceType", "framework"); properties.put("categoryVisible", "1");
        properties.put("mobileVisible", "false"); properties.put("parent_app", "");
        properties.put("tablePrefix", "EU"); properties.put("developerName", ""); properties.put("developerURL", "");
        properties.put("webicon_16", ""); properties.put("overview1", Base64.getEncoder().encodeToString(text(args,"description","").getBytes(StandardCharsets.UTF_8)));
        Map<String, String> params = params("appPropertyJson", properties.toJSONString());
        params.put("osFolderType", "0"); params.put("icon96name", ""); params.put("icon64name", ""); params.put("icon16name", "");
        params.put("appMaster", "{}"); params.put("manageUser", "\"\""); params.put("manageRole", "");
        platform.callEnvelope(user.getSessionId(), AMC + "DEVELOP_CONFIG_NEWAPP_SAVE", params);
        AppContext after = SDK.getAppAPI().getAppContext(id);
        boolean verified = after != null && SDK.getAppAPI().isInstalled(id) && name.equals(after.getName()) && versionMatches(after,version);
        Map<String, Object> result = snapshot(id); result.put("created", true); return verified(result, verified);
    }

    private Map<String, Object> restart(UserContext user, String id) {
        AppContext before = requireInstalled(id);
        if (!SDK.getAppAPI().isActive(id)) throw new McpServiceException("CONFLICT", "应用未运行；本接口仅重启已运行应用");
        long started = before.getStartTime() == null ? -1 : before.getStartTime().getTime();
        JSONObject data = platform.call(user.getSessionId(), AMC + "MANAGEMENT_OPERATE", params("appId",id,"opeType","2"));
        if (!"ok".equals(data.getString("status"))) throw new McpServiceException("APP_RESTART_FAILED", "平台报告应用重启失败，请检查应用日志");
        AppContext after = SDK.getAppAPI().getAppContext(id);
        boolean ok = after != null && SDK.getAppAPI().isActive(id) && after.getStartTime() != null && after.getStartTime().getTime() != started;
        Map<String, Object> result = snapshot(id); result.put("previousStartedAt",started); return verified(result,ok);
    }

    private Map<String, Object> distribute(UserContext user, String id) {
        requireInstalled(id);
        JSONObject data = platform.call(user.getSessionId(), AMC+"DEVELOP_CONFIG_MAKEAPP",params("appId",id));
        String url = data.getString("appURL");
        if (!"ok".equals(data.getString("status")) || url == null || url.isEmpty()) throw new McpServiceException("APP_DISTRIBUTE_FAILED", "平台未生成应用分发包");
        // Native download URL includes session credentials: keep them out of persistent tool results.
        url = url.replaceAll("(?i)([?&])sid=[^&]*&?", "$1").replace("?&","?");
        byte[] bytes=platform.readDistributedApp(user.getSessionId(),id,MAX_PACKAGE_BYTES);
        Map<String,Object> metadata=packageMetadata(bytes);
        Map<String,Object> result = snapshot(id); result.put("fileName",id+".app"); result.put("downloadPath",url);
        result.put("sha256",metadata.get("sha256")); result.put("sizeBytes",metadata.get("sizeBytes"));
        result.put("packageVersion",metadata.get("version")); result.put("packageBuildNo",metadata.get("buildNo"));
        result.put("downloadRequiresSid",true);
        AppContext after=requireInstalled(id);
        boolean ok=after.getName().equals(metadata.get("name")) && after.getVersion()==((Number)metadata.get("version")).doubleValue()
                && after.getBuildNo()==((Number)metadata.get("buildNo")).intValue();
        verified(result,ok);
        if(ok)result.put("status","PACKAGE_GENERATED");
        return result;
    }

    private Map<String, Object> upload(UserContext user, String id, Map<String,Object> args) {
        String mode = text(args,"mode","INSTALL");
        if (!("INSTALL".equals(mode)||"UPGRADE".equals(mode))) throw new McpServiceException("INVALID_ARGUMENT","mode 只支持 INSTALL/UPGRADE");
        String content = required(args,"contentBase64");
        if (content.length() > ((MAX_UPLOAD_BYTES+2)/3)*4) throw new McpServiceException("PACKAGE_TOO_LARGE","MCP 上传上限700KiB，较大包使用原生控制台");
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(content); }
        catch (IllegalArgumentException e) { throw new McpServiceException("INVALID_ARGUMENT","contentBase64 非法"); }
        Map<String,Object> metadata = packageMetadata(bytes);
        if (bytes.length > MAX_UPLOAD_BYTES) throw new McpServiceException("PACKAGE_TOO_LARGE","MCP上传包超过700KiB");
        String expected = text(args,"sha256","");
        if (!expected.isEmpty() && !expected.equalsIgnoreCase(String.valueOf(metadata.get("sha256")))) throw new McpServiceException("PACKAGE_CHECKSUM_MISMATCH","安装包摘要不符");
        platform.uploadAppPackage(user.getSessionId(),mode,id+".app",bytes);
        byte[] stored = stagedBytes(id);
        if (!sha256(stored).equals(metadata.get("sha256"))) throw new McpServiceException("PACKAGE_UPLOAD_NOT_VERIFIED","待处理安装包回读摘要不符");
        metadata.put("appId",id); metadata.put("fileName",id+".app"); metadata.put("mode",mode); metadata.put("verified",true); metadata.put("status","STAGED");
        return metadata;
    }

    private Map<String,Object> install(UserContext user,String id,Map<String,Object> args,boolean upgrade) {
        Map<String,Object> before = snapshot(id);
        if (upgrade) requireInstalled(id);
        else if (Boolean.TRUE.equals(before.get("installed"))) throw new McpServiceException("CONFLICT","应用已安装，请使用 app.upgrade");
        String mode = upgrade ? "UPGRADE" : "INSTALL";
        byte[] bytes = stagedBytes(id);
        Map<String,Object> meta = packageMetadata(bytes);
        if (!required(args,"sha256").equalsIgnoreCase(String.valueOf(meta.get("sha256")))) throw new McpServiceException("PACKAGE_CHECKSUM_MISMATCH","待处理包已经变化，重新上传或核对摘要");
        double targetVersion = ((Number)meta.get("version")).doubleValue();
        int targetBuild = ((Number)meta.get("buildNo")).intValue();
        if (upgrade) {
            AppContext current = requireInstalled(id);
            if (targetVersion < current.getVersion() || (targetVersion == current.getVersion() && targetBuild <= current.getBuildNo())) throw new McpServiceException("VERSION_NOT_NEWER","升级包必须具有更高版本或同版本更高构建号");
        }
        JSONObject response = platform.callEnvelope(user.getSessionId(),AMC+(upgrade?"UPGRADE_APP":"INSTALL_APP"),params("appId",id));
        JSONObject data = response.getJSONObject("data");
        // Both native commands can return bare {info:...}, not a ResponseObject.
        if (data == null && response.containsKey("info")) data=response;
        boolean nativeOk = data != null && ("ok".equalsIgnoreCase(data.getString("info")) || "".equals(data.getString("info")));
        AppContext after = SDK.getAppAPI().getAppContext(id);
        boolean versionVerified = nativeOk && after != null && SDK.getAppAPI().isInstalled(id)
                && after.getVersion() == targetVersion && after.getBuildNo() == targetBuild;
        boolean startAfter = !Boolean.FALSE.equals(args.get("startAfter"));
        String startError="";
        if (versionVerified && startAfter && !SDK.getAppAPI().isActive(id)) {
            try {
                JSONObject started=platform.call(user.getSessionId(),AMC+"MANAGEMENT_OPERATE",params("appId",id,"opeType","1"));
                if (!"ok".equals(started.getString("status"))) startError="APP_START_FAILED";
            }catch(McpServiceException e){startError=e.errorCode();}
        }
        Map<String,Object> result = snapshot(id); result.put("before",before); result.put("packageSha256",meta.get("sha256"));
        result.put("operation",mode); result.put("nativeResultAccepted",nativeOk); result.put("startRequested",startAfter);
        if (!startError.isEmpty()) result.put("startErrorCode",startError);
        return verified(result,versionVerified && startError.isEmpty() && (!startAfter || Boolean.TRUE.equals(result.get("active"))));
    }

    /** Native uf moves AMC uploads into apps/upload; its returned df URL no longer reads that file. */
    private static byte[] stagedBytes(String id) {
        try {
            AppContext self=SDK.getAppAPI().getAppContext(SELF);
            java.nio.file.Path app=java.nio.file.Paths.get(self.getPath()).toAbsolutePath().normalize();
            if (!SELF.equals(app.getFileName().toString()) || app.getParent()==null
                    || !"install".equals(app.getParent().getFileName().toString())) {
                throw new McpServiceException("UNSUPPORTED_APP_LAYOUT","无法从当前MCP应用目录确认6.3GA安装包待处理区");
            }
            java.nio.file.Path root=app.getParent().getParent().resolve("upload").toRealPath();
            java.nio.file.Path file=root.resolve(id+".app").toRealPath();
            if (!file.getParent().equals(root) || !java.nio.file.Files.isRegularFile(file)) throw new McpServiceException("INVALID_APP_PACKAGE","待处理包路径不合法");
            try(java.io.InputStream in=java.nio.file.Files.newInputStream(file);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] buffer=new byte[8192];int n;
                while((n=in.read(buffer))!=-1){if(out.size()+n>MAX_PACKAGE_BYTES)throw new McpServiceException("PACKAGE_TOO_LARGE","待处理安装包超过50MiB");out.write(buffer,0,n);}
                return out.toByteArray();
            }
        }catch(java.io.IOException e){throw new McpServiceException("PACKAGE_NOT_FOUND","未找到待处理.app包；先用上传工具或原生控制台上传到同一节点",e);}
    }

    private static AppContext requireInstalled(String id) {
        AppContext context = SDK.getAppAPI().getAppContext(id);
        if (context==null || !SDK.getAppAPI().isInstalled(id)) throw new McpServiceException("NOT_FOUND","应用未安装");
        return context;
    }
    private static Map<String,Object> snapshot(String id) {
        Map<String,Object> result = new LinkedHashMap<>(); result.put("appId",id);
        AppContext context = SDK.getAppAPI().getAppContext(id);
        result.put("installed", context!=null && SDK.getAppAPI().isInstalled(id));
        result.put("active", context!=null && SDK.getAppAPI().isActive(id));
        if (context!=null) {
            result.put("name",context.getName()); result.put("version",context.getVersion()); result.put("buildNo",context.getBuildNo());
            result.put("runtimeState",context.getRuntimeState()); result.put("suspended",context.isSuspend());
            result.put("startedAt",context.getStartTime()==null?0L:context.getStartTime().getTime());
            AppContext parent=context.getParentContext();result.put("parentAppId",parent==null?"":parent.getId());
        }
        return result;
    }
    private static Map<String,Object> verified(Map<String,Object> result,boolean ok) {
        result.put("verified",ok);result.put("status",ok?"VERIFIED":"OUTCOME_UNKNOWN");
        if (!ok) result.put("nextStep","请先 app.get 并检查平台应用日志；不要自动重试写操作");
        return result;
    }
    private static boolean versionMatches(AppContext c,String version) {
        String[] parts=version.split("\\.");return c.getVersion()==Double.parseDouble(parts[0]+"."+parts[1]) && c.getBuildNo()==Integer.parseInt(parts[2]);
    }
    static String required(Map<String,Object> args,String key) {
        String value=text(args,key,"");if(value.isEmpty()) throw new McpServiceException("INVALID_ARGUMENT","缺少 "+key);return value;
    }
    static String text(Map<String,Object> args,String key,String fallback) {
        Object value=args.get(key);return value==null?fallback:String.valueOf(value).trim();
    }
    private static Map<String,String> params(String... values) {
        Map<String,String> result=new LinkedHashMap<>();for(int i=0;i<values.length;i+=2) result.put(values[i],values[i+1]);return result;
    }
    static String sha256(byte[] bytes) {
        try { StringBuilder out=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))out.append(String.format("%02x",b&255));return out.toString(); }
        catch(Exception e){throw new IllegalStateException(e);}
    }
    /** Inspect the manifest without extracting the archive or invoking any lifecycle listener. */
    static Map<String,Object> packageMetadata(byte[] bytes) {
        try {
            byte[] manifest=null;int count=0;long expanded=0;
            try (ZipInputStream in=new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry entry;byte[] buffer=new byte[8192];
                while((entry=in.getNextEntry())!=null) {
                    if(++count>10000) throw new IllegalArgumentException("too many entries");
                    String name=entry.getName();
                    if(name.startsWith("/") || name.contains("\\") || name.matches("^[A-Za-z]:.*") || Arrays.asList(name.split("/")).contains("..")) throw new IllegalArgumentException("unsafe archive path");
                    boolean isManifest="manifest.xml".equals(name);ByteArrayOutputStream out=isManifest?new ByteArrayOutputStream():null;int read;
                    while((read=in.read(buffer))!=-1) {
                        expanded+=read;if(expanded>200L*1024*1024) throw new IllegalArgumentException("expanded archive too large");
                        if(isManifest){if(out.size()+read>1024*1024)throw new IllegalArgumentException("manifest too large");out.write(buffer,0,read);}
                    }
                    if(isManifest){if(manifest!=null)throw new IllegalArgumentException("duplicate manifest");manifest=out.toByteArray();}
                }
            }
            if(manifest==null)throw new IllegalArgumentException("manifest missing");
            DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
            factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
            javax.xml.parsers.DocumentBuilder builder=factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                @Override public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
                @Override public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
            });
            Document document=builder.parse(new ByteArrayInputStream(manifest));
            Element root=document.getDocumentElement();if(!"app".equals(root.getLocalName()))throw new IllegalArgumentException("invalid root");
            String name=xmlText(root,"name"),version=xmlText(root,"version"),build=xmlText(root,"buildNo");
            double number=Double.parseDouble(version);int buildNo=Integer.parseInt(build);
            if(!Double.isFinite(number)||number<0 || buildNo<0)throw new IllegalArgumentException("invalid version");
            Map<String,Object> result=new LinkedHashMap<>();result.put("name",name);result.put("version",number);result.put("buildNo",buildNo);
            result.put("sha256",sha256(bytes));result.put("sizeBytes",bytes.length);return result;
        }catch(Exception e){throw new McpServiceException("INVALID_APP_PACKAGE","安装包格式、路径、清单或大小校验失败",e);}
    }
    private static String xmlText(Element root,String name) {
        NodeList nodes=root.getElementsByTagNameNS("http://www.actionsoft.com.cn/app",name);
        if(nodes.getLength()!=1)throw new IllegalArgumentException("invalid "+name);return nodes.item(0).getTextContent().trim();
    }
}
