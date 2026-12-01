package io.quarkiverse.mcp.server.runtime;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

import jakarta.enterprise.inject.Instance;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.quarkiverse.mcp.server.CompleteContext;
import io.quarkiverse.mcp.server.CompletionManager;
import io.quarkiverse.mcp.server.CompletionManager.CompletionInfo;
import io.quarkiverse.mcp.server.CompletionResponse;
import io.quarkiverse.mcp.server.Feature;
import io.quarkiverse.mcp.server.McpLog;
import io.quarkiverse.mcp.server.TransportHint;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;

public abstract class CompletionManagerBase extends FeatureManagerBase<CompletionResponse, CompletionInfo>
        implements CompletionManager {

    protected final ConcurrentMap<FeatureKey, CompletionInfo> completions;

    protected CompletionManagerBase(Vertx vertx,
            ObjectMapper mapper,
            ConnectionManager connectionManager,
            Instance<CurrentIdentityAssociation> currentIdentityAssociation,
            ServerRequests serverRequests,
            CancellationRequests cancellationRequests,
            McpServersRuntimeConfig config,
            McpMetadata metadata) {
        super(vertx, mapper, connectionManager, currentIdentityAssociation, serverRequests, cancellationRequests,
                config,
                metadata);
        this.completions = new ConcurrentHashMap<>();
    }

    @Override
    public CompletionInfo getCompletion(String name, String argumentName, String serverName) {
        return completions.get(new FeatureKey(compositeName(name, argumentName), serverName));
    }

    @Override
    public CompletionInfo getCompletion(String name, String argumentName) {
        return findUniqueByName(completions, compositeName(name, argumentName), Feature.PROMPT_COMPLETE);
    }

    @Override
    public CompletionDefinition newCompletion(String nameReference) {
        return new CompletionDefinitionImpl(nameReference);
    }

    @Override
    public boolean removeCompletion(Predicate<CompletionInfo> filter) {
        return completions.entrySet().removeIf(e -> filter.test(e.getValue()));
    }

    @Override
    Stream<CompletionInfo> infos() {
        return completions.values().stream().distinct();
    }

    @SuppressWarnings("unchecked")
    @Override
    protected FeatureInvoker<CompletionResponse> getInvoker(String id, McpRequest mcpRequest, JsonObject message) {
        CompletionInfo completion = completions.get(new FeatureKey(id, mcpRequest.serverName()));
        if (completion instanceof FeatureInvoker fi) {
            return fi;
        }
        return null;
    }

    private static String compositeName(String name, String argumentName) {
        return name + "_" + argumentName;
    }

    protected abstract Feature feature();

    protected abstract void validateReference(String refName, String argumentName);

    protected abstract String refName(String refName);

    IllegalArgumentException completionAlreadyExists(String refName, String argName, String serverName) {
        return new IllegalArgumentException("A completion for [" + refName + "] with argument [" + argName
                + "] already exists for server configuration [" + serverName + "]");
    }

    class CompletionMethod extends FeatureMetadataInvoker<CompletionResponse> implements CompletionManager.CompletionInfo {

        CompletionMethod(FeatureMetadata<CompletionResponse> metadata) {
            super(metadata, null);
        }

        @Override
        public String name() {
            return metadata.info().name();
        }

        @Override
        public String argumentName() {
            return metadata.info().arguments().stream().filter(FeatureArgument::isParam).findFirst().orElseThrow().name();
        }

        @Override
        public String description() {
            return metadata.info().description();
        }

        @Override
        public Set<String> serverNames() {
            return metadata.info().serverNames();
        }

        @Override
        public boolean isMethod() {
            return true;
        }

        @Override
        public JsonObject asJson() {
            throw new UnsupportedOperationException();
        }

    }

    class CompletionDefinitionImpl
            extends
            FeatureManagerBase.FeatureDefinitionBase<CompletionInfo, CompletionArguments, CompletionResponse, CompletionDefinitionImpl>
            implements CompletionManager.CompletionDefinition {

        private String argumentName;

        private CompletionDefinitionImpl(String name) {
            super(name, CompletionManagerBase.this.serverNames, CompletionManagerBase.this.validateServerNames);
            setDescription("");
        }

        @Override
        public CompletionDefinition setArgumentName(String argumentName) {
            this.argumentName = argumentName;
            return this;
        }

        @Override
        public CompletionInfo register() {
            validate();
            validateReference(name, argumentName);
            CompletionDefinitionInfo ret = new CompletionDefinitionInfo(refName(name), description, serverNames, fun, asyncFun,
                    runOnVirtualThread, argumentName, transportHints);
            List<FeatureKey> keys = FeatureKey.list(compositeName(ret.name(), ret.argumentName()), serverNames);
            registrationLock.lock();
            try {
                for (FeatureKey key : keys) {
                    if (completions.containsKey(key)) {
                        throw completionAlreadyExists(name, argumentName, key.serverName());
                    }
                }
                for (FeatureKey key : keys) {
                    completions.put(key, ret);
                }
            } finally {
                registrationLock.unlock();
            }
            return ret;
        }
    }

    class CompletionDefinitionInfo extends FeatureManagerBase.FeatureDefinitionInfoBase<CompletionArguments, CompletionResponse>
            implements CompletionManager.CompletionInfo {

        private final String argumentName;
        private final Map<TransportHint, Object> transportHints;

        protected CompletionDefinitionInfo(String name, String description, Set<String> serverNames,
                Function<CompletionArguments, CompletionResponse> fun,
                Function<CompletionArguments, Uni<CompletionResponse>> asyncFun, boolean runOnVirtualThread,
                String argumentName, Map<TransportHint, Object> transportHints) {
            super(name, description, serverNames, fun, asyncFun, runOnVirtualThread, null);
            this.argumentName = argumentName;
            this.transportHints = Map.copyOf(transportHints);
        }

        @Override
        public String argumentName() {
            return argumentName;
        }

        @Override
        public Map<TransportHint, Object> transportHints() {
            return transportHints;
        }

        @Override
        public JsonObject asJson() {
            throw new UnsupportedOperationException();
        }

        @Override
        protected CompletionArguments createArguments(ArgumentProviders argumentProviders) {
            return new CompletionArgumentsImpl(argumentProviders, argumentProviders.args().get(argumentName).toString(),
                    log(feature().toString().toLowerCase(Locale.ROOT) + ":" + name, name, argumentProviders));
        }

    }

    static class CompletionArgumentsImpl extends AbstractRequestFeatureArguments implements CompletionArguments {

        private final String argumentValue;
        private final McpLog log;

        CompletionArgumentsImpl(ArgumentProviders argProviders, String argumentValue, McpLog log) {
            super(argProviders);
            this.argumentValue = argumentValue;
            this.log = log;
        }

        @Override
        public McpLog log() {
            return log;
        }

        @Override
        public String argumentValue() {
            return argumentValue;
        }

        @Override
        public CompleteContext completeContext() {
            return CompleteContextImpl.from(argProviders);
        }

    }
}
