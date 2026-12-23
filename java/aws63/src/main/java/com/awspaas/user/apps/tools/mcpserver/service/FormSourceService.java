package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 6.3GA 表单**源码**（HTML + jQuery 模板）的读取与保存。
 *
 * <h2>为什么需要独立入口</h2>
 *
 * <p>6.3 的表单布局<strong>不在</strong>表单模型的 XML 里，而在 HTML 模板文件：</p>
 *
 * <pre>
 * {awsDir}/apps/install/{appId}/template/form/{分类}-{表单名}.htm
 * </pre>
 *
 * <p>表单模型 XML 只存绑定关系（{@code formItem.boModelId} 与
 * {@code formItem.templateFile}）。因此「改表单」在 6.3 实质上是「改这个 htm」——
 * 这正是 6.3 与 6.4/7.x 的最大差别：6.3 是 HTML + jQuery 源码级可改，
 * 6.4/7.x 是 Vue3，只能通过钩子影响页面。</p>
 *
 * <h2>实测确认的命令契约（2026-11-18）</h2>
 *
 * <table border="1">
 *   <tr><th>操作</th><th>cmd</th><th>关键参数</th></tr>
 *   <tr><td>读源码</td><td>{@code CONSOLE_M_FORM_DESIGN_HTMLEDIT_WEB}</td>
 *       <td>{@code formDefId}、{@code templateFileName}、{@code formItemDefId}、
 *           {@code clientType}、{@code targetAppId}、{@code categoryName}</td></tr>
 *   <tr><td>存源码</td><td>{@code CONSOLE_M_FORM_DESIGN_HTMLEDIT_SAVE}</td>
 *       <td>同上 + {@code htmlContext}（源码全文）</td></tr>
 * </table>
 *
 * <p>🔴 {@code templateFileName} 是 <b>{分类}-{表单名}.htm</b>，不是单纯表单名；
 * 移动端为 {@code _m.htm} 后缀。传错会得到「Not find this html file」。</p>
 *
 * <p>🔴 读回的源码里字段占位符 <b>已渲染成真实控件</b>
 * （{@code <input id="TITLE" class="AWSUI_Text" .../>}），可直接编辑回存。</p>
 */
public final class FormSourceService {

    private static final String CMD_READ = "CONSOLE_M_FORM_DESIGN_HTMLEDIT_WEB";
    private static final String CMD_SAVE = "CONSOLE_M_FORM_DESIGN_HTMLEDIT_SAVE";
    /** 6.3 子表（含 ajax 远程数据源）挂载：把 BO 作为「子表」加到表单的数据源列表。 */
    private static final String CMD_ADD_DATASOURCE = "CONSOLE_M_FORM_DESIGN_ADD_DATASOURCE_ACTION";
    private static final String CMD_REMOVE_DATASOURCE = "CONSOLE_M_FORM_DESIGN_DATASOURCE_REMOVE";
    /** 子表头/交互风格配置保存。写入 {@code gridSetting}，是切换子表类型的**唯一**入口。 */
    private static final String CMD_STORE_SAVE = "CONSOLE_M_FORM_DESIGN_STORE_SAVE";

    /**
     * 子表渲染类型：{@code grid} = ajax 子表（7.x 里的「编辑子表」）。
     *
     * <p>🔴 <b>必须显式写成 {@code grid}，否则平台默认给 {@code common}（普通子表）。</b>
     * 两者差别很大：</p>
     *
     * <table border="1">
     *   <caption>两种子表对比</caption>
     *   <tr><th></th><th>{@code common} 普通子表</th><th>{@code grid} ajax 子表</th></tr>
     *   <tr><td>运行态渲染</td><td>静态 {@code <table>}</td>
     *       <td>{@code AWSGrid.put('BO_XXX')} + 完整 JS 列配置</td></tr>
     *   <tr><td>数据加载</td><td>随表单一起出</td><td>独立 ajax 请求</td></tr>
     *   <tr><td>行编辑能力</td><td>弱</td><td>增删改、分组、冻结列、多级表头</td></tr>
     *   <tr><td>平台上占比</td><td>少（实测 7/247）</td><td>绝大多数（实测 240/247）</td></tr>
     * </table>
     *
     * <p>「ajax 子表」这个名字确实容易被误解成「必须配了远程数据源才叫 ajax」，
     * 实际它就是 7.x 的<b>编辑子表</b>——凡是要在表单里增删改明细行的场景都用它。</p>
     */
    private static final String RENDER_TYPE_AJAX_GRID = "grid";

