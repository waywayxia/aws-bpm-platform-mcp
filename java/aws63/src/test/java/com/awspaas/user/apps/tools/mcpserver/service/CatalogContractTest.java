package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogContractTest {
    @Test void skillMatchesSeeds() throws Exception {
        JSONObject expected = JSON.parseObject(new String(Files.readAllBytes(
                Paths.get(System.getProperty("catalog"))), "UTF-8"));
        for (McpConfigSeeder.ToolSeed seed : McpConfigSeeder.seeds()) {
            String name = seed.toolName();
            JSONObject spec = expected.getJSONObject(name);
            assertNotNull(spec, name);
            assertEquals(spec.getString("action"), seed.actionCode(), name);
            assertEquals(spec.getBooleanValue("readOnly"), seed.readOnly(), name);
            Object required = JSON.parseObject(seed.inputSchema()).getJSONArray("required");
            assertEquals(spec.getJSONArray("required"), required == null ? Collections.emptyList() : required, name);
            expected.remove(name);
        }
        assertTrue(expected.isEmpty(), expected.keySet().toString());
    }
}
