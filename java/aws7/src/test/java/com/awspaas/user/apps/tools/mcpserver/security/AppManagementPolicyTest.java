package com.awspaas.user.apps.tools.mcpserver.security;

import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AppManagementPolicyTest {
    private final String id="com.awspaas.user.apps.probe";
    private final AppManagementPolicy policy=new AppManagementPolicy("fixture", "app.get, app.restart", id);

    @Test void doesNotGrantAdministrator() {
        assertEquals("FORBIDDEN", assertThrows(McpServiceException.class,
                () -> policy.check("fixture", "app.get", id, false)).errorCode());
        assertDoesNotThrow(() -> policy.check("ordinary", "task.complete", null, false));
    }
    @Test void exactTargetsAndOperationsOnly() {
        policy.check("fixture", "app.restart", id, true);
        assertThrows(McpServiceException.class, () -> policy.check("FIXTURE", "task.complete", null, true));
        assertThrows(McpServiceException.class, () -> policy.check("fixture", "app.get", id+"2", true));
        assertThrows(McpServiceException.class, () -> policy.check("fixture", "app.install", id, true));
        assertThrows(McpServiceException.class, () -> policy.check("fixture", "app.get", null, true));
    }
    @Test void missingOrWildcardScopeCannotGrantAccess() {
        for (var p : new AppManagementPolicy[]{new AppManagementPolicy("fixture",null,id),
                new AppManagementPolicy("fixture","*",id),new AppManagementPolicy("fixture","app.get","*"),
                new AppManagementPolicy(null,"app.get",id)}) {
            assertThrows(McpServiceException.class, () -> p.check("fixture","app.get",id,true));
        }
        new AppManagementPolicy(null,null,null).check("other", "app.get", id, true);
    }
}
