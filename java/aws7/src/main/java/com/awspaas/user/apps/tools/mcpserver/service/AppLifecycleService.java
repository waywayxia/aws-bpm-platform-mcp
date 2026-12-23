package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.apps.resource.AppContext;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** 7 AMC lifecycle: explicit targets, native writes, bounded verification, no JVM restart. */
public final class AppLifecycleService {
    static final String SELF="com.awspaas.user.apps.tools.mcpserver";
    private static final ReentrantLock MUTATION=new ReentrantLock();
    private static final String AMC="CONSOLE_ADMIN_AMC_APPLICATION_";
    private final PlatformCmdClient platform=new PlatformCmdClient(90);
    private final AppPackageTransport files=new AppPackageTransport();

    public Map<String,Object> execute(UserContext user,String action,Map<String,Object> args) {
        if(!SDK.getPermAPI().isSystemAdministrator(user.getUID()))throw new McpServiceException("FORBIDDEN","应用生命周期工具需要系统管理员会话");
        String id=validateId(required(args,"appId"));
        if("app.get".equals(action))return snapshot(id);
        if("app.plugin_listener.get".equals(action))return pluginListenerGet(user,id);
        protect(id);
        if(!MUTATION.tryLock())throw new McpServiceException("APP_OPERATION_BUSY","当前节点正在执行其他应用操作，请先查询状态");
        try {
            return switch(action) {
                case "app.create"->create(user,id,args);
                case "app.restart"->restart(user,id);
                case "app.plugin_listener.set"->pluginListenerSet(user,id,args);
                case "app.distribute"->distribute(user,id);
                case "app.package.upload"->upload(user,id,args);
                case "app.install"->install(user,id,args,false);
                case "app.upgrade"->install(user,id,args,true);
                default->throw new McpServiceException("ACTION_NOT_IMPLEMENTED","未知应用生命周期操作");
            };
        }finally{MUTATION.unlock();}
    }
    static String validateId(String id) {
        if(id.length()>200 || !id.matches("com\\.awspaas\\.user\\.apps\\.[a-z][a-z0-9]*(?:\\.[a-z][a-z0-9]*)*"))throw new McpServiceException("INVALID_ARGUMENT","应用ID需为小写com.awspaas.user.apps.*，不接受路径、系统应用或批量ID");return id;
    }
    private static void protect(String id) {
        if(SELF.equals(id))throw new McpServiceException("PROTECTED_APP","不能通过MCP工具修改自身应用");
        AppContext self=SDK.getAppAPI().getAppContext(SELF);if(self==null)throw new McpServiceException("APP_CONTEXT_UNAVAILABLE","无法确认MCP应用上下文");
        Set<String> visited=new HashSet<>();AppContext current=self;
        while(current!=null && visited.add(current.getId())){if(id.equals(current.getId()))throw new McpServiceException("PROTECTED_APP","不能修改MCP自身或父应用");current=current.getParentContext();}
        String allow=SDK.getAppAPI().getProperty(SELF,"mcp.app.allowedIds");
        if(allow!=null && !allow.isBlank() && Arrays.stream(allow.split(",")).map(String::trim).noneMatch(id::equals))throw new McpServiceException("APP_NOT_ALLOWED","应用不在mcp.app.allowedIds白名单");
    }
    private Map<String,Object> create(UserContext user,String id,Map<String,Object> args) {
        String name=required(args,"name");if(name.length()>100)throw new McpServiceException("INVALID_ARGUMENT","应用名称最多100字符");
        String version=text(args,"version","1.0.1");if(!version.matches("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,6}"))throw new McpServiceException("INVALID_ARGUMENT","version格式为主版本.次版本.构建号，例如1.0.1");
        String team=DeveloperTeam7.requested(args);
        Map<String,String> permissions=team==null?Map.of():DeveloperTeam7.read(platform,user.getSessionId(),team);
        AppContext before=context(id);
        if(before!=null) {
            if(!SDK.getAppAPI().isInstalled(id) || !name.equals(before.getName()) || !versionMatches(before,version))throw new McpServiceException("CONFLICT","同ID应用已存在但状态、名称或版本不一致");
            Map<String,Object> result=snapshot(id);result.put("created",false);
            return DeveloperTeam7.finish(platform,user.getSessionId(),team,permissions,verified(result,true));
        }
        JSONObject properties=new JSONObject(true);properties.put("appId",id);properties.put("appName",name);properties.put("versionNo",version);
        properties.put("resourceType","framework");properties.put("categoryVisible","true");properties.put("mobileVisible","false");properties.put("parent_app","");
        properties.put("tablePrefix","EU");properties.put("developerName","");properties.put("developerURL","");properties.put("webicon_16","");properties.put("details1","");
        properties.put("overview1",Base64.getEncoder().encodeToString(text(args,"description","").getBytes(StandardCharsets.UTF_8)));
        Map<String,String> params=params("appPropertyJson",properties.toJSONString(),"osFolderType","0","icon96name","","icon64name","","icon16name","","appMaster","{}","manageUser","\"\"","manageRole","");
        try {
            JSONObject response=platform.callEnvelope(user.getSessionId(),AMC+"DEVELOP_CONFIG_NEWAPP_SAVE",params);
            // A warning plus an existing app does not prove this invocation created it.
            if(team!=null && !"ok".equalsIgnoreCase(response.getString("result")))
                return unknown(id,"CREATE","NATIVE_RESULT_NOT_VERIFIED");
        }
        catch(McpServiceException e){return unknown(id,"CREATE",e.errorCode());}
        AppContext after=context(id);Map<String,Object> result=snapshot(id);result.put("created",true);
        boolean ok=after!=null && SDK.getAppAPI().isInstalled(id) && name.equals(after.getName()) && versionMatches(after,version);
        return DeveloperTeam7.finish(platform,user.getSessionId(),team,permissions,verified(result,ok));
    }
    private JSONObject pluginConfig(UserContext user,String id) {
        JSONObject page=platform.callEnvelope(user.getSessionId(),AMC+"MANAGEMENT_CONFIG_APP_PAGE",params("appId",id));
        if (!"ok".equals(page.getString("result")) || !(page.get("data") instanceof JSONObject data))
            throw new McpServiceException("APP_CONFIG_BAD_RESPONSE","未取得应用配置");
        PluginListenerConfigSupport.current(id,data);
        return data;
    }