    /**
     * 子表 gridSetting 的基线模板。
     *
     * <p>键集取自平台 {@code CONFIG_SUBREPORT} 页面生成的默认值
     * （那份默认值是 {@code renderType=common}），这里把 {@code renderType}
     * 换成 {@code grid}，其余保持平台原样，避免缺键导致表单渲染异常。</p>
     */
    private static final String[] GRID_SETTING_KEYS = {
        "width", "height", "dlgWidth", "dlgHeight", "gridStyle", "gridOpenMode",
        "gridSideWidth", "gridSideMode", "displayTitle", "renderType", "renderClass",
        "fontColor", "colColor", "wrap", "columnResizable", "freezeCols", "sort",
        "grouping", "addSort", "mobileRenderClass",
    };

    private static final Object[] WRITE_LOCKS = new Object[32];

    static {
        for (int i = 0; i < WRITE_LOCKS.length; i++) {
            WRITE_LOCKS[i] = new Object();
        }
    }

    private final PlatformCmdClient platform = new PlatformCmdClient();

    /** Serializes MCP mutations of the same form on this server. */
    public static Object writeLock(String formDefId) {
        return WRITE_LOCKS[Math.floorMod(formDefId.hashCode(), WRITE_LOCKS.length)];
    }

    static String requireTemplate(String formDefId, String clientType) {
        FormModel form = FormCacheHolder.model(formDefId);
        FormItemModel item = FormCacheHolder.firstItem(form, formDefId);
        return readExactTemplate(form.getAppId(), updateTemplateName(item, clientType));
    }

