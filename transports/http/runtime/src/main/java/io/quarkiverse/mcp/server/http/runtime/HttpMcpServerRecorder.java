package io.quarkiverse.mcp.server.http.runtime;

import static io.quarkiverse.mcp.server.http.runtime.StreamableHttpMcpMessageHandler.MCP_PROTOCOL_VERSION_HEADER;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.http.runtime.config.McpHttpServersBuildTimeConfig;
import io.quarkiverse.mcp.server.http.runtime.config.McpHttpServersRuntimeConfig;
import io.quarkiverse.mcp.server.runtime.ConnectionManager;
import io.quarkiverse.mcp.server.runtime.FeatureKey;
import io.quarkiverse.mcp.server.runtime.SupportedProtocolVersions;
import io.quarkiverse.mcp.server.runtime.TrafficListeners;
import io.quarkiverse.mcp.server.runtime.config.McpServerRuntimeConfig;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ArcContainer;
import io.quarkus.arc.SyntheticCreationalContext;
import io.quarkus.runtime.RuntimeValue;
import io.quarkus.runtime.annotations.Recorder;
import io.quarkus.security.AuthenticationException;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import io.smallrye.config.SmallRyeConfig;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.impl.ConnectionBase;
import io.vertx.ext.web.Route;
import io.vertx.ext.web.RoutingContext;

@Recorder
public class HttpMcpServerRecorder {

    private static final Logger LOG = Logger.getLogger(HttpMcpServerRecorder.class);

    static final String CONTEXT_KEY = "mcp.http.server-name";

    private final RuntimeValue<McpServersRuntimeConfig> mcpRuntimeConfig;

    private final RuntimeValue<McpHttpServersRuntimeConfig> httpRuntimeConfig;

    private final McpHttpServersBuildTimeConfig httpBuildConfig;

    public HttpMcpServerRecorder(RuntimeValue<McpServersRuntimeConfig> mcpRuntimeConfig,
            RuntimeValue<McpHttpServersRuntimeConfig> httpRuntimeConfig, McpHttpServersBuildTimeConfig httpBuildConfig) {
        this.mcpRuntimeConfig = mcpRuntimeConfig;
        this.httpRuntimeConfig = httpRuntimeConfig;
        this.httpBuildConfig = httpBuildConfig;
    }

    public Handler<RoutingContext> createMcpEndpointHandler(String serverName) {
        ArcContainer container = Arc.container();
        ConnectionManager connectionManager = container.instance(ConnectionManager.class).get();
        StreamableHttpMcpMessageHandler handler = container.instance(StreamableHttpMcpMessageHandler.class).get();
        SupportedProtocolVersions versions = SupportedProtocolVersions
                .from(mcpRuntimeConfig.getValue().servers().get(serverName));
        boolean stateful = versions.supportsStateful();

        // Enable DNS rebinding protection for localhost servers
        SmallRyeConfig config = ConfigProvider.getConfig().unwrap(SmallRyeConfig.class);
        boolean checkOrigin = httpRuntimeConfig.getValue().servers().get(serverName).http().dnsRebindingCheckEnabled()
                && config.getOptionalValue("quarkus.http.host", String.class)
                        .map(LOCAL_HOSTNAMES::contains)
                        .orElse(true);

        return new Handler<RoutingContext>() {

            @Override
            public void handle(RoutingContext ctx) {
                HttpServerRequest request = ctx.request();
                if (checkOrigin) {
                    // Note that builtin CORS filter does not reject requests for same-origin
                    String origin = request.getHeader(HttpHeaders.ORIGIN);
                    if (origin != null && !isLocalhost(origin)) {
                        LOG.debugf("Non-localhost origin rejected: %s", origin);
                        HttpServerResponse response = ctx.response();
                        response.setStatusCode(403);
                        response.setStatusMessage("Invalid origin");
                        response.end();
                        return;
                    }
                }
                ctx.put(CONTEXT_KEY, serverName);
                HttpMethod method = request.method();
                if (!stateful && !HttpMethod.POST.equals(method)) {
                    ctx.response().putHeader(HttpHeaders.ALLOW, "POST").setStatusCode(405).end();
                    return;
                }
                if (HttpMethod.GET.equals(method) || HttpMethod.DELETE.equals(method)) {
                    // Session operations use the same headerless fallback as subsequent POST requests.
                    String version = request.getHeader(MCP_PROTOCOL_VERSION_HEADER);
                    if (!versions.supports(version != null ? version : McpProtocolVersion.DEFAULT_ASSUMED.version())) {
                        ctx.fail(400);
                        return;
                    }
                }
                if (HttpMethod.GET.equals(method)) {
                    handler.openSseStream(ctx, connectionManager, serverName);
                } else if (HttpMethod.POST.equals(method)) {
                    handler.handle(ctx);
                } else if (HttpMethod.DELETE.equals(method)) {
                    handler.terminateSession(ctx);
                } else {
                    LOG.debugf("Invalid HTTP method %s [server: %s]", method, serverName);
                    ctx.response().putHeader(HttpHeaders.ALLOW, "GET, POST, DELETE");
                    ctx.fail(405);
                }
            }
        };
    }