    private Map<String,Object> pluginListenerGet(UserContext user,String id) {
        var app=requireInstalled(id);
        String configured=PluginListenerConfigSupport.current(id,pluginConfig(user,id));
        return Map.of("appId",id,"pluginListener",configured,"active",SDK.getAppAPI().isActive(id),
                "contextPluginListener",Objects.toString(app.getPluginListener(),""));
    }

    private Map<String,Object> pluginListenerSet(UserContext user,String id,Map<String,Object> args) {
        requireInstalled(id);
        PluginListenerConfigSupport.allow(id,SDK.getAppAPI().getProperty(SELF,"mcp.app.allowedIds"));
        return PluginListenerConfigSupport.update(id,args,SDK.getAppAPI().isActive(id),
                () -> pluginConfig(user,id),name -> validatePluginClass(id,name),
                body -> platform.callEnvelope(user.getSessionId(),AMC+"MANAGEMENT_CONFIG_SAVE_APP",
                        params("appId",id,"json",body.toJSONString())));
    }

    private static void validatePluginClass(String appId,String className) {
        AppContext context=requireInstalled(appId);ClassLoader loader=context.getBindClassLoader();
        if(loader==null)throw new McpServiceException("APP_CLASSLOADER_UNAVAILABLE","无法验证目标应用类加载器");
        try {
            Class<?> implementation=Class.forName(className,false,loader);
            if(implementation.getClassLoader()!=loader || !com.actionsoft.apps.listener.PluginListener.class.isAssignableFrom(implementation)
                    || !java.lang.reflect.Modifier.isPublic(implementation.getModifiers())
                    || java.lang.reflect.Modifier.isAbstract(implementation.getModifiers()))
                throw new McpServiceException("PLUGIN_CLASS_INVALID","目标类必须是public、非abstract的PluginListener实现");
            implementation.getConstructor();
        } catch(McpServiceException e){throw e;}
        catch(ReflectiveOperationException | LinkageError | SecurityException missing){throw new McpServiceException("PLUGIN_CLASS_NOT_LOADABLE","目标类在当前应用类加载器中不可加载或缺少public无参构造器");}
    }

