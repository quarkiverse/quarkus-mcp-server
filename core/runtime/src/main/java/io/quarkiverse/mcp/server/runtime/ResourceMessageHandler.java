package io.quarkiverse.mcp.server.runtime;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.CacheControl;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.ResourceManager.ResourceInfo;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.ResourceTemplateManager.ResourceTemplateInfo;
import io.quarkiverse.mcp.server.runtime.FeatureManagerBase.FeatureExecutionContext;
import io.quarkiverse.mcp.server.runtime.config.McpServerRuntimeConfig;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

class ResourceMessageHandler extends MessageHandler {

    private static final Logger LOG = Logger.getLogger(ResourceMessageHandler.class);

    private final ResourceManagerImpl manager;

    private final McpServersRuntimeConfig config;

    ResourceMessageHandler(ResourceManagerImpl manager, McpServersRuntimeConfig config) {
        this.manager = Objects.requireNonNull(manager);
        this.config = config;
    }

    Future<Void> resourcesSubscribe(JsonObject message, McpRequest mcpRequest) {
        Object id = Messages.getId(message);
        JsonObject params = Messages.getParams(message);
        String resourceUri = params.getString("uri");
        if (resourceUri == null) {
            return mcpRequest.sender().sendError(id, JsonRpcErrorCodes.INVALID_PARAMS, "Resource URI not defined");
        }
        LOG.debugf("Subscribe to resource %s [id: %s]", resourceUri, id);
        try {
            manager.subscribe(resourceUri, mcpRequest, message);
        } catch (McpException e) {
            return mcpRequest.sender().sendError(id, e.getJsonRpcErrorCode(), e.getMessage(), e.getData());
        }
        // Send empty result
        return mcpRequest.sender().sendEmptyResult(id);
    }

    Future<Void> resourcesUnsubscribe(JsonObject message, McpRequest mcpRequest) {
        Object id = Messages.getId(message);
        JsonObject params = Messages.getParams(message);
        String resourceUri = params.getString("uri");
        if (resourceUri == null) {
            return mcpRequest.sender().sendError(id, JsonRpcErrorCodes.INVALID_PARAMS, "Resource URI not defined");
        }
        LOG.debugf("Unsubscribe to resource %s [id: %s]", resourceUri, id);
        try {
            manager.unsubscribe(resourceUri, mcpRequest, message);
        } catch (McpException e) {
            return mcpRequest.sender().sendError(id, e.getJsonRpcErrorCode(), e.getMessage(), e.getData());
        }
        // Send empty result
        return mcpRequest.sender().sendEmptyResult(id);
    }

    Future<Void> resourcesList(JsonObject message, McpRequest mcpRequest, JsonObject responseMeta) {
        Object id = Messages.getId(message);
        Cursor cursor = Messages.getCursor(message, mcpRequest.sender());
        if (cursor == null) {
            return Future.succeededFuture();
        }

        LOG.debugf("List resources [id: %s, cursor: %s]", id, cursor);

        McpServerRuntimeConfig serverConfig = config.servers().get(mcpRequest.serverName());
        if (serverConfig == null) {
            throw new IllegalStateException("Server config not found: " + mcpRequest.serverName());
        }
        int pageSize = serverConfig.resources().pageSize();

        JsonArray resources = new JsonArray();
        JsonObject result = new JsonObject().put("resources", resources);
        Page<ResourceInfo> page = manager.fetchPage(mcpRequest, cursor, pageSize, message);
        for (ResourceInfo info : page) {
            resources.add(info.asJson());
        }
        if (page.hasNextCursor()) {
            ResourceInfo last = page.lastInfo();
            result.put("nextCursor", Cursor.encode(last.createdAt(), cursor.snapshotTimestamp()));
        }
        putCacheControl(result, serverConfig.resources().ttlMs(), serverConfig.resources().cacheScope(),
                mcpRequest.protocolVersion().isStateless());
        return mcpRequest.sender().sendResult(id, result, responseMeta);
    }

    Future<Void> resourcesRead(JsonObject message, McpRequest mcpRequest, JsonObject responseMeta) {
        Object id = Messages.getId(message);
        JsonObject params = Messages.getParams(message);
        if (params == null) {
            return mcpRequest.sender()
                    .sendError(id, JsonRpcErrorCodes.INVALID_REQUEST, "Missing required params");
        }
        String resourceUri = params.getString("uri");
        if (resourceUri == null) {
            return mcpRequest.sender().sendError(id, JsonRpcErrorCodes.INVALID_PARAMS, "Resource URI not defined");
        }
        LOG.debugf("Read resource %s [id: %s]", resourceUri, id);
        ArgumentProviders argProviders = new ArgumentProviders(message, Map.of(), mcpRequest.connection(), id, resourceUri,
                mcpRequest.sender(), Messages.getProgressToken(message), manager.serverRequests,
                mcpRequest.serverName(),
                manager.cancellationRequests, manager.mcpTracing);
        try {
            Future<ResourceResponse> fu = manager.execute(resourceUri,
                    new FeatureExecutionContext(message, mcpRequest, argProviders));
            return fu.compose(resourceResponse -> {
                if (resourceResponse == null) {
                    return mcpRequest.sender().sendError(id,
                            mcpRequest.protocolVersion().isStateless() ? JsonRpcErrorCodes.INVALID_PARAMS
                                    : JsonRpcErrorCodes.RESOURCE_NOT_FOUND,
                            "Resource not found: " + resourceUri,
                            new JsonObject().put("uri", resourceUri));
                } else {
                    // The cacheControl record property is ignored; the cache control hints are emitted
                    // as flat top-level ttlMs/cacheScope fields
                    JsonObject result = JsonObject.mapFrom(resourceResponse);
                    Optional<CacheControl> cacheControl = resolveResourceReadCacheControl(resourceResponse, resourceUri,
                            mcpRequest.serverName());
                    putCacheControl(result, cacheControl.map(CacheControl::ttlMs).orElse(-1L),
                            cacheControl.map(CacheControl::cacheScope), mcpRequest.protocolVersion().isStateless());
                    return mcpRequest.sender().sendResult(id, result, responseMeta);
                }
            },
                    cause -> handleFailure(id, mcpRequest.sender(), mcpRequest, cause, LOG,
                            "Unable to read resource %s", resourceUri, responseMeta));
        } catch (McpException e) {
            return mcpRequest.sender().sendError(id, e.getJsonRpcErrorCode(), e.getMessage(), e.getData());
        }
    }

    // Precedence: ResourceResponse cache control > resource/template cache control > none
    private Optional<CacheControl> resolveResourceReadCacheControl(ResourceResponse response, String resourceUri,
            String serverName) {
        if (response.cacheControl() != null) {
            return Optional.of(response.cacheControl());
        }
        ResourceInfo info = manager.getResource(resourceUri, serverName);
        if (info != null) {
            return info.cacheControl();
        }
        ResourceTemplateInfo templateInfo = manager.resourceTemplateManager.findMatching(resourceUri, serverName);
        if (templateInfo != null) {
            return templateInfo.cacheControl();
        }
        return Optional.empty();
    }

}
