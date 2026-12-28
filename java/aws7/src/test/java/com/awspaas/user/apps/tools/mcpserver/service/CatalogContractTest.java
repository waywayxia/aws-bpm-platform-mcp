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
        JSONObject catalog = new JSONObject(true);
        for (McpConfigSeeder.ToolSeed seed : McpConfigSeeder.seeds()) {
            String name = seed.toolName();
            JSONObject spec = expected.getJSONObject(name);
            assertNotNull(spec, name);
            assertEquals(spec.getString("action"), seed.actionCode(), name);
            assertEquals(spec.getBooleanValue("readOnly"), seed.readOnly(), name);
            Object required = JSON.parseObject(seed.inputSchema()).getJSONArray("required");
            assertEquals(spec.getJSONArray("required"), required == null ? Collections.emptyList() : required, name);
            JSONObject tool = new JSONObject(true);
            tool.put("inputSchema", JSON.parseObject(seed.inputSchema()));
            if (seed.outputSchema() != null && !seed.outputSchema().trim().isEmpty()) {
                tool.put("outputSchema", JSON.parseObject(seed.outputSchema()));
            }
            JSONObject hints = new JSONObject(true);
            hints.put("readOnlyHint", seed.readOnly());
            hints.put("destructiveHint", seed.destructive());
            hints.put("idempotentHint", seed.idempotent());
            hints.put("openWorldHint", seed.openWorld());
            tool.put("annotations", hints);
            catalog.put(name, tool);
            expected.remove(name);
        }
        assertTrue(expected.isEmpty(), expected.keySet().toString());
        String expanded = JSON.toJSONString(catalog,
                com.alibaba.fastjson.serializer.SerializerFeature.DisableCircularReferenceDetect);
        Files.write(Paths.get("build/tool-schemas.json"), expanded.getBytes("UTF-8"));
        JSONObject schemas = JSON.parseObject(new String(Files.readAllBytes(
                Paths.get(System.getProperty("schemas"))), "UTF-8"));
        assertEquals(schemas.keySet(), catalog.keySet());
        for (String name : schemas.keySet()) {
            assertEquals(schemas.get(name), catalog.get(name), name);
        }
    }
}
