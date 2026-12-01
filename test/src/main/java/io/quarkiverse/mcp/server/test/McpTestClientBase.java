package io.quarkiverse.mcp.server.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.quarkiverse.mcp.server.CacheControl;
import io.quarkiverse.mcp.server.CacheScope;
import io.quarkiverse.mcp.server.ClientCapability;
import io.quarkiverse.mcp.server.CompletionResponse;
import io.quarkiverse.mcp.server.Content;
import io.quarkiverse.mcp.server.Icon;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.MetaKey;
import io.quarkiverse.mcp.server.PromptMessage;
import io.quarkiverse.mcp.server.PromptResponse;
import io.quarkiverse.mcp.server.ResourceContents;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.Role;
import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.runtime.Contents;
import io.quarkiverse.mcp.server.runtime.Messages;
import io.quarkiverse.mcp.server.test.McpAssured.InitResult;
import io.quarkiverse.mcp.server.test.McpAssured.McpAssert;
import io.quarkiverse.mcp.server.test.McpAssured.McpError;
import io.quarkiverse.mcp.server.test.McpAssured.McpTestClient;
import io.quarkiverse.mcp.server.test.McpAssured.PromptArgument;
import io.quarkiverse.mcp.server.test.McpAssured.PromptInfo;
import io.quarkiverse.mcp.server.test.McpAssured.PromptsPage;
import io.quarkiverse.mcp.server.test.McpAssured.ResourceInfo;
import io.quarkiverse.mcp.server.test.McpAssured.ResourceTemplateInfo;
import io.quarkiverse.mcp.server.test.McpAssured.ResourcesPage;
import io.quarkiverse.mcp.server.test.McpAssured.ResourcesTemplatesPage;
import io.quarkiverse.mcp.server.test.McpAssured.Snapshot;
import io.quarkiverse.mcp.server.test.McpAssured.ToolAnnotations;
import io.quarkiverse.mcp.server.test.McpAssured.ToolInfo;
import io.quarkiverse.mcp.server.test.McpAssured.ToolsPage;
import io.vertx.core.MultiMap;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

