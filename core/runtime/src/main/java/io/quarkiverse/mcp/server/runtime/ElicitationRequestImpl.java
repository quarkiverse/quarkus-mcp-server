package io.quarkiverse.mcp.server.runtime;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.quarkiverse.mcp.server.ElicitationRequest;
import io.quarkiverse.mcp.server.ElicitationResponse;
import io.quarkiverse.mcp.server.ElicitationResponse.Action;
import io.quarkiverse.mcp.server.ElicitationResponse.Content;
import io.quarkiverse.mcp.server.McpMethod;
import io.smallrye.mutiny.TimeoutException;
import io.smallrye.mutiny.Uni;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

public final class ElicitationRequestImpl implements ElicitationRequest, InputRequestSerializable {

    private static final Logger LOG = Logger.getLogger(ElicitationRequestImpl.class);

    private final String message;
    private final Map<String, PrimitiveSchema> requestedSchema;

    private final Sender sender;
    private final ServerRequests serverRequests;
    private final Duration timeout;
    private final McpTracing mcpTracing;
    private final boolean stateless;

    ElicitationRequestImpl(String message, Map<String, PrimitiveSchema> requestedSchema, Sender sender,
            ServerRequests serverRequests, Duration timeout, McpTracing mcpTracing, boolean stateless) {
        this.message = message;
        this.requestedSchema = Map.copyOf(requestedSchema);
        this.sender = sender;
        this.serverRequests = serverRequests;
        this.timeout = timeout;
        this.mcpTracing = mcpTracing;
        this.stateless = stateless;
    }

    @JsonProperty
    @Override
    public String message() {
        return message;
    }

    @Override
    public Map<String, PrimitiveSchema> requestedSchema() {
        return requestedSchema;
    }

    @Override
    public Uni<ElicitationResponse> send() {
        if (stateless) {
            throw new IllegalStateException(
                    "Server-initiated requests are not supported with stateless protocol versions; use InputRequiredException instead");
        }
        AtomicLong id = new AtomicLong();
        Uni<ElicitationResponse> ret = Uni.createFrom().completionStage(() -> {
            CompletableFuture<ElicitationResponse> future = new CompletableFuture<ElicitationResponse>();
            Long requestId = serverRequests.newRequest(m -> {
                JsonObject result = m.getJsonObject("result");
                if (result == null) {
                    throw new IllegalStateException("Invalid elicitation response: " + m);
                }
                Action action = Action.valueOf(result.getString("action").toUpperCase(Locale.ROOT));
                JsonObject content = result.getJsonObject("content");
                future.complete(new ElicitationResponse(action, new ContentImpl(content), MetaImpl.from(result)));
            }, future::completeExceptionally);
            id.set(requestId);
            JsonObject properties = new JsonObject();
            JsonObject schema = new JsonObject().put("type", "object").put("properties", properties);
            JsonArray required = new JsonArray();
            for (Entry<String, PrimitiveSchema> e : requestedSchema.entrySet()) {
                if (e.getValue().required()) {
                    required.add(e.getKey());
                }
                properties.put(e.getKey(), e.getValue().asJson());
            }
            schema.put("required", required);
            JsonObject params = new JsonObject().put("mode", "form").put("message", message).put("requestedSchema", schema);
            if (mcpTracing != null) {
                JsonObject meta = params.getJsonObject("_meta");
                if (meta == null) {
                    meta = new JsonObject();
                    params.put("_meta", meta);
                }
                mcpTracing.injectMcpOtelContext(meta);
            }
            sender.send(Messages.newRequest(requestId, McpMethod.ELICITATION_CREATE.jsonRpcName(), params));
            return future;
        });
        if (!timeout.isNegative() && !timeout.isZero()) {
            ret = ret.ifNoItem()
                    .after(timeout).fail()
                    .onFailure(TimeoutException.class).invoke(te -> {
                        long requestId = id.get();
                        if (requestId != 0 && serverRequests.removeResponseHandler(requestId)) {
                            LOG.debugf("Response handler for %s removed due to timeout", requestId);
                        }
                    });
        }
        return ret;
    }

    @Override
    public JsonObject toInputRequestJson() {
        JsonObject properties = new JsonObject();
        JsonObject schema = new JsonObject().put("type", "object").put("properties", properties);
        JsonArray required = new JsonArray();
        for (Entry<String, PrimitiveSchema> e : requestedSchema.entrySet()) {
            if (e.getValue().required()) {
                required.add(e.getKey());
            }
            properties.put(e.getKey(), e.getValue().asJson());
        }
        schema.put("required", required);
        JsonObject params = new JsonObject()
                .put("mode", "form")
                .put("message", message)
                .put("requestedSchema", schema);
        return new JsonObject()
                .put("method", McpMethod.ELICITATION_CREATE.jsonRpcName())
                .put("params", params);
    }

    static class ContentImpl implements Content {

        private final JsonObject json;

        ContentImpl(JsonObject json) {
            this.json = json != null ? json : new JsonObject();
        }

        @Override
        public Boolean getBoolean(String key) {
            return json.getBoolean(key);
        }

        @Override
        public String getString(String key) {
            return json.getString(key);
        }

        @Override
        public List<String> getStrings(String key) {
            JsonArray value = json.getJsonArray(key);
            if (value != null) {
                return value.stream().map(Object::toString).toList();
            }
            return null;
        }

        @Override
        public Integer getInteger(String key) {
            return json.getInteger(key);
        }

        @Override
        public Number getNumber(String key) {
            return json.getNumber(key);
        }

        @Override
        public Map<String, Object> asMap() {
            return json.getMap();
        }
    }

}