    public Handler<RoutingContext> createServerCardHandler(String serverName, String mcpPath) {
        StreamableHttpMcpMessageHandler handler = Arc.container().instance(StreamableHttpMcpMessageHandler.class).get();
        String name = httpRuntimeConfig.getValue().servers().get(serverName).http().serverCard().name().orElse(null);
        // Fail fast if the card would not be valid
        JsonObject card = ServerCardHandler.buildCard(serverName, handler.serverImplementation(serverName), name);
        return new ServerCardHandler(mcpPath, card, handler.supportedProtocolVersions(serverName));
    }

    public Handler<RoutingContext> createAuthFailureHandler() {
        return new Handler<RoutingContext>() {
            @Override
            public void handle(RoutingContext ctx) {
                Throwable failure = ctx.failure();
                if (failure instanceof AuthenticationException
                        || failure instanceof UnauthorizedException
                        || failure instanceof ForbiddenException) {
                    ctx.response().setStatusCode(failure instanceof ForbiddenException ? 403 : 401);
                    if (!ctx.request().isEnded()) {
                        ctx.request().resume();
                    }
                    ctx.request().body().onComplete(ar -> {
                        Object id = null;
                        if (ar.succeeded() && ar.result() != null && ar.result().length() > 0) {
                            try {
                                id = new JsonObject(ar.result()).getValue("id");
                            } catch (Exception e) {
                                LOG.debugf(e, "Unable to parse request body");
                            }
                        }
                        JsonObject error = new JsonObject()
                                .put("jsonrpc", "2.0")
                                .put("id", id)
                                .put("error", new JsonObject()
                                        .put("code", JsonRpcErrorCodes.SECURITY_ERROR)
                                        .put("message", failure.toString()));
                        ctx.response().putHeader(HttpHeaders.CONTENT_TYPE, "application/json").end(error.toBuffer());
                    });
                } else {
                    ctx.next();
                }
            }
        };
    }

    public Handler<RoutingContext> createSseEndpointHandler(String mcpPath, String serverName) {

        McpServerRuntimeConfig serverConfig = mcpRuntimeConfig.getValue().servers().get(serverName);
        if (!SupportedProtocolVersions.from(serverConfig).supportsStateful()) {
            return ctx -> ctx.response().setStatusCode(404).end();
        }

        ArcContainer container = Arc.container();
        ConnectionManager connectionManager = container.instance(ConnectionManager.class).get();
        TrafficListeners trafficListeners = container.instance(TrafficListeners.class).get();

        return new Handler<RoutingContext>() {

            @Override
            public void handle(RoutingContext ctx) {
                // The client may attempt to POST an initialize request to the SSE endpoint
                // to test whether the Streamable transport is supported
                // (for the case when the server combines the legacy SSE endpoint and the new MCP streamable endpoint)
                // This is not our case but we should still return 405
                if (HttpMethod.POST.equals(ctx.request().method())) {
                    ctx.fail(405);
                    return;
                }

                ctx.put(CONTEXT_KEY, serverName);
                HttpServerResponse response = ctx.response();
                response.setChunked(true);
                response.headers().add(HttpHeaders.CONTENT_TYPE, "text/event-stream");

                String id = ConnectionManager.connectionId();
                LOG.debugf("SSE connection initialized [%s]", id);

                SseMcpConnection connection = new SseMcpConnection(id, serverConfig, serverName, trafficListeners, response);
                connectionManager.add(connection);

                setCloseHandler(ctx.request(), id, connectionManager);

                // By default /mcp/messages/{generatedId}
                StringBuilder endpointPath = new StringBuilder(mcpPath);
                if (!mcpPath.endsWith("/")) {
                    endpointPath.append("/");
                }
                endpointPath.append("messages/").append(id);
                if (httpBuildConfig.servers().get(serverName).http().messageEndpoint().includeQueryParams()) {
                    // Do not use HttpServerRequest#params() as it also contains path params
                    MultiMap queryParams = ctx.queryParams();
                    if (!queryParams.isEmpty()) {
                        endpointPath.append("?");
                        for (Iterator<Entry<String, String>> it = queryParams.iterator(); it.hasNext();) {
                            var e = it.next();
                            endpointPath
                                    .append(e.getKey())
                                    .append("=")
                                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
                            if (it.hasNext()) {
                                endpointPath.append("&");
                            }
                        }
                    }
                }

                String endpoint = endpointPath.toString();
                LOG.debugf("POST endpoint path: %s", endpoint);
                connection.sendEvent("endpoint", endpoint);
            }
        };
    }

