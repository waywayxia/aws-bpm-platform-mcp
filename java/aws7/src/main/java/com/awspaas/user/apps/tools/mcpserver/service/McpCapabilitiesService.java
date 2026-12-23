package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot;
import com.awspaas.user.apps.tools.mcpserver.repository.McpCapabilityRepository;
import com.awspaas.user.apps.tools.mcpserver.security.McpAuthorizationService;

import java.util.LinkedHashMap;
import java.util.Map;

public final class McpCapabilitiesService {

    private final McpCapabilityRepository repository;
    private final McpReleaseValidator releaseValidator;
    private final McpAuthorizationService authorization;

    public McpCapabilitiesService(
            McpCapabilityRepository repository,
            McpReleaseValidator releaseValidator,
            McpAuthorizationService authorization) {
        this.repository = repository;
        this.releaseValidator = releaseValidator;
        this.authorization = authorization;
    }

    public Map<String, Object> getCapabilities(UserContext user) {
        authorization.requireAuthenticated(user);
        McpCapabilitySnapshot snapshot = repository.loadPublishedSnapshot();
        ToolSync.checkOnce(snapshot, repository);
        releaseValidator.validate(snapshot);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("version", snapshot.version());
        data.put("capabilities", snapshot.capabilities().stream()
                .map(item -> item.toWireValue())
                .toList());
        return data;
    }
}
