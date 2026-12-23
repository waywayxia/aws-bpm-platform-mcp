package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.util.BOUtil;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalDictionary7Test {
    @Test void localTableTargets(){
        assertTrue(BOUtil.isLocal("_local"));
        assertTrue(BOUtil.isLocal(""));
        assertFalse(BOUtil.isLocal("remote_sample"));
    }
}
