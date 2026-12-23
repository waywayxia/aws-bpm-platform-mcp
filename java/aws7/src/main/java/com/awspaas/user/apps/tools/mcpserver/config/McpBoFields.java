package com.awspaas.user.apps.tools.mcpserver.config;

/**
 * MCP 配置 BO 的唯一字段映射入口。
 *
 * <p>字段名必须与设计器中的实际模型完全一致。主子表通过平台生成的 BINDID
 * 关联，不额外维护 RELEASE_ID。</p>
 */
public final class McpBoFields {

    public static final String RELEASE_BO = "BO_EU_MCP_TOOL_RELEASE";
    public static final String DEFINITION_BO = "BO_EU_MCP_TOOL_DEFINITION";
    public static final String IDEMPOTENCY_BO = "BO_EU_MCP_IDEMPOTENCY";

    public static final String RELEASE_VERSION = "RELEASE_VERSION";
    public static final String RELEASE_STATUS = "STATUS";
    public static final String RELEASE_DESCRIPTION = "DESCRIPTION";
    public static final String RELEASE_CHECKSUM = "CHECKSUM";
    public static final String PUBLISHED_BY = "PUBLISHED_BY";
    public static final String PUBLISHED_AT = "PUBLISHED_AT";

    public static final String ACTION_CODE = "ACTION_CODE";
    public static final String TOOL_NAME = "TOOL_NAME";
    public static final String TOOL_DESCRIPTION = "DESCRIPTION";
    public static final String TOOL_VERSION = "TOOL_VERSION";
    public static final String ENABLED = "ENABLED";
    public static final String INPUT_SCHEMA = "INPUT_SCHEMA";
    public static final String OUTPUT_SCHEMA = "OUTPUT_SCHEMA";
    public static final String READ_ONLY = "READ_ONLY";
    public static final String DESTRUCTIVE = "DESTRUCTIVE";
    public static final String IDEMPOTENT = "IDEMPOTENT";
    public static final String OPEN_WORLD = "OPEN_WORLD";
    public static final String PERMISSION_CODE = "PERMISSION_CODE";
    public static final String MAX_PAGE_SIZE = "MAX_PAGE_SIZE";
    public static final String TIMEOUT_SECONDS = "TIMEOUT_SECONDS";
    public static final String SORT_NO = "SORT_NO";
    public static final String REMARK = "REMARK";

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_DISABLED = "DISABLED";

    public static final String KEY_HASH = "KEYHASH";
    public static final String REQUEST_ID = "REQUEST_ID";
    public static final String OPERATOR = "OPERATOR";
    public static final String EXEC_STATUS = "EXEC_STATUS";
    public static final String RESPONSE_JSON = "RESPONSEJSON";
    public static final String RESPONSE_STORED = "RESPONSESTORED";
    public static final String RESPONSE_DIGEST = "RESPONSEDIGEST";
    public static final String ELAPSED_MS = "ELAPSEDMS";
    public static final String ERROR_CODE = "ERRORCODE";

    public static final String EXEC_RUNNING = "RUNNING";
    public static final String EXEC_DONE = "DONE";
    public static final String EXEC_FAILED = "FAILED";

    private McpBoFields() {
    }
}
