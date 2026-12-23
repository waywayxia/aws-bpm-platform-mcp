package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.model.ModelChange;

import java.util.List;
import java.util.Objects;

/** Records bounded field-level diagnostics without dumping model properties into the response. */
final class ReadbackReport {
    private static final int MAX_ERRORS = 16;

    private final String modelType;
    private final List<String> errors;
    private int mismatchCount;

    ReadbackReport(String modelType, List<String> errors) {
        this.modelType = modelType;
        this.errors = errors;
    }

    void check(String path, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            mismatch(path);
        }
    }

    void compare(Object expected, Object actual) {
        for (ModelChange difference : new ModelDiffService().diff(expected, actual)) {
            mismatch(difference.path());
        }
    }

    void mismatch(String path) {
        if (++mismatchCount <= MAX_ERRORS) {
            String detail = path.length() <= 165 ? path : path.substring(0, 162) + "...";
            errors.add("READBACK_MISMATCH: " + modelType + " " + detail);
        }
    }

    boolean verified() {
        if (mismatchCount > MAX_ERRORS) {
            errors.add("READBACK_MISMATCH: " + modelType + " 另有 " + (mismatchCount - MAX_ERRORS) + " 处不一致");
        }
        return mismatchCount == 0;
    }
}
