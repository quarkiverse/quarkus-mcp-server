package io.quarkiverse.mcp.server.http.runtime;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import io.quarkiverse.mcp.server.Icon;
import io.quarkiverse.mcp.server.Implementation;
import io.quarkiverse.mcp.server.McpServer;
import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;

/**
 * Serves an MCP Server Card (SEP-2127) for one server.
 * <p>
 * The card is static except for the URL of the remote endpoint, which is derived from the request.
 *
 * @see <a href="https://github.com/modelcontextprotocol/experimental-ext-server-card">MCP Server Cards</a>
 */
class ServerCardHandler implements Handler<RoutingContext> {

    static final String MEDIA_TYPE = "application/mcp-server-card+json";
    static final String SCHEMA = "https://static.modelcontextprotocol.io/schemas/v1/server-card.schema.json";

    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9.-]+/[a-zA-Z0-9._-]+$");

    private final String mcpPath;
    private final JsonObject card;
    private final List<String> supportedProtocolVersions;

    ServerCardHandler(String mcpPath, JsonObject card, List<String> supportedProtocolVersions) {
        this.mcpPath = mcpPath;
        this.card = card;
        this.supportedProtocolVersions = supportedProtocolVersions;
    }

    /**
     * Builds the static part of the card and checks the constraints of the Server Card schema.
     *
     * @throws IllegalStateException if the card would not be valid
     */
    static JsonObject buildCard(String serverName, Implementation impl, String configuredName) {
        String name = configuredName != null ? configuredName : impl.name();
        String nameKey = configKey(serverName, "http.server-card.name");
        if (name.length() < 3 || name.length() > 200 || !NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalStateException(
                    "Invalid MCP Server Card name [%s]: it must be in reverse-DNS format with exactly one forward slash, e.g. com.example/weather; set %s"
                            .formatted(name, nameKey));
        }
        if (impl.version().length() > 255) {
            throw new IllegalStateException("Invalid MCP Server Card version: it must not be longer than 255 characters");
        }
        String descriptionKey = configKey(serverName, "server-info.description");
        if (impl.description() == null || impl.description().isBlank()) {
            throw new IllegalStateException(
                    "The MCP Server Card requires a description; set %s".formatted(descriptionKey));
        }
        if (impl.description().length() > 100) {
            throw new IllegalStateException(
                    "The MCP Server Card description must not be longer than 100 characters; check %s"
                            .formatted(descriptionKey));
        }
        if (impl.title() != null && (impl.title().isEmpty() || impl.title().length() > 100)) {
            throw new IllegalStateException(
                    "The MCP Server Card title must be 1 to 100 characters long; check %s"
                            .formatted(configKey(serverName, "server-info.title")));
        }

        JsonObject card = new JsonObject()
                .put("$schema", SCHEMA)
                .put("name", name)
                .put("version", impl.version())
                .put("description", impl.description());
        if (impl.title() != null) {
            card.put("title", impl.title());
        }
        if (impl.websiteUrl() != null) {
            card.put("websiteUrl", impl.websiteUrl());
        }
        if (!impl.icons().isEmpty()) {
            JsonArray icons = new JsonArray();
            for (Icon icon : impl.icons()) {
                JsonObject i = new JsonObject().put("src", icon.src());
                if (icon.mimeType() != null) {
                    i.put("mimeType", icon.mimeType());
                }
                if (icon.sizes() != null && !icon.sizes().isEmpty()) {
                    i.put("sizes", icon.sizes());
                }
                if (icon.theme() != null) {
                    i.put("theme", icon.theme().toString().toLowerCase(Locale.ROOT));
                }
                icons.add(i);
            }
            card.put("icons", icons);
        }
        return card;
    }

    private static String configKey(String serverName, String key) {
        return McpServer.DEFAULT.equals(serverName) ? "quarkus.mcp.server." + key
                : "quarkus.mcp.server." + serverName + "." + key;
    }

    @Override
    public void handle(RoutingContext ctx) {
        HttpServerRequest request = ctx.request();
        HttpMethod method = request.method();
        // Server Cards are public, read-only metadata
        ctx.response()
                .putHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*")
                .putHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "GET")
                .putHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, "Content-Type, If-None-Match")
                .putHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, "ETag");
        if (HttpMethod.OPTIONS.equals(method)) {
            ctx.response().setStatusCode(204).end();
            return;
        }
        if (!HttpMethod.GET.equals(method) && !HttpMethod.HEAD.equals(method)) {
            ctx.response().putHeader(HttpHeaders.ALLOW, "GET, HEAD, OPTIONS").setStatusCode(405).end();
            return;
        }

        JsonObject remote = new JsonObject()
                .put("type", "streamable-http")
                .put("url", request.scheme() + "://" + request.authority() + mcpPath)
                .put("supportedProtocolVersions", supportedProtocolVersions);
        Buffer body = card.copy().put("remotes", new JsonArray().add(remote)).toBuffer();
        String etag = etag(body);

        ctx.response()
                .putHeader(HttpHeaders.CACHE_CONTROL, "public, max-age=3600")
                .putHeader(HttpHeaders.ETAG, etag);
        if (matches(request.getHeader(HttpHeaders.IF_NONE_MATCH), etag)) {
            ctx.response().setStatusCode(304).end();
            return;
        }
        ctx.response().putHeader(HttpHeaders.CONTENT_TYPE, MEDIA_TYPE);
        if (HttpMethod.HEAD.equals(method)) {
            ctx.response().putHeader(HttpHeaders.CONTENT_LENGTH, String.valueOf(body.length())).end();
        } else {
            ctx.response().end(body);
        }
    }

    static String etag(Buffer body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(body.getBytes());
            return "\"" + HexFormat.of().formatHex(digest, 0, 16) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean matches(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null) {
            return false;
        }
        for (String value : ifNoneMatch.split(",")) {
            String tag = value.trim();
            if (tag.equals("*")) {
                return true;
            }
            if (tag.startsWith("W/")) {
                tag = tag.substring(2);
            }
            if (tag.equals(etag)) {
                return true;
            }
        }
        return false;
    }

}
