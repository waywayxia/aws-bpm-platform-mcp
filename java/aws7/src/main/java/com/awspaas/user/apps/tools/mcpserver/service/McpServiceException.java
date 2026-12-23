package com.awspaas.user.apps.tools.mcpserver.service;

public final class McpServiceException extends RuntimeException {

    private final String errorCode;

    public McpServiceException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public McpServiceException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String errorCode() {
        return errorCode;
    }
}