abstract class McpTestClientBase<ASSERT extends McpAssert<ASSERT>, CLIENT extends McpTestClient<ASSERT, CLIENT>>
        implements McpTestClient<ASSERT, CLIENT> {

    protected static final String HEADER_AUTHORIZATION = "Authorization";
    private static final String CLIENT_INSTRUMENTATION_NAME = "io.quarkus.opentelemetry.mcp.test-client";

    protected final String name;
    protected final String version;
    protected final McpProtocolVersion protocolVersion;
    protected final Set<ClientCapability> clientCapabilities;
    protected final Function<JsonObject, MultiMap> additionalHeaders;
    protected final boolean autoPong;
    protected final Authorization clientAuthorization;
    protected final OpenTelemetry openTelemetry;

    protected final AtomicBoolean connected;
    protected volatile InitResult initResult;

    protected String title;
    protected String description;
    protected String websiteUrl;
    protected Set<Icon> icons;

    McpTestClientBase(String name, String version, McpProtocolVersion protocolVersion, Set<ClientCapability> clientCapabilities,
            Function<JsonObject, MultiMap> additionalHeaders, boolean autoPong, Authorization clientAuthorization,
            String title, String description, String websiteUrl, Set<Icon> icons, OpenTelemetry openTelemetry) {
        this.name = name;
        this.version = version;
        this.protocolVersion = protocolVersion;
        this.clientCapabilities = clientCapabilities;
        this.additionalHeaders = additionalHeaders;
        this.autoPong = autoPong;
        this.clientAuthorization = clientAuthorization;
        this.openTelemetry = openTelemetry;
        this.connected = new AtomicBoolean();
        this.title = title;
        this.description = description;
        this.websiteUrl = websiteUrl;
        this.icons = icons != null ? icons : Set.of();
    }

    @Override
    public boolean isConnected() {
        return connected.get();
    }

    @Override
    public InitResult initResult() {
        return initResult;
    }

    @Override
    public JsonObject newMessage(String method) {
        return new JsonObject()
                .put("jsonrpc", "2.0")
                .put("method", method);
    }

    @Override
    public JsonObject newRequest(String method) {
        return newMessage(method).put("id", nextRequestId());
    }

    @Override
    public Snapshot waitForNotifications(int count) {
        if (!isConnected()) {
            throw notConnected();
        }
        clientState().waitForNotifications(count);
        return snapshot();
    }

    @Override
    public Snapshot waitForRequests(int count) {
        if (!isConnected()) {
            throw notConnected();
        }
        clientState().waitForRequests(count);
        return snapshot();
    }

    @Override
    public JsonObject waitForResponse(JsonObject request) {
        if (!isConnected()) {
            throw notConnected();
        }
        return clientState().waitForResponse(request);
    }

    protected abstract McpClientState clientState();

    @Override
    public Snapshot snapshot() {
        return clientState().toSnapshot();
    }

    protected static void assertResponse(JsonObject request, JsonObject response) {
        assertEquals(request.getInteger("id"), response.getInteger("id"));
        assertEquals("2.0", response.getString("jsonrpc"));
    }

    protected static JsonObject assertResultResponse(JsonObject request, JsonObject response) {
        assertResponse(request, response);
        JsonObject result = response.getJsonObject("result");
        assertNotNull(result, "Expected result response but received: " + response);
        return result;
    }

    protected static CacheControl parseCacheControl(JsonObject result) {
        Long ttlMs = result.getLong("ttlMs");
        String cacheScopeStr = result.getString("cacheScope");
        if (ttlMs == null && cacheScopeStr == null) {
            return null;
        }
        return new CacheControl(ttlMs != null ? ttlMs : -1,
                cacheScopeStr != null ? CacheScope.valueOf(cacheScopeStr.toUpperCase(Locale.ROOT)) : null);
    }

    protected static JsonObject assertErrorResponse(JsonObject request, JsonObject response) {
        assertResponse(request, response);
        JsonObject error = response.getJsonObject("error");
        assertNotNull(error, "Expected error response but received: " + response);
        return error;
    }

    protected JsonObject newRequest(String method, Consumer<JsonObject> paramsConsumer) {
        JsonObject params = new JsonObject();
        paramsConsumer.accept(params);
        return newRequest(method)
                .put("params", params);
    }

    protected JsonObject newToolsCallMessage(String toolName, Map<String, Object> arguments, Map<String, Object> meta) {
        JsonObject message = newRequest(McpAssured.TOOLS_CALL, p -> {
            p.put("name", toolName);
            addMeta(p, meta);
            if (!arguments.isEmpty()) {
                p.put("arguments", arguments);
            }
        });
        injectStatelessMeta(message);
        return message;
    }

    protected JsonObject newListMessage(String method, Map<String, Object> meta, String cursor) {
        JsonObject message = newRequest(method, p -> {
            addMeta(p, meta);
            if (cursor != null) {
                p.put("cursor", cursor);
            }
        });
        injectStatelessMeta(message);
        return message;
    }

    protected JsonObject newPromptsGetMessage(String promptName, Map<String, String> args, Map<String, Object> meta) {
        JsonObject message = newRequest(McpAssured.PROMPTS_GET, p -> {
            p.put("name", promptName);
            addMeta(p, meta);
            if (!args.isEmpty()) {
                p.put("arguments", args);
            }
        });
        injectStatelessMeta(message);
        return message;
    }

    protected JsonObject newCompleteMessage(String refType, String refName, String argumentName, String argumentValue,
            Map<String, String> contextArgs, Map<String, Object> meta) {
        JsonObject message = newRequest(McpAssured.COMPLETION_COMPLETE, p -> {
            JsonObject ref = new JsonObject().put("type", refType);
            if (Messages.isPromptRef(refType)) {
                ref.put("name", refName);
            } else if (Messages.isResourceRef(refType)) {
                ref.put("uri", refName);
            }
            addMeta(p, meta);
            p.put("ref", ref);
            p.put("argument", new JsonObject()
                    .put("name", argumentName)
                    .put("value", argumentValue));
            if (contextArgs != null) {
                p.put("context", new JsonObject().put("arguments", contextArgs));
            }
        });
        injectStatelessMeta(message);
        return message;
    }

    protected JsonObject newResourcesReadMessage(String uri, Map<String, Object> meta) {
        JsonObject message = newRequest(McpAssured.RESOURCES_READ, p -> {
            p.put("uri", uri);
            addMeta(p, meta);
        });
        injectStatelessMeta(message);
        return message;
    }

    protected void addMeta(JsonObject params, Map<String, Object> meta) {
        if (!meta.isEmpty()) {
            params.put("_meta", new JsonObject(new HashMap<>(meta)));
        }
    }

    protected void injectStatelessMeta(JsonObject message) {
        if (!protocolVersion.isStateless()) {
            return;
        }
        JsonObject params = message.getJsonObject("params");
        if (params == null) {
            params = new JsonObject();
            message.put("params", params);
        }
        JsonObject meta = params.getJsonObject("_meta");
        if (meta == null) {
            meta = new JsonObject();
            params.put("_meta", meta);
        }
        meta.put(MetaKey.PROTOCOL_VERSION.toString(), protocolVersion.version());
        meta.put(MetaKey.CLIENT_INFO.toString(), new JsonObject()
                .put("name", name)
                .put("version", version));
        JsonObject capabilities = new JsonObject();
        for (var capability : clientCapabilities) {
            capabilities.put(capability.name(), capability.properties());
        }
        meta.put(MetaKey.CLIENT_CAPABILITIES.toString(), capabilities);
    }

    /**
     * Creates a client span and injects trace context into the message's {@code _meta}
     * and optionally into HTTP headers. The returned handle must be closed when the
     * response is received to properly end the span and scope.
     *
     * @param message the JSON-RPC message (modified in-place to add {@code _meta} trace context)
     * @param headers optional HTTP headers to inject into, or {@code null} for non-HTTP transports
     * @return a handle to close when the response arrives, never {@code null}
     */
    protected TracingHandle startTracingSpan(JsonObject message, MultiMap headers) {
        if (openTelemetry != null) {
            Tracer tracer = openTelemetry.getTracer(CLIENT_INSTRUMENTATION_NAME);
            Span span = tracer.spanBuilder(message.getString("method"))
                    .setSpanKind(SpanKind.CLIENT)
                    .startSpan();
            Scope scope = span.makeCurrent();
            // Inject into _meta for MCP-level propagation
            JsonObject params = message.getJsonObject("params");
            if (params == null) {
                params = new JsonObject();
                message.put("params", params);
            }
            Object existing = params.getValue("_meta");
            JsonObject metaObj;
            if (existing instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) existing;
                metaObj = new JsonObject(map);
                params.put("_meta", metaObj);
            } else if (existing instanceof JsonObject) {
                metaObj = (JsonObject) existing;
            } else {
                metaObj = new JsonObject();
                params.put("_meta", metaObj);
            }
            openTelemetry.getPropagators().getTextMapPropagator()
                    .inject(Context.current(), metaObj, (carrier, key, value) -> carrier.put(key, value));
            // Inject into HTTP headers for transport-level propagation
            if (headers != null) {
                openTelemetry.getPropagators().getTextMapPropagator()
                        .inject(Context.current(), headers, (carrier, key, value) -> carrier.add(key, value));
            }
            return new TracingHandle(span, scope);
        }
        return TracingHandle.NOOP;
    }

    static class TracingHandle implements AutoCloseable {
        static final TracingHandle NOOP = new TracingHandle(null, null);

        private final Span span;
        private final Scope scope;

        TracingHandle(Span span, Scope scope) {
            this.span = span;
            this.scope = scope;
        }

        @Override
        public void close() {
            if (span != null) {
                span.end();
            }
            if (scope != null) {
                scope.close();
            }
        }
    }

    @Override
    public JsonObject newInitMessage() {
        JsonObject initMessage = newRequest("initialize");
        JsonObject clientInfo = new JsonObject()
                .put("name", name)
                .put("version", version);
        if (title != null) {
            clientInfo.put("title", title);
        }
        if (description != null) {
            clientInfo.put("description", description);
        }
        if (websiteUrl != null) {
            clientInfo.put("websiteUrl", websiteUrl);
        }
        if (!this.icons.isEmpty()) {
            JsonArray icons = new JsonArray();
            for (Icon icon : this.icons) {
                JsonObject i = new JsonObject()
                        .put("src", icon.src());
                if (icon.mimeType() != null) {
                    i.put("mimeType", icon.mimeType());
                }
                if (icon.theme() != null) {
                    i.put("theme", icon.theme().toString().toLowerCase(Locale.ROOT));
                }
                if (icon.sizes() != null && !icon.sizes().isEmpty()) {
                    i.put("sizes", icon.sizes());
                }
                icons.add(i);
            }
            clientInfo.put("icons", icons);
        }
        // "capabilities" is required by the InitializeRequest schema, so always send it (empty object if none)
        JsonObject capabilities = new JsonObject();
        for (ClientCapability capability : clientCapabilities) {
            capabilities.put(capability.name(), capability.properties());
        }
        JsonObject params = new JsonObject()
                .put("clientInfo", clientInfo)
                .put("protocolVersion", protocolVersion.version())
                .put("capabilities", capabilities);
        initMessage.put("params", params);
        return initMessage;
    }

    protected int nextRequestId() {
        return clientState().nextRequestId();
    }

    static final String getBasicAuthenticationHeader(String username, String password) {
        String value = username + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(value.getBytes());
    }

    protected static IllegalStateException notConnected() {
        return new IllegalStateException("Client is not connected yet");
    }

    protected static IllegalArgumentException mustNotBeNull(String name) {
        return new IllegalArgumentException(name + " must not be null");
    }

    protected static URI createEndpointUri(URI baseUri, String path) {
        String endpointUri = baseUri.toString();
        if (endpointUri.endsWith("/")) {
            if (path.startsWith("/")) {
                endpointUri += path.substring(1);
            } else {
                endpointUri += path;
            }
        } else {
            if (path.startsWith("/")) {
                endpointUri += path;
            } else {
                endpointUri = endpointUri + "/" + path;
            }
        }
        return URI.create(endpointUri);
    }

    /**
     * The value of the {@code Authorization} header, e.g. the {@code Basic} or {@code Bearer} scheme.
     */
    record Authorization(String headerValue) {

        static Authorization basic(String username, String password) {
            return new Authorization(getBasicAuthenticationHeader(username, password));
        }

        static Authorization bearer(String token) {
            return new Authorization("Bearer " + token);
        }

        static Authorization none() {
            return new Authorization(null);
        }

        boolean isEmpty() {
            return headerValue == null;
        }
    }

    protected void addAuthorizationHeader(MultiMap headers, Authorization authorization) {
        if (authorization != null && !authorization.isEmpty()) {
            headers.add(HEADER_AUTHORIZATION, authorization.headerValue());
        }
    }

    abstract class McpAssertBase implements McpAssert<ASSERT> {

        protected final List<McpTestClientBase.ResponseAssert> asserts = new ArrayList<>();
        protected final List<TracingHandle> tracingHandles = new ArrayList<>();

        protected abstract ASSERT self();

        protected abstract TracingHandle doSend(JsonObject message);

        @Override
        public Snapshot thenAssertResults() {
            for (McpTestClientBase.ResponseAssert responseAssert : asserts) {
                JsonObject response = clientState().waitForResponse(responseAssert.request());
                assertNotNull(response);
                responseAssert.doAssert(response);
            }
            for (TracingHandle handle : tracingHandles) {
                if (handle != null) {
                    handle.close();
                }
            }
            return snapshot();
        }

        @Override
        public PingMessage<ASSERT> ping() {
            return new PingMessageImpl();
        }

        @Override
        public ToolsListMessage<ASSERT> toolsList() {
            return new ToolsListMessageImpl();
        }

        @Override
        public ToolsCallMessage<ASSERT> toolsCall(String toolName) {
            if (toolName == null) {
                throw mustNotBeNull("toolName");
            }
            return new ToolsCallMessageImpl(toolName);
        }

        @Override
        public PromptsListMessage<ASSERT> promptsList() {
            return new PromptsListMessageImpl();
        }

        @Override
        public PromptsGetMessage<ASSERT> promptsGet(String promptName) {
            if (promptName == null) {
                throw mustNotBeNull("promptName");
            }
            return new PromptsGetMessageImpl(promptName);
        }

        @Override
        public PromptsCompleteMessage<ASSERT> promptComplete(String promptName) {
            if (promptName == null) {
                throw mustNotBeNull("promptName");
            }
            return new PromptsCompleteMessageImpl(promptName);
        }

        @Override
        public ResourcesReadMessage<ASSERT> resourcesRead(String uri) {
            if (uri == null) {
                throw mustNotBeNull("uri");
            }
            return new ResourcesReadMessageImpl(uri);
        }

        @Override
        public ResourcesListMessage<ASSERT> resourcesList() {
            return new ResourcesListMessageImpl();
        }

        @Override
        public ResourcesTemplatesListMessage<ASSERT> resourcesTemplatesList() {
            return new ResourcesTemplatesListMessageImpl();
        }

        @Override
        public ResourceTemplateCompleteMessage<ASSERT> resourceTemplateComplete(String uriTemplate) {
            return new ResourceTemplateCompleteMessageImpl(uriTemplate);
        }

        @Override
        public GenericMessage<ASSERT> message(JsonObject message) {
            if (message == null) {
                throw mustNotBeNull("message");
            }
            return new GenericMessageImpl(message);
        }

        class PingMessageImpl implements PingMessage<ASSERT> {

            private boolean pongAssert;
            private Consumer<McpError> errorAssertFunction;

            @Override
            public PingMessage<ASSERT> withPongAssert() {
                this.pongAssert = true;
                return this;
            }

            @Override
            public PingMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newRequest(McpAssured.PING);
                injectStatelessMeta(message);
                tracingHandles.add(doSend(message));
                if (pongAssert) {
                    asserts.add(new PongAssert(message));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }

        class ToolsListMessageImpl implements ToolsListMessage<ASSERT> {

            private String cursor;
            private Map<String, Object> meta = Map.of();
            private Consumer<ToolsPage> assertFunction;
            private Consumer<McpError> errorAssertFunction;

            @Override
            public ToolsListMessage<ASSERT> withCursor(String cursor) {
                this.cursor = cursor;
                return this;
            }

            @Override
            public ToolsListMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                this.meta = meta;
                return this;
            }

            @Override
            public ToolsListMessage<ASSERT> withAssert(Consumer<ToolsPage> assertFunction) {
                if (assertFunction == null) {
                    throw mustNotBeNull("assertFunction");
                }
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public ToolsListMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newListMessage(McpAssured.TOOLS_LIST, meta, cursor);
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new ToolsListAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }

        class ResourcesReadMessageImpl implements ResourcesReadMessage<ASSERT> {

            private final String uri;
            private Map<String, Object> meta = Map.of();
            private Consumer<ResourceResponse> assertFunction;
            private Consumer<McpError> errorAssertFunction;
            private Consumer<JsonObject> rawAssertFunction;
            private JsonObject inputResponses;
            private String requestState;

            ResourcesReadMessageImpl(String uri) {
                this.uri = uri;
            }

            @Override
            public ResourcesReadMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                if (meta == null) {
                    throw mustNotBeNull("meta");
                }
                this.meta = meta;
                return this;
            }

            @Override
            public ResourcesReadMessage<ASSERT> withAssert(Consumer<ResourceResponse> assertFunction) {
                if (assertFunction == null) {
                    throw mustNotBeNull("assertFunction");
                }
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public ResourcesReadMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ResourcesReadMessage<ASSERT> withRawAssert(Consumer<JsonObject> rawAssertFunction) {
                if (rawAssertFunction == null) {
                    throw mustNotBeNull("rawAssertFunction");
                }
                this.rawAssertFunction = rawAssertFunction;
                return this;
            }

            @Override
            public ResourcesReadMessage<ASSERT> withInputResponses(JsonObject inputResponses) {
                if (inputResponses == null) {
                    throw mustNotBeNull("inputResponses");
                }
                this.inputResponses = inputResponses;
                return this;
            }

            @Override
            public ResourcesReadMessage<ASSERT> withRequestState(String requestState) {
                if (requestState == null) {
                    throw mustNotBeNull("requestState");
                }
                this.requestState = requestState;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newResourcesReadMessage(uri, meta);
                if (inputResponses != null) {
                    message.getJsonObject("params").put("inputResponses", inputResponses);
                }
                if (requestState != null) {
                    message.getJsonObject("params").put("requestState", requestState);
                }
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new ResourcesReadAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                } else if (rawAssertFunction != null) {
                    asserts.add(new MessageAssert(message, rawAssertFunction));
                }
                return self();
            }

        }

        class PromptsGetMessageImpl implements PromptsGetMessage<ASSERT> {

            private final String promptName;
            private Map<String, String> args = Map.of();
            private Map<String, Object> meta = Map.of();
            private Consumer<PromptResponse> assertFunction;
            private Consumer<McpError> errorAssertFunction;
            private Consumer<JsonObject> rawAssertFunction;
            private JsonObject inputResponses;
            private String requestState;

            PromptsGetMessageImpl(String promptName) {
                this.promptName = promptName;
            }

            @Override
            public PromptsGetMessage<ASSERT> withArguments(Map<String, String> args) {
                this.args = args;
                return this;
            }

            @Override
            public PromptsGetMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                if (meta == null) {
                    throw mustNotBeNull("meta");
                }
                this.meta = meta;
                return this;
            }

            @Override
            public PromptsGetMessage<ASSERT> withAssert(Consumer<PromptResponse> assertFunction) {
                if (assertFunction == null) {
                    throw mustNotBeNull("assertFunction");
                }
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public PromptsGetMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public PromptsGetMessage<ASSERT> withRawAssert(Consumer<JsonObject> rawAssertFunction) {
                if (rawAssertFunction == null) {
                    throw mustNotBeNull("rawAssertFunction");
                }
                this.rawAssertFunction = rawAssertFunction;
                return this;
            }

            @Override
            public PromptsGetMessage<ASSERT> withInputResponses(JsonObject inputResponses) {
                if (inputResponses == null) {
                    throw mustNotBeNull("inputResponses");
                }
                this.inputResponses = inputResponses;
                return this;
            }

            @Override
            public PromptsGetMessage<ASSERT> withRequestState(String requestState) {
                if (requestState == null) {
                    throw mustNotBeNull("requestState");
                }
                this.requestState = requestState;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newPromptsGetMessage(promptName, args, meta);
                if (inputResponses != null) {
                    message.getJsonObject("params").put("inputResponses", inputResponses);
                }
                if (requestState != null) {
                    message.getJsonObject("params").put("requestState", requestState);
                }
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new PromptsGetAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                } else if (rawAssertFunction != null) {
                    asserts.add(new MessageAssert(message, rawAssertFunction));
                }
                return self();
            }

        }

        class PromptsCompleteMessageImpl extends CompleteMessageImpl implements PromptsCompleteMessage<ASSERT> {

            PromptsCompleteMessageImpl(String promptName) {
                super(promptName);
            }

            @Override
            public PromptsCompleteMessage<ASSERT> withArgument(String name, String value) {
                if (name == null) {
                    throw mustNotBeNull("name");
                }
                if (value == null) {
                    throw mustNotBeNull("value");
                }
                this.argumentName = name;
                this.argumentValue = value;
                return this;
            }

            @Override
            public PromptsCompleteMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                if (meta == null) {
                    throw mustNotBeNull("meta");
                }
                this.meta = meta;
                return this;
            }

            @Override
            public PromptsCompleteMessage<ASSERT> withContext(Map<String, String> arguments) {
                this.contextArguments = arguments;
                return this;
            }

            @Override
            public PromptsCompleteMessage<ASSERT> withAssert(Consumer<CompletionResponse> assertFunction) {
                if (assertFunction == null) {
                    throw mustNotBeNull("assertFunction");
                }
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public PromptsCompleteMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newCompleteMessage(Messages.PROMPT_REF, name, argumentName, argumentValue,
                        contextArguments, meta);
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new PromptsCompleteAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }

        abstract class CompleteMessageImpl {

            protected final String name;
            protected String argumentName;
            protected String argumentValue;
            protected Map<String, String> contextArguments;
            protected Consumer<CompletionResponse> assertFunction;
            protected Consumer<McpError> errorAssertFunction;
            protected Map<String, Object> meta = Map.of();

            CompleteMessageImpl(String name) {
                this.name = name;
            }
        }

        class ResourceTemplateCompleteMessageImpl extends CompleteMessageImpl
                implements ResourceTemplateCompleteMessage<ASSERT> {

            private Map<String, Object> meta = Map.of();

            ResourceTemplateCompleteMessageImpl(String uriTemplate) {
                super(uriTemplate);
            }

            @Override
            public ResourceTemplateCompleteMessage<ASSERT> withArgument(String name, String value) {
                if (name == null) {
                    throw mustNotBeNull("name");
                }
                if (value == null) {
                    throw mustNotBeNull("value");
                }
                this.argumentName = name;
                this.argumentValue = value;
                return this;
            }

            @Override
            public ResourceTemplateCompleteMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                if (meta == null) {
                    throw mustNotBeNull("meta");
                }
                this.meta = meta;
                return this;
            }

            @Override
            public ResourceTemplateCompleteMessage<ASSERT> withContext(Map<String, String> arguments) {
                this.contextArguments = arguments;
                return this;
            }

            @Override
            public ResourceTemplateCompleteMessage<ASSERT> withAssert(Consumer<CompletionResponse> assertFunction) {
                if (assertFunction == null) {
                    throw mustNotBeNull("assertFunction");
                }
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public ResourceTemplateCompleteMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newCompleteMessage(Messages.RESOURCE_REF, name, argumentName, argumentValue,
                        contextArguments, meta);
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new PromptsCompleteAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }

        class ToolsCallMessageImpl implements ToolsCallMessage<ASSERT> {

            private final String toolName;
            private Map<String, Object> args = Map.of();
            private Map<String, Object> meta = Map.of();
            private Consumer<ToolResponse> assertFunction;
            private Consumer<McpError> errorAssertFunction;
            private Consumer<JsonObject> rawAssertFunction;
            private JsonObject inputResponses;
            private String requestState;

            ToolsCallMessageImpl(String toolName) {
                this.toolName = toolName;
            }

            @Override
            public ToolsCallMessage<ASSERT> withArguments(Map<String, Object> args) {
                if (args == null) {
                    throw mustNotBeNull("args");
                }
                this.args = args;
                return this;
            }

            @Override
            public ToolsCallMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                if (meta == null) {
                    throw mustNotBeNull("meta");
                }
                this.meta = meta;
                return this;
            }

            @Override
            public ToolsCallMessage<ASSERT> withAssert(Consumer<ToolResponse> assertFunction) {
                if (assertFunction == null) {
                    throw mustNotBeNull("assertFunction");
                }
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public ToolsCallMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ToolsCallMessage<ASSERT> withRawAssert(Consumer<JsonObject> rawAssertFunction) {
                if (rawAssertFunction == null) {
                    throw mustNotBeNull("rawAssertFunction");
                }
                this.rawAssertFunction = rawAssertFunction;
                return this;
            }

            @Override
            public ToolsCallMessage<ASSERT> withInputResponses(JsonObject inputResponses) {
                if (inputResponses == null) {
                    throw mustNotBeNull("inputResponses");
                }
                this.inputResponses = inputResponses;
                return this;
            }

            @Override
            public ToolsCallMessage<ASSERT> withRequestState(String requestState) {
                if (requestState == null) {
                    throw mustNotBeNull("requestState");
                }
                this.requestState = requestState;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newToolsCallMessage(toolName, args, meta);
                if (inputResponses != null) {
                    message.getJsonObject("params").put("inputResponses", inputResponses);
                }
                if (requestState != null) {
                    message.getJsonObject("params").put("requestState", requestState);
                }
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new ToolsCallAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                } else if (rawAssertFunction != null) {
                    asserts.add(new MessageAssert(message, rawAssertFunction));
                }
                return self();
            }

        }

        class PromptsListMessageImpl implements PromptsListMessage<ASSERT> {

            private String cursor;
            private Map<String, Object> meta = Map.of();
            private Consumer<PromptsPage> assertFunction;
            private Consumer<McpError> errorAssertFunction;

            @Override
            public PromptsListMessage<ASSERT> withCursor(String cursor) {
                this.cursor = cursor;
                return this;
            }

            @Override
            public PromptsListMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                this.meta = meta;
                return this;
            }

            @Override
            public PromptsListMessage<ASSERT> withAssert(Consumer<PromptsPage> assertFunction) {
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public PromptsListMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newListMessage(McpAssured.PROMPTS_LIST, meta, cursor);
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new PromptsListAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }

        class ResourcesTemplatesListMessageImpl implements ResourcesTemplatesListMessage<ASSERT> {

            private String cursor;
            private Map<String, Object> meta = Map.of();
            private Consumer<ResourcesTemplatesPage> assertFunction;
            private Consumer<McpError> errorAssertFunction;

            @Override
            public ResourcesTemplatesListMessage<ASSERT> withCursor(String cursor) {
                this.cursor = cursor;
                return this;
            }

            @Override
            public ResourcesTemplatesListMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                this.meta = meta;
                return this;
            }

            @Override
            public ResourcesTemplatesListMessage<ASSERT> withAssert(Consumer<ResourcesTemplatesPage> assertFunction) {
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public ResourcesTemplatesListMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newListMessage(McpAssured.RESOURCES_TEMPLATES_LIST, meta, cursor);
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new ResourcesTemplatesListAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }

        class ResourcesListMessageImpl implements ResourcesListMessage<ASSERT> {

            private String cursor;
            private Map<String, Object> meta = Map.of();
            private Consumer<ResourcesPage> assertFunction;
            private Consumer<McpError> errorAssertFunction;

            @Override
            public ResourcesListMessage<ASSERT> withCursor(String cursor) {
                this.cursor = cursor;
                return this;
            }

            @Override
            public ResourcesListMessage<ASSERT> withMetadata(Map<String, Object> meta) {
                this.meta = meta;
                return this;
            }

            @Override
            public ResourcesListMessage<ASSERT> withAssert(Consumer<ResourcesPage> assertFunction) {
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public ResourcesListMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                JsonObject message = newListMessage(McpAssured.RESOURCES_LIST, meta, cursor);
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new ResourcesListAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }

        class GenericMessageImpl implements GenericMessage<ASSERT> {

            private final JsonObject message;
            private Consumer<JsonObject> assertFunction;
            private Consumer<McpError> errorAssertFunction;

            GenericMessageImpl(JsonObject message) {
                this.message = message;
            }

            @Override
            public GenericMessage<ASSERT> withAssert(Consumer<JsonObject> assertFunction) {
                if (assertFunction == null) {
                    throw mustNotBeNull("assertFunction");
                }
                this.assertFunction = assertFunction;
                return this;
            }

            @Override
            public GenericMessage<ASSERT> withErrorAssert(Consumer<McpError> errorAssertFunction) {
                if (errorAssertFunction == null) {
                    throw mustNotBeNull("errorAssertFunction");
                }
                this.errorAssertFunction = errorAssertFunction;
                return this;
            }

            @Override
            public ASSERT send() {
                tracingHandles.add(doSend(message));
                if (assertFunction != null) {
                    asserts.add(new MessageAssert(message, assertFunction));
                } else if (errorAssertFunction != null) {
                    asserts.add(new ErrorAssert(message, errorAssertFunction));
                }
                return self();
            }

        }
    }

    interface ResponseAssert {

        JsonObject request();

        void doAssert(JsonObject response);

    }

    record MessageAssert(JsonObject request, Consumer<JsonObject> responseAssert) implements McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            responseAssert.accept(response);
        }

    }

    record ErrorAssert(JsonObject request, Consumer<McpError> errorMessageAssert) implements McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            JsonObject error = assertErrorResponse(response, response);
            errorMessageAssert
                    .accept(new McpError(error.getInteger("code"), error.getString("message"), error.getJsonObject("data")));
        }

    }

    record PongAssert(JsonObject request) implements McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            assertResultResponse(request, response);
        }

    }

    record ResourcesListAssert(JsonObject request, Consumer<ResourcesPage> assertFunction)
            implements
                McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            JsonObject result = assertResultResponse(request, response);
            JsonArray resources = result.getJsonArray("resources");
            assertNotNull(resources);
            List<ResourceInfo> infos = new ArrayList<>();
            for (int i = 0; i < resources.size(); i++) {
                JsonObject info = resources.getJsonObject(i);
                infos.add(parseResource(info));
            }
            assertFunction.accept(new ResourcesPage(infos, result.getString("nextCursor"),
                    parseCacheControl(result)));
        }

        private ResourceInfo parseResource(JsonObject resource) {
            return new ResourceInfo(resource.getString("uri"), resource.getString("mimeType"), resource.getString("name"),
                    resource.getString("title"), resource.getString("description"), resource.getInteger("size"),
                    Contents.parseAnnotations(resource), resource.getJsonObject("_meta"), resource.getJsonArray("icons"));
        }
    }

    record ResourcesTemplatesListAssert(JsonObject request, Consumer<ResourcesTemplatesPage> assertFunction)
            implements
                McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            JsonObject result = assertResultResponse(request, response);
            JsonArray templates = result.getJsonArray("resourceTemplates");
            assertNotNull(templates);
            List<ResourceTemplateInfo> infos = new ArrayList<>();
            for (int i = 0; i < templates.size(); i++) {
                JsonObject info = templates.getJsonObject(i);
                infos.add(parseResourceTemplate(info));
            }
            assertFunction.accept(new ResourcesTemplatesPage(infos, result.getString("nextCursor"),
                    parseCacheControl(result)));
        }

        private ResourceTemplateInfo parseResourceTemplate(JsonObject resource) {
            return new ResourceTemplateInfo(resource.getString("uriTemplate"), resource.getString("mimeType"),
                    resource.getString("name"),
                    resource.getString("title"),
                    resource.getString("description"),
                    Contents.parseAnnotations(resource),
                    resource.getJsonObject("_meta"), resource.getJsonArray("icons"));
        }
    }

    record PromptsListAssert(JsonObject request, Consumer<PromptsPage> assertFunction)
            implements
                McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            JsonObject result = assertResultResponse(request, response);
            JsonArray prompts = result.getJsonArray("prompts");
            assertNotNull(prompts);
            List<PromptInfo> infos = new ArrayList<>();
            for (int i = 0; i < prompts.size(); i++) {
                JsonObject prompt = prompts.getJsonObject(i);
                infos.add(parsePrompt(prompt));
            }
            assertFunction.accept(new PromptsPage(infos, result.getString("nextCursor"),
                    parseCacheControl(result)));
        }

        private PromptInfo parsePrompt(JsonObject prompt) {
            JsonArray args = prompt.getJsonArray("arguments");
            List<PromptArgument> promptArgs = null;
            if (!args.isEmpty()) {
                promptArgs = new ArrayList<>();
                for (int i = 0; i < args.size(); i++) {
                    JsonObject arg = args.getJsonObject(i);
                    promptArgs
                            .add(new PromptArgument(arg.getString("name"), arg.getString("title"), arg.getString("description"),
                                    arg.getBoolean("required", false)));
                }
            }
            return new PromptInfo(prompt.getString("name"), prompt.getString("title"),
                    prompt.getString("description"), promptArgs, prompt.getJsonObject("_meta"), prompt.getJsonArray("icons"));
        }
    }

    record PromptsGetAssert(JsonObject request, Consumer<PromptResponse> assertFunction)
            implements
                McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            if (assertFunction == null) {
                return;
            }
            JsonObject result = assertResultResponse(request, response);
            String description = result.getString("description");
            List<PromptMessage> promptMessages = new ArrayList<>();
            JsonArray messages = result.getJsonArray("messages");
            if (!messages.isEmpty()) {
                for (int i = 0; i < messages.size(); i++) {
                    JsonObject message = messages.getJsonObject(i);
                    Role role = Role.valueOf(message.getString("role").toUpperCase(Locale.ROOT));
                    JsonObject content = message.getJsonObject("content");
                    Content messageContent = Contents.parseContent(content);
                    promptMessages.add(new PromptMessage(role, messageContent));
                }
            }
            assertFunction.accept(new PromptResponse(description, promptMessages, Contents.parseMeta(result)));
        }
    }

    record PromptsCompleteAssert(JsonObject request, Consumer<CompletionResponse> assertFunction)
            implements
                McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            if (assertFunction == null) {
                return;
            }
            JsonObject result = assertResultResponse(request, response);
            JsonObject completion = result.getJsonObject("completion");
            List<String> values = new ArrayList<>();
            for (Object val : completion.getJsonArray("values")) {
                values.add(val.toString());
            }
            Integer total = completion.getInteger("total");
            Boolean hasMore = completion.getBoolean("hasMore");
            assertFunction.accept(new CompletionResponse(values, total, hasMore));
        }
    }

    record ToolsListAssert(JsonObject request, Consumer<ToolsPage> assertFunction) implements McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            JsonObject result = assertResultResponse(request, response);
            JsonArray tools = result.getJsonArray("tools");
            assertNotNull(tools);
            List<ToolInfo> infos = new ArrayList<>();
            for (int i = 0; i < tools.size(); i++) {
                JsonObject tool = tools.getJsonObject(i);
                infos.add(parseTool(tool));
            }
            assertFunction.accept(new ToolsPage(infos, result.getString("nextCursor"),
                    parseCacheControl(result)));
        }

        private ToolInfo parseTool(JsonObject tool) {
            Optional<ToolAnnotations> toolAnnotations;
            JsonObject annotations = tool.getJsonObject("annotations");
            if (annotations == null) {
                toolAnnotations = Optional.empty();
            } else {
                toolAnnotations = Optional.of(new ToolAnnotations(annotations.getString("title"),
                        annotations.getBoolean("readOnlyHint", false),
                        annotations.getBoolean("destructiveHint", true),
                        annotations.getBoolean("idempotentHint", false),
                        annotations.getBoolean("openWorldHint", true)));
            }
            return new ToolInfo(tool.getString("name"),
                    tool.getString("title"),
                    tool.getString("description"),
                    tool.getJsonObject("inputSchema"),
                    tool.getJsonObject("outputSchema"),
                    toolAnnotations,
                    tool.getJsonObject("_meta"),
                    tool.getJsonArray("icons"));
        }
    }

    record ResourcesReadAssert(JsonObject request, Consumer<ResourceResponse> assertFunction)
            implements
                McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            JsonObject result = assertResultResponse(request, response);
            JsonArray contents = result.getJsonArray("contents");
            List<ResourceContents> resourceContents = new ArrayList<>();
            if (!contents.isEmpty()) {
                for (int i = 0; i < contents.size(); i++) {
                    resourceContents.add(Contents.parseResourceContents(contents.getJsonObject(i)));
                }
            }
            assertFunction.accept(new ResourceResponse(resourceContents, Contents.parseMeta(result),
                    parseCacheControl(result)));
        }

    }

    record ToolsCallAssert(JsonObject request, Consumer<ToolResponse> assertFunction)
            implements
                McpTestClientBase.ResponseAssert {

        @Override
        public void doAssert(JsonObject response) {
            JsonObject result = assertResultResponse(request, response);
            boolean isError = result.getBoolean("isError");
            JsonArray contentArray = result.getJsonArray("content");
            // CallToolResult requires the content member to be present in all protocol versions
            assertNotNull(contentArray, "The content member must be present in the tools/call result: " + result);
            List<Content> content = new ArrayList<>(contentArray.size());
            for (int i = 0; i < contentArray.size(); i++) {
                content.add(Contents.parseContent(contentArray.getJsonObject(i)));
            }
            assertFunction.accept(
                    new ToolResponse(isError, content, result.getValue("structuredContent"), Contents.parseMeta(result)));
        }
    }

}