    private Map<String,Object> restart(UserContext user,String id) {
        AppContext before=requireInstalled(id);if(!SDK.getAppAPI().isActive(id))throw new McpServiceException("CONFLICT","重启只接受已运行应用");
        long previous=startTime(before);
        try {
            if(!acceptedOperation(platform.callEnvelope(user.getSessionId(),AMC+"MANAGEMENT_OPERATE_APP",params("appId",id,"opeType","2"))))return unknown(id,"RESTART","NATIVE_RESTART_REJECTED");
            long deadline=deadline(30);while(System.nanoTime()<deadline){AppContext now=context(id);if(now!=null && SDK.getAppAPI().isActive(id) && startTime(now)>previous){Map<String,Object> result=snapshot(id);result.put("previousStartedAt",previous);return verified(result,true);}pause();}
            return unknown(id,"RESTART","VERIFY_TIMEOUT");
        }catch(McpServiceException e){return unknown(id,"RESTART",e.errorCode());}
    }
    private Map<String,Object> distribute(UserContext user,String id) {
        AppContext before=requireInstalled(id);double oldVersion=before.getVersion();int oldBuild=before.getBuildNo();
        try {
            JSONObject started=data(platform.callEnvelope(user.getSessionId(),AMC+"DEVELOP_CONFIG_MAKE_APP_NEW",params("appId",id,"contain","false","type","","models","","exportAcData","false")));
            if(!"ok".equals(started.getString("status")))return unknown(id,"DISTRIBUTE","NATIVE_PACK_REJECTED");
            long deadline=deadline(90);
            while(System.nanoTime()<deadline) {
                JSONObject progress=data(platform.callEnvelope(user.getSessionId(),AMC+"DEVELOP_CONFIG_MAKE_APP_PERCENT_NEW",params("appId",id)));
                if(progress.getIntValue("percent")>=100 && progress.getString("appURL")!=null) {
                    AppContext now=context(id);
                    if(now!=null && newer(now.getVersion(),now.getBuildNo(),oldVersion,oldBuild)) {
                        byte[] bytes=files.download(user.getSessionId(),id);AppPackageMetadata meta=AppPackageMetadata.inspect(bytes,id);
                        if(matches(now,meta)) {
                            Map<String,Object> result=snapshot(id);result.put("sha256",meta.sha256());result.put("sizeBytes",meta.sizeBytes());
                            result.put("fileName",id+".app");result.put("downloadPath",files.downloadPath(id));result.put("downloadRequiresSid",true);
                            result.put("previousBuildNo",oldBuild);result.put("previousVersion",oldVersion);verified(result,true);result.put("status","PACKAGE_GENERATED");return result;
                        }
                    }
                }
                pause();
            }
            return unknown(id,"DISTRIBUTE","VERIFY_TIMEOUT");
        }catch(McpServiceException e){return unknown(id,"DISTRIBUTE",e.errorCode());}
    }
    private Map<String,Object> upload(UserContext user,String id,Map<String,Object> args) {
        String mode=text(args,"mode","INSTALL");if(!Set.of("INSTALL","UPGRADE").contains(mode))throw new McpServiceException("INVALID_ARGUMENT","mode需为INSTALL或UPGRADE");
        String encoded=required(args,"contentBase64");if(encoded.length()>((AppPackageMetadata.MAX_UPLOAD_BYTES+2)/3)*4)throw new McpServiceException("PACKAGE_TOO_LARGE","MCP直接上传最多700KiB；较大包先用原生控制台上传");
        byte[] content;try{content=Base64.getDecoder().decode(encoded);}catch(IllegalArgumentException e){throw new McpServiceException("INVALID_ARGUMENT","contentBase64非法");}
        if(content.length>AppPackageMetadata.MAX_UPLOAD_BYTES)throw new McpServiceException("PACKAGE_TOO_LARGE","MCP直接上传最多700KiB");
        AppPackageMetadata meta=AppPackageMetadata.inspect(content,id);String expected=text(args,"sha256","");
        if(!expected.isEmpty() && !meta.sha256().equalsIgnoreCase(expected))throw new McpServiceException("PACKAGE_CHECKSUM_MISMATCH","上传内容摘要不符");
        try {
            files.upload(user.getSessionId(),id,mode,content);
            AppPackageMetadata stored=AppPackageMetadata.inspect(staged(id),id);
            if(!stored.sha256().equals(meta.sha256()))return unknown(id,"UPLOAD","STAGED_CHECKSUM_MISMATCH");
            Map<String,Object> result=meta.fields();result.put("appId",id);result.put("mode",mode);result.put("fileName",id+".app");result.put("verified",true);result.put("status","STAGED");return result;
        }catch(McpServiceException e){return unknown(id,"UPLOAD",e.errorCode());}
    }
    private Map<String,Object> install(UserContext user,String id,Map<String,Object> args,boolean upgrade) {
        Map<String,Object> before=snapshot(id);
        if(upgrade)requireInstalled(id);else if(Boolean.TRUE.equals(before.get("installed")))throw new McpServiceException("CONFLICT","应用已安装，请使用app.upgrade");
        String expected=required(args,"sha256");if(!expected.matches("[a-fA-F0-9]{64}"))throw new McpServiceException("INVALID_ARGUMENT","sha256需为64位十六进制摘要");
        AppPackageMetadata meta=AppPackageMetadata.inspect(staged(id),id);
        if(!expected.equalsIgnoreCase(meta.sha256()))throw new McpServiceException("PACKAGE_CHECKSUM_MISMATCH","待处理包已变化，请重新核对摘要");
        if(upgrade){AppContext current=requireInstalled(id);if(!newer(meta.version(),meta.buildNo(),current.getVersion(),current.getBuildNo()))throw new McpServiceException("VERSION_NOT_NEWER","升级包必须版本更高或同版本构建号更高");}
        String operation=upgrade?"UPGRADE":"INSTALL";boolean startAfter=!Boolean.FALSE.equals(args.get("startAfter"));
        try {
            JSONObject result=data(platform.callEnvelope(user.getSessionId(),AMC+(upgrade?"UPGRADE_APP_NEW":"INSTALL_APP_NEW"),params("appId",id)));
            boolean accepted=acceptedLifecycle(result,id);
            if(!accepted)return unknown(id,operation,"NATIVE_RESULT_NOT_VERIFIED");
            long deadline=deadline(45);AppContext after;boolean startSent=false;
            while(System.nanoTime()<deadline) {
                after=context(id);
                if(after!=null && SDK.getAppAPI().isInstalled(id) && matches(after,meta)) {
                    if(startAfter && !startSent && !SDK.getAppAPI().isActive(id)) {
                        JSONObject started=platform.callEnvelope(user.getSessionId(),AMC+"MANAGEMENT_OPERATE_APP",params("appId",id,"opeType","1"));
                        if(!acceptedOperation(started))return unknown(id,operation,"APP_START_FAILED");
                        startSent=true;
                    }
                    Map<String,Object> checked=snapshot(id);
                    if(!startAfter || Boolean.TRUE.equals(checked.get("active"))) {
                        checked.put("before",before);checked.put("operation",operation);checked.put("packageSha256",meta.sha256());checked.put("startRequested",startAfter);
                        return verified(checked,true);
                    }
                }
                pause();
            }
            return unknown(id,operation,"VERIFY_TIMEOUT");
        }catch(McpServiceException e){return unknown(id,operation,e.errorCode());}
    }
    private static byte[] staged(String id) {
        try {
            AppContext self=SDK.getAppAPI().getAppContext(SELF);if(self==null)throw new McpServiceException("APP_CONTEXT_UNAVAILABLE","无法确认MCP路径");
            Path app=Paths.get(self.getPath()).toAbsolutePath().normalize();
            if(!SELF.equals(app.getFileName().toString()) || app.getParent()==null || !"install".equals(app.getParent().getFileName().toString()))throw new McpServiceException("UNSUPPORTED_APP_LAYOUT","仅支持已核对的单节点apps/install布局");
            Path root=app.getParent().getParent().resolve("upload").toRealPath();Path file=root.resolve(id+".app");
            if(!file.toRealPath().getParent().equals(root) || Files.isSymbolicLink(file))throw new McpServiceException("INVALID_APP_PACKAGE","待处理文件路径不合法");
            try(InputStream in=Files.newInputStream(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(out.size()+n>AppPackageMetadata.MAX_BYTES)throw new McpServiceException("PACKAGE_TOO_LARGE","待处理包超过50MiB");out.write(buffer,0,n);}return out.toByteArray();
            }
        }catch(IOException e){throw new McpServiceException("PACKAGE_NOT_FOUND","未找到本节点待处理包，请先通过上传工具或原生控制台准备");}
    }
    private static AppContext context(String id){return SDK.getAppAPI().getAppContext(id);}
    private static AppContext requireInstalled(String id){AppContext context=context(id);if(context==null || !SDK.getAppAPI().isInstalled(id))throw new McpServiceException("NOT_FOUND","目标应用未安装");return context;}
    private static Map<String,Object> snapshot(String id) {
        Map<String,Object> out=new LinkedHashMap<>();out.put("appId",id);AppContext c=context(id);
        out.put("installed",c!=null && SDK.getAppAPI().isInstalled(id));out.put("active",c!=null && SDK.getAppAPI().isActive(id));
        if(c!=null){out.put("name",c.getName());out.put("version",c.getVersion());out.put("buildNo",c.getBuildNo());out.put("runtimeState",c.getRuntimeState());out.put("suspended",c.isSuspend());out.put("startedAt",startTime(c));out.put("parentAppId",c.getParentContext()==null?"":c.getParentContext().getId());}
        return out;
    }
    private static long startTime(AppContext c){return c.getStartTime()==null?0:c.getStartTime().getTime();}
    private static boolean matches(AppContext c,AppPackageMetadata p){return c.getVersion()==p.version() && c.getBuildNo()==p.buildNo() && c.getName().equals(p.name());}
    static boolean newer(double version,int build,double oldVersion,int oldBuild){return version>oldVersion || (version==oldVersion && build>oldBuild);}
    private static boolean versionMatches(AppContext c,String version){String[] bits=version.split("\\.");return c.getVersion()==Double.parseDouble(bits[0]+"."+bits[1]) && c.getBuildNo()==Integer.parseInt(bits[2]);}
    static boolean acceptedLifecycle(JSONObject response,String id) {
        Object info=response.get("info");
        // Native 7 omits null success entries: a successful single-app operation can return {info:{}}.
        // This is only an acknowledgement; installed version/build/name and requested runtime state are still checked.
        if(info instanceof Map<?,?> perApp){if(perApp.isEmpty())return true;info=perApp.containsKey(id)?perApp.get(id):perApp.get(id+".app");}
        return info instanceof String message && (message.isEmpty() || "ok".equalsIgnoreCase(message));
    }
    static boolean acceptedOperation(JSONObject response) {
        if(!"ok".equals(response.getString("result")))return false;
        JSONObject body=response.getJSONObject("data");
        return body==null || ((!body.containsKey("status") || "ok".equals(body.getString("status"))) && (body.getString("error")==null || body.getString("error").isBlank()));
    }
    private static JSONObject data(JSONObject root){JSONObject data=root.getJSONObject("data");return data==null?root:data;}
    private static Map<String,Object> unknown(String id,String operation,String code){Map<String,Object> out=snapshot(id);out.put("operation",operation);out.put("errorCode",code);out.put("verified",false);out.put("status","OUTCOME_UNKNOWN");out.put("nextStep","先app.get及平台应用日志/原生进度核对，不自动重试写操作；中断或超时不保证原生任务取消");return out;}
    private static Map<String,Object> verified(Map<String,Object> result,boolean ok){result.put("verified",ok);result.put("status",ok?"VERIFIED":"OUTCOME_UNKNOWN");if(!ok)result.put("nextStep","先核对平台应用状态和日志，不自动重试");return result;}
    private static long deadline(int seconds){return System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);}
    private static void pause(){try{Thread.sleep(250);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new McpServiceException("INTERRUPTED","操作结果未知，底层任务可能继续执行");}}
    private static String required(Map<String,Object> args,String key){String value=text(args,key,"");if(value.isEmpty())throw new McpServiceException("INVALID_ARGUMENT","缺少"+key);return value;}
    private static String text(Map<String,Object> args,String key,String fallback){Object value=args.get(key);return value==null?fallback:String.valueOf(value).trim();}
    private static Map<String,String> params(String... pairs){Map<String,String> out=new LinkedHashMap<>();for(int i=0;i<pairs.length;i+=2)out.put(pairs[i],pairs[i+1]);return out;}
}
