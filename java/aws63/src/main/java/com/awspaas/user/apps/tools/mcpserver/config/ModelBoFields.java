package com.awspaas.user.apps.tools.mcpserver.config;

/**
 * {@code BO_EU_MCP_MODEL_PLAN} 的字段名与取值常量。
 *
 * <p>字段名必须与设计器中的物理字段名逐字一致，改动时只改这里。
 */
public final class ModelBoFields {

    public static final String PLAN_BO = "BO_EU_MCP_MODEL_PLAN";

    public static final String PLAN_ID = "PLANID";
    public static final String MODEL_TYPE = "MODELTYPE";
    public static final String MODEL_ID = "MODELID";
    public static final String MODEL_NAME = "MODELNAME";
    public static final String OPERATION = "OPERATION";
    public static final String BASE_VERSION = "BASEVERSION";
    public static final String BASE_CHECKSUM = "BASECHECKSUM";
    public static final String DESIRED_CHECKSUM = "DESIREDCHECKSUM";
    public static final String STATUS = "STATUS";
    public static final String MODE = "MODE";
    public static final String CONFIRM_TOKEN = "CONFIRMTOKEN";
    public static final String CONFIRMED_BY = "CONFIRMEDBY";
    public static final String CONFIRMED_AT = "CONFIRMEDAT";
    public static final String REQUIRES_CONFIRMATION = "REQUIRESCONFIRMATION";
    public static final String BASE_SNAPSHOT_REF = "BASESNAPSHOTREF";
    public static final String DESIRED_SNAPSHOT_REF = "DESIREDSNAPSHOTREF";
    public static final String CHANGES_JSON = "CHANGESJSON";
    public static final String IMPACT_JSON = "IMPACTJSON";
    public static final String WARNINGS = "WARNINGS";
    public static final String ERRORS = "ERRORS";
    public static final String CREATED_BY = "CREATEDBY";
    public static final String APPLIED_AT = "APPLIEDAT";
    public static final String VERIFIED_AT = "VERIFIEDAT";

    /** 建模对象类型。 */
    public static final String TYPE_BO = "BO";
    public static final String TYPE_FORM = "FORM";
    public static final String TYPE_PROCESS = "PROCESS";
    public static final String TYPE_DW = "DW";

    /** 计划操作。 */
    public static final String OP_CREATE = "CREATE";
    public static final String OP_UPDATE = "UPDATE";
    public static final String OP_DELETE = "DELETE";

    /**
     * 计划状态。
     *
     * <p>当前会走到 {@link #STATUS_PLANNED}、{@link #STATUS_VALIDATED}、
     * {@link #STATUS_APPLIED}、{@link #STATUS_PARTIAL}、{@link #STATUS_STALE_BASELINE}
     * 和 {@link #STATUS_FAILED}。{@code PUBLISHED} 尚未实现，字段先按协议铺满。
     */
    public static final String STATUS_PLANNED = "PLANNED";
    public static final String STATUS_VALIDATED = "VALIDATED";
    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_PARTIAL = "PARTIAL";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_STALE_BASELINE = "STALE_BASELINE";

    /** 保存模式。 */
    public static final String MODE_DRAFT = "DRAFT";
    public static final String MODE_PUBLISH = "PUBLISH";

    private ModelBoFields() {
    }
}
