package com.awspaas.user.apps.tools.mcpserver.handler;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class GrantStartPermission63Test {
    @Test void multipleGroupsUseSpaces() {
        assertEquals("one two",GrantStartPermissionHandler.securityList(Arrays.asList("one","two","one")));
        assertThrows(RuntimeException.class,()->GrantStartPermissionHandler.securityList(Arrays.asList("one,two")));
    }
}
