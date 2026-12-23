package com.awspaas.user.apps.tools.mcpserver.config;

/**
 * MCP 配置用到的维护视图流程定义。
 *
 * <p>配置 BO 的大文本字段（JSON Schema、差异全文）在本实例上必须绑定真实流程实例
 * 才能保存，因此每次新建发布版或计划行之前都要先建一个维护视图实例。</p>
 */
public final class McpProcesses {

    /** 工具集发布与工具定义的维护视图。 */
    public static final String TOOLSET = "obj_a0002bfa0505400b87928c103da84b26";

    public static final String MODEL_PLAN = "obj_a7c812f0bfbd4342b27b4a65da07f9eb";

    private McpProcesses() {
    }
}
