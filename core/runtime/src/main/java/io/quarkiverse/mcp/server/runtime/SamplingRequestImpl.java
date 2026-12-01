package io.quarkiverse.mcp.server.runtime;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.quarkiverse.mcp.server.Content;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.ModelPreferences;
import io.quarkiverse.mcp.server.Role;
import io.quarkiverse.mcp.server.SamplingMessage;
import io.quarkiverse.mcp.server.SamplingRequest;
import io.quarkiverse.mcp.server.SamplingResponse;
import io.smallrye.mutiny.TimeoutException;
import io.smallrye.mutiny.Uni;
import io.vertx.core.json.JsonObject;

@JsonInclude(Include.NON_NULL)
public final class SamplingRequestImpl implements SamplingRequest, InputRequestSerializable {

    private static final Logger LOG = Logger.getLogger(SamplingRequestImpl.class);

    private final long maxTokens;
    private final List<SamplingMessage> messages;
    private final BigDecimal temperature;
    private final String systemPrompt;
    private final IncludeContext includeContext;
    private final ModelPreferences modelPreferences;
    private final Map<String, Object> metadata;
    private final List<String> stopSequences;

    private JsonObject meta;

    private final Sender sender;
    private final ServerRequests serverRequests;
    private final Duration timeout;
    private final McpTracing mcpTracing;
    private final boolean stateless;

    SamplingRequestImpl(long maxTokens, List<SamplingMessage> messages, BigDecimal temperature, String systemPrompt,
            IncludeContext includeContext, ModelPreferences modelPreferences, Map<String, Object> metadata,
            List<String> stopSequences, Sender sender,
            ServerRequests serverRequests, Duration timeout, McpTracing mcpTracing, boolean stateless) {
        this.maxTokens = maxTokens;
        this.messages = messages;
        this.temperature = temperature;
        this.systemPrompt = systemPrompt;
        this.includeContext = includeContext;
        this.modelPreferences = modelPreferences;
        this.metadata = metadata;
        this.stopSequences = stopSequences;
        this.sender = sender;
        this.serverRequests = serverRequests;
        this.timeout = timeout;
        this.mcpTracing = mcpTracing;
        this.stateless = stateless;
    }

    @JsonProperty
    @Override
    public long maxTokens() {
        return maxTokens;
    }

    @JsonProperty
    @Override
    public List<SamplingMessage> messages() {
        return messages;
    }

    @JsonProperty
    @Override
    public List<String> stopSequences() {
        return stopSequences;
    }

    @JsonProperty
    @Override
    public String systemPrompt() {
        return systemPrompt;
    }

    @JsonProperty
    @Override
    public BigDecimal temperature() {
        return temperature;
    }

    @JsonProperty
    @Override
    public IncludeContext includeContext() {
        return includeContext;
    }

    @JsonProperty
    @Override
    public ModelPreferences modelPreferences() {
        return modelPreferences;
    }

    @JsonProperty
    @Override
    public Map<String, Object> metadata() {
        return metadata;
    }

    @JsonProperty("_meta")
    public JsonObject meta() {
        return meta;
    }

    @Override
    public JsonObject toInputRequestJson() {
        JsonObject params = JsonObject.mapFrom(this);
        // Remove internal fields that are not part of the protocol
        params.remove("_meta");
        return new JsonObject()
                .put("method", McpMethod.SAMPLING_CREATE_MESSAGE.jsonRpcName())
                .put("params", params);
    }

    @Override
    public Uni<SamplingResponse> send() {
        if (stateless) {
            throw new IllegalStateException(
                    "Server-initiated requests are not supported with stateless protocol versions; use InputRequiredException instead");
        }
        AtomicLong id = new AtomicLong();
        Uni<SamplingResponse> ret = Uni.createFrom().completionStage(() -> {
            CompletableFuture<SamplingResponse> future = new CompletableFuture<SamplingResponse>();
            Long requestId = serverRequests.newRequest(m -> {
                JsonObject result = m.getJsonObject("result");
                if (result == null) {
                    throw new IllegalStateException("Invalid sampling response: " + m);
                }
                String model = result.getString("model");
                Role role = Role.valueOf(result.getString("role").toUpperCase(Locale.ROOT));
                Content content = Contents.parseContent(result.getJsonObject("content"));
                SamplingResponse samplingResponse = new SamplingResponse(content, model, role, result.getString("stopReason"),
                        MetaImpl.from(result));
                future.complete(samplingResponse);
            }, future::completeExceptionally);
            id.set(requestId);
            if (mcpTracing != null) {
                if (meta == null) {
                    meta = new JsonObject();
                }
                mcpTracing.injectMcpOtelContext(meta);
            }
            sender.send(Messages.newRequest(requestId, McpMethod.SAMPLING_CREATE_MESSAGE.jsonRpcName(), this));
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

}