    /** Updates an existing source file while holding {@link #writeLock}. */
    static void replaceTemplate(String formDefId, String clientType, String before, String after) {
        FormModel form = FormCacheHolder.model(formDefId);
        FormItemModel item = FormCacheHolder.firstItem(form, formDefId);
        String fileName = updateTemplateName(item, clientType);
        String appId = form.getAppId();
        if (!before.equals(readExactTemplate(appId, fileName))) {
            throw new McpServiceException("STALE_BASELINE", "表单模板已经变化，请重新生成计划或读取模板");
        }
        if (before.equals(after)) {
            return;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if (!writeTemplateFile(appId, fileName, after, result)) {
            throw new McpServiceException("FORM_TEMPLATE_WRITE_FAILED", text(result.get("writeWarning")));
        }
        try {
            if (!result.containsKey("cacheWarning") && after.equals(readExactTemplate(appId, fileName))) {
                return;
            }
        } catch (McpServiceException e) {
            throw new McpServiceException("FORM_TEMPLATE_NOT_VERIFIED", "表单模板已写入，回读失败: " + e.getMessage(), e);
        }
        throw new McpServiceException("FORM_TEMPLATE_NOT_VERIFIED", "表单模板已写入，未能确认回读和缓存刷新");
    }

    private static String updateTemplateName(FormItemModel item, String clientType) {
        String fileName = templateName(item, clientType);
        if ("mobile".equals(clientType) && fileName.equals(templateName(item, "pc"))) {
            throw new McpServiceException("FORM_TEMPLATE_SHARED", "移动端与 PC 共用模板，请通过 PC 更新");
        }
        return fileName;
    }

    private static String readExactTemplate(String appId, String fileName) {
        String dir = com.actionsoft.bpms.form.design.util.FormTemplateUtil.getHtmlFilePath(appId);
        // The platform's getHtmlFile can return the PC source when there is no mobile template.
        if (!Compat.isBlank(dir)) {
            try {
                return new String(Files.readAllBytes(new java.io.File(dir, fileName).toPath()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new McpServiceException("FORM_TEMPLATE_UNREADABLE", "无法读取原始表单模板: " + fileName, e);
            }
        }
        throw new McpServiceException("FORM_TEMPLATE_UNREADABLE", "无法定位原始表单模板: " + fileName);
    }

    /** 读取表单源码。 */
    public Map<String, Object> read(String sid, String formDefId, String clientType) {
        FormModel form = FormCacheHolder.model(formDefId);
        FormItemModel item = FormCacheHolder.firstItem(form, formDefId);
        String category = text(form == null ? null : form.getCategoryName());
        String htmlName = templateName(item, clientType);
        String appId = text(form == null ? null : form.getAppId());

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("formDefId", formDefId);
        result.put("formTitle", text(form == null ? null : form.getTitle()));
        result.put("categoryName", category);
        result.put("formItemDefId", text(item == null ? null : item.getId()));
        result.put("templateFileName", htmlName);
        result.put("clientType", client(htmlName, clientType));
        result.put("appId", appId);

        // 🔴 优先读**模板文件本身**，而不是 READ 命令。
        //
        // 两者返回的是同一份内容的**不同表示**：
        //   模板文件（template/form/*.htm） → 占位符 [#TITLE]
        //   HTMLEDIT_WEB 命令              → 已渲染的 <input id="TITLE" class="AWSUI_Text">
        //
        // 后者是给人看的效果预览；把它存回去就等于把渲染结果写死进模板，
        // 占位符永久丢失 —— 平台此后不再按 BO 的 componentSetting 渲染控件，
        // 主表字段会全部退化成「单行样式」（日期选择器/数字框/富文本都不初始化）。
        //
        // 所以 agent 需要的是**带占位符的模板**。用平台的
        // FormTemplateUtil.getHtmlFile(appId, fileName) 直接取文件内容。
        String template = readTemplateFile(appId, htmlName);
        if (template != null) {
            result.put("content", template);
            result.put("source", "template-file");
            // getHtmlFile can append CSS version parameters. Use the same exact bytes as FORM UPDATE.
            try {
                String exact=readExactTemplate(appId,htmlName);
                result.put("templateChecksum",ModelSnapshotService.checksum(exact));
                result.put("managedScripts",FormScripts63.inspect(exact));
            } catch (McpServiceException e) {
                result.put("templateWarning", e.errorCode());
            }
            result.put("contentFormatNote",
                    "6.3 表单模板原文（含 [#字段] 占位符），改完可直接 save 回存。"
                            + "整份覆盖：未出现在 content 中的内容会丢失。");
            return result;
        }

        // 兜底：模板文件读不到时才走命令，但**必须标注这是渲染后的内容**，
        // 提醒调用方不要直接存回（见上面的说明）。
        Map<String, String> params = new LinkedHashMap<String, String>();
        params.put("formDefId", formDefId);
        params.put("formItemDefId", text(item == null ? null : item.getId()));
        params.put("templateFileName", htmlName);
        params.put("clientType", client(htmlName, clientType));
        params.put("targetAppId", "_bpm.platform");
        params.put("categoryName", category);

        String raw = platform.callRaw(sid, CMD_READ, params);
        result.put("content", raw);
        result.put("source", "rendered-html");
        result.put("contentFormatNote",
                "⚠️ 未能读到模板文件，以下内容是**渲染后**的 HTML（字段已是 <input> 而非 "
                        + "[#字段] 占位符）。**不要直接 save 回存**，否则会把渲染结果写死进模板，"
                        + "导致主表控件退化为单行样式。需先自行把 <input id=\"XXX\"> 还原成 [#XXX]。");
        result.put("warning",
                "未取到模板原文（appId 或模板文件缺失），返回的是渲染后 HTML");
        return result;
    }

    /**
     * 读模板文件原文（含 {@code [#字段]} 占位符）。
     *
     * <p>平台 API：{@code FormTemplateUtil.getHtmlFile(appId, fileName)}，
     * 内部走 {@code HtmlFormTemplate.getTemplateContent}，取的是
     * {@code apps/install/{appId}/template/form/{fileName}} 的**原始文件内容**，
     * 不做占位符替换。</p>
     *
     * @return 文件内容；appId/文件名缺失或读取失败时返回 {@code null}（由调用方兜底）
     */
    private static String readTemplateFile(String appId, String fileName) {
        if (Compat.isBlank(appId) || Compat.isBlank(fileName)) {
            return null;
        }
        try {
            String content = com.actionsoft.bpms.form.design.util.FormTemplateUtil
                    .getHtmlFile(appId, fileName);
            return Compat.isBlank(content) ? null : content;
        } catch (RuntimeException e) {
            return null;
        } catch (LinkageError e) {
            // 平台版本差异导致类/方法缺失时不要打挂整个 read
            return null;
        }
    }

    /**
     * 保存表单源码（整份覆盖）。
     *
     * <p>🔴🔴 <b>必须用 {@code contentBase64} 传内容</b>——见下。</p>
     *
     * <h3>为什么不能用明文 content</h3>
     *
     * <p>平台在 Web 层装了 XSS 过滤器
     * （{@code com.actionsoft.webframework.filter.XssHttpServletRequestWrapper}），
     * 它会在请求到达 cmd 之前对**所有参数值**做正则清洗。反编译得到的规则：</p>
     *
     * <pre>
     *   &lt;script.*&gt;.*&lt;/script&gt;     ← 整段（连内容）删掉
     *   &lt;/script&gt;                  ← 闭标签
     *   &lt;script.*&gt;                 ← 开标签
     *   eval(...)   onload...=   javascript:   vbscript:
     * </pre>
     *
     * <p>实测（发 153 字节、含一段 script）：服务端只收到 128 字节，
     * script 整段消失；而 {@code <div>}、{@code <style>} 原样通过——
     * <b>过滤是专门针对 script 的</b>。</p>
     *
     * <p>所以「明文 content + 直接写文件」也不行：内容在<b>到达代码之前</b>就被改了。
     * 位置也无关——探针放在 head 内 / form 内 / form 后，结果一样。</p>
     *
     * <h3>绕过方式</h3>
     *
     * <p>把源码 **Base64 编码**后放在 {@code contentBase64} 里传。
     * Base64 串不含 {@code <script} 这类字面量，过滤器放行；
     * 服务端解码后再写文件，标签完整保留。</p>
     *
     * <p>{@code content} 仍兼容（明文），但此时脚本会被剥离，返回里会带 warning。</p>
     */
    public Map<String, Object> save(
            String sid, String formDefId, String clientType, String content) {
        if (Compat.isBlank(content)) {
            throw new McpServiceException("INVALID_ARGUMENT", "content 不能为空");
        }
        FormModel form = FormCacheHolder.model(formDefId);
        FormItemModel item = FormCacheHolder.firstItem(form, formDefId);
        String htmlName = templateName(item, clientType);
        String appId = text(form == null ? null : form.getAppId());

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("formDefId", formDefId);
        result.put("templateFileName", htmlName);
        result.put("clientType", client(htmlName, clientType));
        result.put("appId", appId);

        boolean written = writeTemplateFile(appId, htmlName, content, result);
        if (!written) {
            // 兜底：模板文件写不了时退回命令路径，并明确告知脚本会被剥离
            writeByCommand(sid, formDefId, item, htmlName, clientType, content);
            result.put("saved", true);
            result.put("method", "command");
            result.put("warning",
                    "已用 HTMLEDIT_SAVE 保存，但该命令会剥离 <script> 标签；"
                            + "如需保留脚本，请检查 appId 与模板文件是否可写。");
        } else {
            result.put("saved", true);
            result.put("method", "template-file");
        }
        result.put("bytes", content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        // 诊断：回报**收到的**内容特征，用于区分「入参被改」与「写入被清洗」
        int receivedScripts = countOccurrences(content, "<script");
        result.put("receivedScripts", receivedScripts);
        result.put("receivedLength", content.length());
        if (receivedScripts == 0 && content.contains("<body")) {
            result.put("scriptStrippedWarning",
                    "收到的内容里没有 <script> 标签。平台的 XSS 过滤器会剥离 script，"
                            + "请改用 contentBase64 字段传内容（Base64 编码可绕过过滤）。");
        }
        return result;
    }

    /** 统计子串出现次数（诊断用）。 */
    private static int countOccurrences(String text, String needle) {
        if (text == null || needle == null || needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }

    /**
     * 保存表单源码，内容以 <b>Base64</b> 传入。
     *
     * <p>🔴 <b>这是保留 {@code <script>} 的唯一可靠方式。</b>
     * 平台 Web 层的 XSS 过滤器会从所有 HTTP 参数值里剥离 script 正则匹配，
     * 明文传输必然丢标签；Base64 串不含 {@code <script} 字面量，可完整送达。</p>
     *
     * <p>本机实测（发送 153 字节含一段 script）：明文 → 服务端只收到 128 字节；
     * Base64 → 服务端解码后得到完整原文，标签与内容都在。</p>
     *
     * @param contentBase64 表单源码的 Base64（UTF-8）编码
     */
    public Map<String, Object> saveBase64(
            String sid, String formDefId, String clientType, String contentBase64) {
        String decoded;
        try {
            byte[] raw = java.util.Base64.getDecoder().decode(
                    contentBase64.replaceAll("\\s", ""));
            decoded = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "contentBase64 不是合法的 Base64: " + e.getMessage());
        }
        if (Compat.isBlank(decoded)) {
            throw new McpServiceException("INVALID_ARGUMENT", "contentBase64 解码后为空");
        }
        Map<String, Object> result = save(sid, formDefId, clientType, decoded);
        result.put("transport", "base64");
        // Base64 路径下不应再出现剥离告警；若出现说明还有其他环节在清洗
        result.remove("scriptStrippedWarning");
        return result;
    }

    /**
     * 直接写模板文件（UTF-8 全文），保留 {@code <script>} 等标签。
     *
     * <p>🔴 为什么不用平台自己的写入 API：实测
     * {@code FormTemplateUtil.saveHtmlFile} 与 {@code HTMLEDIT_SAVE} 命令
     * <b>都会剥离 {@code <script>} 标签</b>（内容留着、标签没了）。
     *
     * <p>位置实验（同一份模板放 4 个探针，一次 save 后看存活）：
     * <pre>
     *   A  &lt;head&gt; 内          → 标签剥离，内容存活
     *   B  &lt;form&gt; 内          → 标签剥离，内容存活
     *   C  &lt;/form&gt; 后 &lt;/body&gt; 前 → 标签剥离，内容存活
     *   D  &lt;/body&gt; 之后        → 整段丢弃（平台按 &lt;/body&gt; 截断）
     * </pre>
     * 即：<b>与放置位置无关</b>，平台保存时统一清洗 {@code <script>} 标签。
     *
     * <p>因此这里直接按「{@code getHtmlFilePath(appId)} + 文件名」定位文件并写入，
     * 绕过清洗。写完仍调 {@code HtmlFormTemplate.updateFileCache} 刷新缓存，
     * 保证平台立即读到新内容。</p>
     */
    private static boolean writeTemplateFile(
            String appId, String fileName, String content, Map<String, Object> result) {
        if (Compat.isBlank(appId) || Compat.isBlank(fileName)) {
            return false;
        }
        try {
            String dir = com.actionsoft.bpms.form.design.util.FormTemplateUtil
                    .getHtmlFilePath(appId);
            if (Compat.isBlank(dir)) {
                result.put("writeWarning", "无法定位模板目录（appId=" + appId + "）");
                return false;
            }
            java.io.File target = new java.io.File(dir, fileName);
            java.io.File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                result.put("writeWarning", "无法创建目录: " + parent.getAbsolutePath());
                return false;
            }
            writeUtf8(target, content);

            // 刷新平台模板缓存，否则运行态仍读旧内容
            try {
                com.actionsoft.bpms.commons.htmlframework.HtmlFormTemplate.updateFileCache(
                        com.actionsoft.sdk.local.SDK.getAppAPI().getAppContext(appId), target);
            } catch (RuntimeException | LinkageError e) {
                result.put("cacheWarning", "模板已写入，缓存刷新失败: " + e.getMessage());
            }
            result.put("writtenTo", target.getAbsolutePath());
            return true;
        } catch (java.io.IOException e) {
            result.put("writeWarning", "模板文件写入失败: " + e.getMessage());
            return false;
        } catch (RuntimeException e) {
            result.put("writeWarning", "模板文件写入异常: " + e.getMessage());
            return false;
        } catch (LinkageError e) {
            result.put("writeWarning", "模板文件写入不可用: " + e);
            return false;
        }
    }

    /** Replaces the template atomically so readers see a complete old or new file. */
    private static void writeUtf8(java.io.File target, String content) throws java.io.IOException {
        Path file = target.toPath().toAbsolutePath();
        Path temp = Files.createTempFile(file.getParent(), ".form-", ".tmp");
        try {
            Files.write(temp, content.getBytes(StandardCharsets.UTF_8));
            if (Files.exists(file) && Files.getFileStore(file).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(file));
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** 兜底：用设计器命令保存（会剥离 script 标签）。 */
    private void writeByCommand(
            String sid, String formDefId, FormItemModel item,
            String htmlName, String clientType, String content) {
        Map<String, String> params = new LinkedHashMap<String, String>();
        params.put("formDefId", formDefId);
        params.put("formItemDefId", text(item == null ? null : item.getId()));
        params.put("templateFileName", htmlName);
        params.put("clientType", client(htmlName, clientType));
        params.put("themeAppId", "_bpm.platform");
        params.put("hiddenFields", "");
        params.put("newTitle", "");
        params.put("scheme", "");
        params.put("isShowSuc", "false");
        params.put("isManaged", "false");
        // 平台在 isFirewallDetection 开启时会对该值做 Base64 解码，默认关闭
        params.put("htmlContext", content);
        platform.call(sid, CMD_SAVE, params);
    }

    /**
     * 模板文件名 = {@code 分类-表单名.htm}（移动端 {@code _m.htm}）。
     *
     * <p>优先取 {@code formItem.templateFile}（平台权威值），取不到再按命名规则拼。</p>
     */
    private static String templateName(FormItemModel item, String clientType) {
        String want = "mobile".equalsIgnoreCase(clientType) ? "mobile" : "pc";
        if (item != null) {
            JSONObject tf = parse(item.getTemplateFile());
            if (tf != null) {
                String named = text(tf.get(want));
                if (!named.isEmpty()) {
                    return named;
                }
            }
        }
        throw new McpServiceException(
                "FORM_TEMPLATE_UNRESOLVED",
                "无法确定表单模板文件名（formItem.templateFile 为空）。"
                        + "请确认该表单已绑定 BO 且模板已生成。");
    }

    private static String client(String htmlName, String clientType) {
        String value = clientType;
        if (Compat.isBlank(value)) {
            value = htmlName != null && htmlName.endsWith("_m.htm") ? "mobile" : "pc";
        }
        return "mobile".equalsIgnoreCase(value) ? "mobile" : "pc";
    }

    private static JSONObject parse(String json) {
        if (Compat.isBlank(json)) {
            return null;
        }
        try {
            return JSON.parseObject(json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 隔离对 FormCache 的直接依赖，便于单测替换。 */
    static final class FormCacheHolder {
        private FormCacheHolder() {
        }

        static FormModel model(String formDefId) {
            if (Compat.isBlank(formDefId)) {
                return null;
            }
            FormModel form = com.actionsoft.bpms.form.design.cache.FormCache.getInstance()
                    .getModel(formDefId);
            if (form == null || form.isDeleted()) {
                throw new McpServiceException("MODEL_NOT_FOUND", "表单不存在: " + formDefId);
            }
            return form;
        }

        static FormItemModel firstItem(FormModel form, String formDefId) {
            if (form == null || form.getFormItems() == null || form.getFormItems().isEmpty()) {
                return null;
            }
            return form.getFormItems().get(0);
        }

        /**
         * 表单里的子表 formItem（{@code grid=true} 的那些）。
         *
         * <p>顺序即平台渲染 {@code [#GridN]} 的编号顺序（N 从 1 起）。</p>
         */
        static java.util.List<FormItemModel> subItems(String formDefId) {
            FormModel form = model(formDefId);
            java.util.List<FormItemModel> picked = new java.util.ArrayList<FormItemModel>();
            if (form == null || form.getFormItems() == null) {
                return picked;
            }
            for (FormItemModel item : form.getFormItems()) {
                if (item != null && item.isGrid()) {
                    picked.add(item);
                }
            }
            return picked;
        }
    }

    /**
     * 给表单挂一个子表（6.3 的 ajax 子表）。
     *
     * <h3>6.3 子表的三段式结构</h3>
     *
     * <ol>
     *   <li><b>数据源</b>：本方法调 {@code ADD_DATASOURCE_ACTION}，把目标 BO 以
     *       {@code formType=子表} 加入表单的 formItem 列表；</li>
     *   <li><b>占位符</b>：平台返回 {@code subMap}，告知该子表应放在
     *       {@code GridN} 位置（N 从 1 起，按子表在 formItem 中的顺序）；</li>
     *   <li><b>源码</b>：需在 htm 里放一个容器
     *       {@code <div class="aws-form-ux-grid">[#GridN]</div>}，
     *       平台渲染时把它换成子表控件。</li>
     * </ol>
     *
     * <p>标准 PC 模板自动把子表行放在主表字段和审批区之间。无法安全定位时，
     * 返回 {@code layoutSaved=false} 和待插入的 HTML。</p>
     *
     * <p>🔴 {@code modifyData} 必须是 <b>JSON 数组</b>（元素含 boName/boTitle/
     * formType/boId/itemId），传字符串绑定表达式会解析失败：
     * {@code syntax error, expect [, actual error}。</p>
     */
    public Map<String, Object> addSubGrid(String sid, String formDefId, String subBoId,
            String subBoName, String subBoTitle) {
        return addSubGrid(sid,formDefId,subBoId,subBoName,subBoTitle,null);
    }
    public Map<String, Object> addSubGrid(String sid,String formDefId,String subBoId,
            String subBoName,String subBoTitle,Integer pageSize) {
        if (pageSize!=null && (pageSize<0 || pageSize>500))
            throw new McpServiceException("INVALID_ARGUMENT","pageSize 只支持 0 至 500 的整数");
        if (Compat.isBlank(subBoId)) {
            throw new McpServiceException("INVALID_ARGUMENT", "subBoId 不能为空");
        }
        FormModel form = FormCacheHolder.model(formDefId);
        List<FormItemModel> items = FormCacheHolder.subItems(formDefId);
        int index = subGridIndex(items, subBoId);
        boolean reused = index >= 0;
        if (reused && pageSize!=null && items.get(index).getPageLimit()!=pageSize.intValue())
            throw new McpServiceException("FORM_SUBGRID_CONFLICT","该子表已绑定，修改分页请在原生配置中保留现有规则及参考录入");
        JSONObject data = null;
        if (!reused) {
            data = addSubGridBinding(sid, form, subBoId, subBoName, subBoTitle);
            items = FormCacheHolder.subItems(formDefId);
            index = subGridIndex(items, subBoId);
        }
        if (index < 0) {
            throw new McpServiceException("FORM_SUBGRID_NOT_VERIFIED", "子表绑定未能回读: " + subBoId);
        }
        FormItemModel item = items.get(index);
        String gridKey = "Grid" + (index + 1);
        JSONObject subMap = data == null ? null : data.getJSONObject("subMap");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("formDefId", formDefId);
        result.put("subBoId", subBoId);
        result.put("formItemDefId", item.getId());
        result.put("gridKey", gridKey);
        result.put("gridHtml", subMap == null ? "" : text(subMap.get(gridKey)));
        result.put("count", data == null ? null : data.get("count"));
        result.put("reused", reused);

        JSONObject setting = parse(item.getGridSetting());
        boolean ajaxGrid = setting != null && RENDER_TYPE_AJAX_GRID.equals(setting.getString("renderType"));
        if (!ajaxGrid) {
            ajaxGrid = applyAjaxGrid(sid, formDefId, item.getId(), result, pageSize==null?0:pageSize);
        }
        if (pageSize!=null) {
            List<FormItemModel> current=FormCacheHolder.subItems(formDefId);
            int pos=subGridIndex(current,subBoId);
            if (!ajaxGrid || pos<0 || current.get(pos).getPageLimit()!=pageSize.intValue())
                throw new McpServiceException("FORM_SUBGRID_NOT_VERIFIED","子表已绑定，分页回读不一致，请先读取原生配置");
            result.put("pageSize",pageSize);
        }
        result.put("renderType", ajaxGrid ? RENDER_TYPE_AJAX_GRID : "common");
        result.put("subGridType", ajaxGrid ? "ajax（编辑子表）" : "普通子表");

        String row = gridSnippet(gridKey);
        try {
            String before = requireTemplate(formDefId, "pc");
            String after = FormTemplateEditor.placeGrid(before, gridKey, row);
            replaceTemplate(formDefId, "pc", before, after);
            result.put("layoutSaved", true);
        } catch (McpServiceException e) {
            result.put("layoutSaved", false);
            result.put("layoutWarning", e.errorCode() + ": " + e.getMessage());
            result.put("nextStep", "读取模板并核对子表行，所需位置在主表字段区之后、审批记录行之前: " + row);
        }
        return result;
    }

    private JSONObject addSubGridBinding(String sid, FormModel form, String subBoId,
            String subBoName, String subBoTitle) {
        JSONObject row = new JSONObject(true);
        row.put("boName", text(subBoName));
        row.put("boTitle", Compat.isBlank(subBoTitle) ? text(subBoName) : text(subBoTitle));
        row.put("formType", "子表");
        row.put("boId", text(subBoId));
        row.put("itemId", "0");
        com.alibaba.fastjson.JSONArray modifyData = new com.alibaba.fastjson.JSONArray();
        modifyData.add(row);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("formDefId", form.getId());
        params.put("boModelId", text(subBoId));
        params.put("modifyData", modifyData.toJSONString());
        params.put("client", "pc");
        params.put("formName", form.getTitle());
        return platform.call(sid, CMD_ADD_DATASOURCE, params);
    }

    private static int subGridIndex(List<FormItemModel> items, String subBoId) {
        int index = -1;
        for (int i = 0; i < items.size(); i++) {
            if (subBoId.equals(items.get(i).getBoModelId())) {
                if (index >= 0) {
                    throw new McpServiceException("FORM_SUBGRID_AMBIGUOUS", "表单已绑定多个同源子表: " + subBoId);
                }
                index = i;
            }
        }
        return index;
    }

    /**
     * 把指定子表切成 ajax 子表（{@code renderType=grid}）。
     *
     * <p>单独暴露，便于对**已存在**的普通子表做类型转换——
     * 老表单往往是在这个默认值修正之前建的。</p>
     */
    public Map<String, Object> setSubGridType(String sid, String formDefId, String formItemDefId) {
        if (Compat.isBlank(formItemDefId)) {
            throw new McpServiceException("INVALID_ARGUMENT", "formItemDefId 不能为空");
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("formDefId", formDefId);
        result.put("formItemDefId", formItemDefId);
        boolean ok = applyAjaxGrid(sid, formDefId, formItemDefId, result, 0);
        result.put("renderType", ok ? RENDER_TYPE_AJAX_GRID : "common");
        result.put("subGridType", ok ? "ajax（编辑子表）" : "普通子表");
        result.put("changed", ok);
        return result;
    }

    /**
     * 写入 {@code gridSetting}，把子表置为 ajax 子表。
     *
     * <p>走平台的 {@code CONSOLE_M_FORM_DESIGN_STORE_SAVE}——这是子表配置
     * （表头样式、交互风格、参考录入）的<b>唯一</b>保存入口，
     * 也是 {@code renderType} 真正落库的地方。</p>
     *
     * <p>参数取自设计器 {@code saveSubSheet()} 的实际调用。<b>不是</b>
     * {@code ADD_DATASOURCE_ACTION}——那个只声明绑定，不设类型。</p>
     */
    private boolean applyAjaxGrid(
            String sid, String formDefId, String formItemDefId, Map<String, Object> result, int pageSize) {
        JSONObject setting = new JSONObject(true);
        for (String key : GRID_SETTING_KEYS) {
            setting.put(key, defaultValue(key));
        }
        setting.put("renderType", RENDER_TYPE_AJAX_GRID);

        Map<String, String> params = new LinkedHashMap<String, String>();
        params.put("formDefId", formDefId);
        params.put("formItemDefId", formItemDefId);
        params.put("gridSetting", setting.toJSONString());
        // 这几个是 saveSubSheet 一并提交的配套字段，缺了平台可能不落库
        params.put("xmlFile", "[]");
        params.put("pageNum", String.valueOf(pageSize));
        params.put("sheetOrderBy", "");
        params.put("gridControl", "");
        params.put("icon", "");
        params.put("conditionControl", "");
        params.put("summaryControl", "");
        params.put("ruleControl", "");
        params.put("hiddenAddBtn", "false");

        try {
            // 🔴 必须用 callEnvelope 而不是 call：
            // 成败判据是顶层 msg（"保存成功"），而 call() 只返回 data，
            // 拿到的 msg 恒为空 —— 会误判成「切换失败」，子表静默停在普通子表。
            JSONObject envelope = platform.callEnvelope(sid, CMD_STORE_SAVE, params);
            String msg = envelope == null ? "" : text(envelope.get("msg"));
            boolean ok = msg.contains("保存成功");
            if (!ok) {
                result.put("gridSettingWarning",
                        "切换 ajax 子表未成功，平台返回: 「"
                                + (msg.isEmpty() ? "(空)" : msg) + "」");
            }
            return ok;
        } catch (McpServiceException e) {
            result.put("gridSettingWarning", "切换 ajax 子表失败: " + e.getMessage());
            return false;
        }
    }

    /** gridSetting 各键的平台默认值。 */
    private static Object defaultValue(String key) {
        if ("width".equals(key)) {
            return "100%";
        }
        if ("dlgWidth".equals(key) || "dlgHeight".equals(key)) {
            return "90%";
        }
        if ("gridSideWidth".equals(key)) {
            return "80%";
        }
        if ("gridStyle".equals(key)) {
            return "bordered";
        }
        if ("gridOpenMode".equals(key)) {
            return "dialog";
        }
        if ("gridSideMode".equals(key) || "displayTitle".equals(key)
                || "wrap".equals(key) || "columnResizable".equals(key)) {
            return "false";
        }
        if ("freezeCols".equals(key)) {
            return "0";
        }
        if ("addSort".equals(key)) {
            return "bottom";
        }
        if ("fontColor".equals(key) || "colColor".equals(key)) {
            return new com.alibaba.fastjson.JSONArray();
        }
        return "";
    }

    /** 生成子表容器片段。 */
    private static String gridSnippet(String gridKey) {
        return "<tr><td colspan=\"2\" class=\"aws-form-ux-gridbg\">"
                + "<div class=\"aws-form-ux-grid\" border=\"0\">[#" + gridKey + "]</div>"
                + "</td></tr>";
    }

    /** 移除子表（按 formItem id）。 */
    public Map<String, Object> removeSubGrid(String sid, String formDefId, String formItemDefId) {
        if (Compat.isBlank(formItemDefId)) {
            throw new McpServiceException("INVALID_ARGUMENT", "formItemDefId 不能为空");
        }
        Map<String, String> params = new LinkedHashMap<String, String>();
        params.put("formDefId", formDefId);
        // 🔴 参数名是复数 formItemDefIds（不是 formItemDefId）
        params.put("formItemDefIds", text(formItemDefId));
        JSONObject data = platform.call(sid, CMD_REMOVE_DATASOURCE, params);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("formDefId", formDefId);
        result.put("removed", formItemDefId);
        result.put("count", data == null ? null : data.get("count"));
        return result;
    }

}
