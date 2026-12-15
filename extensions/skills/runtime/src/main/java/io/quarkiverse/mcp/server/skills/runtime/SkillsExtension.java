package io.quarkiverse.mcp.server.skills.runtime;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.inject.Singleton;

import io.quarkiverse.mcp.server.ClientCapability;
import io.quarkiverse.mcp.server.InitialRequest;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.McpExtension;
import io.quarkiverse.mcp.server.McpExtensionMethod;
import io.quarkiverse.mcp.server.McpExtensionSetting;
import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.MetaField;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.SkillInfo;
import io.quarkiverse.mcp.server.skills.SkillManager.SkillResourceInfo;
import io.quarkiverse.mcp.server.skills.runtime.SkillImpl.DirectoryEntry;
import io.quarkiverse.mcp.server.skills.runtime.SkillUris.ParsedDirectoryUri;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsServerRuntimeConfig;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsServersRuntimeConfig;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * The {@code io.modelcontextprotocol/skills} extension: advertises the capability and handles the {@code skills/list},
 * {@code skills/get} and {@code resources/directory/read} methods.
 * <p>
 * Skill files are served through the {@code resources/read} method of the base Resources primitive; each file of every
 * skill is registered as a programmatic resource by {@link SkillManagerImpl}.
 */
@Singleton
@McpServer(McpServer.ALL)
@McpExtension(id = SkillManager.EXTENSION_ID)
@McpExtensionSetting(name = "directoryRead", type = MetaField.Type.BOOLEAN, value = "true")
public class SkillsExtension {

    private final SkillManagerImpl manager;
    private final McpSkillsServersRuntimeConfig config;

    SkillsExtension(SkillManagerImpl manager, McpSkillsServersRuntimeConfig config) {
        this.manager = manager;
        this.config = config;
    }

    // The methods of this class are blocking, i.e. they are executed on a worker thread and not on the event loop: the
    // digest of a file that is not cached yet is computed by skills/list

    @McpExtensionMethod("skills/list")
    public JsonObject list(Optional<String> cursor, McpConnection connection) {
        checkCapability(connection);
        McpSkillsServerRuntimeConfig.Skills skillsConfig = skillsConfig(connection.serverName());
        List<SkillInfo> skills = manager.listSkills(connection.serverName());
        int start = cursor.isPresent() ? SkillsCursor.decode(cursor.get()) : 0;
        // The list may have changed since the previous page; a stale index is clamped
        start = Math.min(start, skills.size());
        int pageSize = skillsConfig.pageSize();
        int end = pageSize > 0 ? Math.min(start + pageSize, skills.size()) : skills.size();

        JsonArray skillsArray = new JsonArray();
        for (SkillInfo skill : skills.subList(start, end)) {
            skillsArray.add(skillJson(skill));
        }
        JsonObject result = new JsonObject().put("skills", skillsArray);
        if (end < skills.size()) {
            result.put("nextCursor", SkillsCursor.encode(end));
        }
        return putCacheControl(result, skillsConfig);
    }

    @McpExtensionMethod("skills/get")
    public JsonObject get(String uri, McpConnection connection) {
        checkCapability(connection);
        McpSkillsServerRuntimeConfig.Skills skillsConfig = skillsConfig(connection.serverName());
        SkillInfo skill = manager.getSkill(uri, connection.serverName());
        if (skill == null) {
            throw notFound(uri);
        }
        JsonObject result = new JsonObject().put("skill", skillJson(skill));
        return putCacheControl(result, skillsConfig);
    }

    @McpExtensionMethod("resources/directory/read")
    public JsonObject directoryRead(String uri, Optional<String> cursor, McpConnection connection) {
        checkCapability(connection);
        McpSkillsServerRuntimeConfig.Skills skillsConfig = skillsConfig(connection.serverName());
        List<DirectoryEntry> children = directoryEntries(uri, connection.serverName());
        int start = cursor.isPresent() ? SkillsCursor.decode(cursor.get()) : 0;
        start = Math.min(start, children.size());
        int pageSize = skillsConfig.pageSize();
        int end = pageSize > 0 ? Math.min(start + pageSize, children.size()) : children.size();

        JsonArray resources = new JsonArray();
        for (DirectoryEntry child : children.subList(start, end)) {
            resources.add(new JsonObject()
                    .put("uri", child.uri())
                    .put("name", child.name())
                    .put("mimeType", child.mimeType()));
        }
        JsonObject result = new JsonObject().put("resources", resources);
        if (end < children.size()) {
            result.put("nextCursor", SkillsCursor.encode(end));
        }
        return putCacheControl(result, skillsConfig);
    }

    private List<DirectoryEntry> directoryEntries(String uri, String serverName) {
        ParsedDirectoryUri parsed = SkillUris.parseDirectoryUri(uri);
        if (parsed != null) {
            SkillImpl skill = manager.findSkill(parsed.skillName(), serverName);
            if (skill != null) {
                List<DirectoryEntry> children = skill.listDirectory(parsed.directory());
                if (children != null) {
                    return children;
                }
            }
        }
        throw new McpException("Invalid directory URI: " + uri, JsonRpcErrorCodes.INVALID_PARAMS);
    }

    private static JsonObject skillJson(SkillInfo skill) {
        JsonObject json = new JsonObject()
                .put("uri", skill.uri())
                .put("frontmatter", JsonObject.mapFrom(skill.frontmatter()));
        if (skill.dynamicResources()) {
            json.put("resources", "dynamic");
        } else {
            JsonArray resources = new JsonArray();
            for (SkillResourceInfo resource : skill.resources()) {
                resources.add(new JsonObject()
                        .put("uri", resource.uri())
                        .put("digest", resource.digest())
                        .put("size", resource.size()));
            }
            json.put("resources", resources);
        }
        return json;
    }

    private static JsonObject putCacheControl(JsonObject result, McpSkillsServerRuntimeConfig.Skills skillsConfig) {
        // Both fields are required by the Skills extension; resultType:"complete" is injected by the sender
        return result.put("ttlMs", skillsConfig.ttlMs()).put("cacheScope", skillsConfig.cacheScope().getName());
    }

    private static McpException notFound(String uri) {
        return new McpException("Skill not found: " + uri, JsonRpcErrorCodes.INVALID_PARAMS);
    }

    private McpSkillsServerRuntimeConfig.Skills skillsConfig(String serverName) {
        McpSkillsServerRuntimeConfig serverConfig = config.servers().get(serverName);
        if (serverConfig == null) {
            throw new IllegalStateException("Server config not found: " + serverName);
        }
        return serverConfig.skills();
    }

    private static void checkCapability(McpConnection connection) {
        InitialRequest initialRequest = connection.initialRequest();
        if (initialRequest == null) {
            throw missingCapability();
        }
        // The extensions declared by the client are the properties of the "extensions" capability, keyed by id
        ClientCapability extensions = initialRequest.getCapability("extensions");
        if (extensions == null || !extensions.properties().containsKey(SkillManager.EXTENSION_ID)) {
            throw missingCapability();
        }
    }

    /**
     * @return the {@code -32021} (Missing Required Client Capability) error
     */
    private static McpException missingCapability() {
        return new McpException("Missing required client capability: " + SkillManager.EXTENSION_ID,
                JsonRpcErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY,
                Map.of("requiredCapabilities", Map.of("extensions", Map.of(SkillManager.EXTENSION_ID, Map.of()))));
    }

}
