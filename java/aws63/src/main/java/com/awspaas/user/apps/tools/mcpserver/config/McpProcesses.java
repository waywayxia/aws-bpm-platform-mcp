package com.awspaas.user.apps.tools.mcpserver.config;

/**
 * MCP 配置用到的维护视图流程定义。
 *
 * <p>配置 BO 的大文本字段（JSON Schema、差异全文）在平台上必须绑定真实流程实例
 * 才能保存，因此每次新建发布版或计划行之前都要先建一个维护视图实例。</p>
 *
 * <h2>🔴 流程定义 id 是「每套环境一个固定值」，不能跨版本抄</h2>
 *
 * <p>维护视图流程是在目标环境里建模出来的，它的 {@code processDefId} 由该环境生成，
 * 因此 <b>6.3GA 与 6.4/7.x 的值不同</b>。写死成另一个版本的值，表现为
 * {@code AWSObjectNotFindException: 流程定义未找到}，且极难从报错看出是 id 抄错了。</p>
 *
 * <table border="1">
 *   <caption>各版本实测值</caption>
 *   <tr><th>版本</th><th>流程名称</th><th>processDefId</th></tr>
 *   <tr><td>6.3GA</td><td>MCP服务配置</td>
 *       <td>{@code obj_f93b45724762465e8333f3a786f2a354}</td></tr>
 *   <tr><td>6.4/7.x</td><td>（同名）</td>
 *       <td>{@code obj_a0002bfa0505400b87928c103da84b26}</td></tr>
 * </table>
 *
 * <p>换环境/换版本时，改本类一处即可（{@link #TOOLSET}）。</p>
 */
public final class McpProcesses {

    /**
     * 工具集发布与工具定义的维护视图流程定义。
     *
     * <p><b>6.3GA 实测值</b>（流程名「MCP服务配置」，1 个用户任务「默认」，
     * 绑定表单 {@code 5873b294-9fc6-4576-adac-d89f136f55d2}）。
     * 7.x 的值是 {@code obj_a0002bfa0505400b87928c103da84b26}，两者不可混用。</p>
     */
    public static final String TOOLSET = "obj_f93b45724762465e8333f3a786f2a354";

    /**
     * 建模计划维护视图的流程定义。
     *
     * <p>🔴 <b>6.3GA 与 7.x 结构不同</b>：</p>
     * <ul>
     *   <li>7.x 有<b>两个</b>独立维护流程——工具集发布
     *       {@code obj_a0002bfa...} 与建模计划 {@code obj_a7c812f0...}；</li>
     *   <li>6.3GA 本环境只建了<b>一个</b> {@code MCP服务配置}，
     *       两个用途共用它，因此这里指向 {@link #TOOLSET}。</li>
     * </ul>
     *
     * <p>将来若在 6.3 上另建了专用的计划维护流程，只改这一处即可。</p>
     */
    public static final String MODEL_PLAN = TOOLSET;

    /** 6.4/7.x 的工具集发布流程 id，仅作对照与迁移提示，不要在本版本使用。 */
    public static final String TOOLSET_7X = "obj_a0002bfa0505400b87928c103da84b26";

    /** 6.4/7.x 的建模计划流程 id，仅作对照与迁移提示。 */
    public static final String MODEL_PLAN_7X = "obj_a7c812f0bfbd4342b27b4a65da07f9eb";

    private McpProcesses() {
    }
}