    static void setCloseHandler(HttpServerRequest request, String connectionId, ConnectionManager connectionManager) {
        setCloseHandler(request, () -> {
            if (connectionManager.remove(connectionId)) {
                LOG.debugf("Connection %s closed", connectionId);
            }
        }, "client should close the connection [%s] explicitly".formatted(connectionId));
    }

    /**
     * Sets a close handler on the underlying HTTP connection by chaining it after the existing close handler set by
     * Quarkus HTTP. This is necessary because {@link HttpConnection#closeHandler(Handler)} replaces the previous handler,
     * and Quarkus sets its own handler internally. This method uses {@link VarHandle} to read the current handler from
     * {@link ConnectionBase} and wrap it, ensuring both the original and the new {@code closeAction} run when the connection
     * closes.
     *
     * @param request the HTTP server request whose connection should be monitored
     * @param closeAction the action to run when the connection closes
     * @param errorMessage a message logged if the close handler cannot be set
     */
    static void setCloseHandler(HttpServerRequest request, Runnable closeAction, String errorMessage) {
        HttpConnection connection = request.connection();
        if (connection instanceof ConnectionBase base) {
            try {
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(ConnectionBase.class, MethodHandles.lookup());
                VarHandle varHandle = lookup.findVarHandle(ConnectionBase.class, "closeHandler", Handler.class);
                Handler<Void> closeHandler = (Handler<Void>) varHandle.get(base);
                base.closeHandler(new Handler<Void>() {
                    @Override
                    public void handle(Void event) {
                        if (closeHandler != null) {
                            closeHandler.handle(event);
                        }
                        closeAction.run();
                    }
                });
            } catch (Exception e) {
                LOG.warnf(e, "Unable to set close handler - %s", errorMessage);
            }
        } else {
            LOG.warnf("Unable to set close handler - %s", errorMessage);
        }
    }

    public Consumer<Route> addBodyHandler(Handler<RoutingContext> bodyHandler) {
        return new Consumer<Route>() {

            @Override
            public void accept(Route route) {
                route.handler(bodyHandler);
            }
        };
    }

    public Handler<RoutingContext> createMessagesEndpointHandler(String serverName) {
        if (!SupportedProtocolVersions.from(mcpRuntimeConfig.getValue().servers().get(serverName)).supportsStateful()) {
            return ctx -> ctx.response().setStatusCode(404).end();
        }
        SseMcpMessageHandler handler = Arc.container().instance(SseMcpMessageHandler.class).get();
        return new Handler<RoutingContext>() {

            @Override
            public void handle(RoutingContext ctx) {
                ctx.put(CONTEXT_KEY, serverName);
                handler.handle(ctx);
            }
        };
    }

    public Function<SyntheticCreationalContext<McpServerEndpoints>, McpServerEndpoints> createMcpServerEndpoints(
            List<McpServerEndpoints.McpServerEndpoint> endpoints) {
        return new Function<SyntheticCreationalContext<McpServerEndpoints>, McpServerEndpoints>() {

            @Override
            public McpServerEndpoints apply(SyntheticCreationalContext<McpServerEndpoints> t) {
                return new McpServerEndpoints(endpoints);
            }
        };
    }

    public Function<SyntheticCreationalContext<McpParamHeaderMetadata>, McpParamHeaderMetadata> createMcpParamHeaderMetadata(
            Map<FeatureKey, Map<String, String>> toolHeaders) {
        return new Function<SyntheticCreationalContext<McpParamHeaderMetadata>, McpParamHeaderMetadata>() {

            @Override
            public McpParamHeaderMetadata apply(SyntheticCreationalContext<McpParamHeaderMetadata> t) {
                return new McpParamHeaderMetadata(toolHeaders);
            }
        };
    }

    private static final Set<String> LOCAL_HOSTNAMES = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    private boolean isLocalhost(String origin) {
        URI uri;
        try {
            uri = new URI(origin);
        } catch (URISyntaxException e) {
            return false;
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return false;
        }
        String host = uri.getHost();
        return host != null && LOCAL_HOSTNAMES.contains(host.toLowerCase(Locale.ROOT));
    }

}
