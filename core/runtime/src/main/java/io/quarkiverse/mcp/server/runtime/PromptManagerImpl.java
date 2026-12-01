package io.quarkiverse.mcp.server.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Singleton;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.quarkiverse.mcp.server.Feature;
import io.quarkiverse.mcp.server.FilterContext;
import io.quarkiverse.mcp.server.Icon;
import io.quarkiverse.mcp.server.IconsProvider;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.McpLog;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.MetaKey;
import io.quarkiverse.mcp.server.PromptFilter;
import io.quarkiverse.mcp.server.PromptManager;
import io.quarkiverse.mcp.server.PromptManager.PromptInfo;
import io.quarkiverse.mcp.server.PromptResponse;
import io.quarkiverse.mcp.server.TransportHint;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig;
import io.quarkus.arc.All;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Vertx;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

@Singleton
public class PromptManagerImpl extends FeatureManagerBase<PromptResponse, PromptInfo> implements PromptManager {

    private static final Logger LOG = Logger.getLogger(PromptManagerImpl.class);

    final ConcurrentMap<FeatureKey, PromptInfo> prompts;

    final List<PromptFilter> filters;

    final Instance<IconsProvider> iconsProviders;

    PromptManagerImpl(McpMetadata metadata,
            Vertx vertx,
            ObjectMapper mapper,
            ConnectionManager connectionManager,
            Instance<CurrentIdentityAssociation> currentIdentityAssociation,
            ServerRequests serverRequests,
            CancellationRequests cancellationRequests,
            @All List<PromptFilter> filters,
            @Any Instance<IconsProvider> iconsProviders,
            McpServersRuntimeConfig config) {
        super(vertx, mapper, connectionManager, currentIdentityAssociation, serverRequests, cancellationRequests,
                config,
                metadata);
        this.prompts = new ConcurrentHashMap<>();
        for (FeatureMetadata<PromptResponse> f : metadata.prompts()) {
            PromptMethod promptMethod = new PromptMethod(f, iconsProviders);
            for (String server : f.info().serverNames()) {
                this.prompts.put(new FeatureKey(f.info().name(), server), promptMethod);
            }
        }
        this.filters = filters;
        this.iconsProviders = iconsProviders;
    }

    @Override
    Stream<PromptInfo> infos() {
        return prompts.values().stream().distinct();
    }

    @Override
    Stream<PromptInfo> filter(Stream<PromptInfo> infos, FilterContext filterContext) {
        return infos.filter(p -> test(p, filterContext));
    }

    @Override
    protected McpMethod mcpListMethod() {
        return McpMethod.PROMPTS_GET;
    }

    @Override
    public PromptInfo getPrompt(String name, String serverName) {
        return prompts.get(new FeatureKey(name, serverName));
    }

    @Override
    public PromptInfo getPrompt(String name) {
        return findUniqueByName(prompts, name, Feature.PROMPT);
    }

    @Override
    public PromptDefinition newPrompt(String name) {
        return new PromptDefinitionImpl(name);
    }

    @Override
    public PromptInfo removePrompt(String name, String serverName) {
        FeatureKey key = new FeatureKey(name, serverName);
        AtomicReference<PromptInfo> removed = new AtomicReference<>();
        prompts.computeIfPresent(key, (k, value) -> {
            if (!value.isMethod()) {
                removed.set(value);
                if (shouldNotifyListChanged(value)) {
                    notifyConnections(McpMethod.NOTIFICATIONS_PROMPTS_LIST_CHANGED, Set.of(serverName));
                }
                return null;
            }
            return value;
        });
        return removed.get();
    }

    @Override
    public PromptInfo removePrompt(String name) {
        AtomicReference<PromptInfo> removed = new AtomicReference<>();
        prompts.entrySet().removeIf(e -> {
            if (e.getKey().name().equals(name) && !e.getValue().isMethod()) {
                removed.set(e.getValue());
                return true;
            }
            return false;
        });
        PromptInfo removedPrompt = removed.get();
        if (removedPrompt != null && shouldNotifyListChanged(removedPrompt)) {
            notifyConnections(McpMethod.NOTIFICATIONS_PROMPTS_LIST_CHANGED, removedPrompt.serverNames());
        }
        return removedPrompt;
    }

    @Override
    public void notifyListChanged(Predicate<McpConnection> filter) {
        notifyConnections(McpMethod.NOTIFICATIONS_PROMPTS_LIST_CHANGED, Objects.requireNonNull(filter));
    }

    IllegalArgumentException promptWithNameAlreadyExists(String name, String serverName) {
        return new IllegalArgumentException(
                "A prompt with name [" + name + "] already exists for server configuration [" + serverName + "]");
    }

    @Override
    protected McpException notFound(String id, McpProtocolVersion version) {
        return new McpException("Invalid prompt name: " + id, JsonRpcErrorCodes.INVALID_PARAMS);
    }

    @SuppressWarnings("unchecked")
    @Override
    protected FeatureInvoker<PromptResponse> getInvoker(String id, McpRequest mcpRequest, JsonObject message) {
        PromptInfo prompt = prompts.get(new FeatureKey(id, mcpRequest.serverName()));
        if (prompt instanceof FeatureInvoker fi
                && test(prompt, FilterContextImpl.of(McpMethod.PROMPTS_GET, message, mcpRequest))) {
            return fi;
        }
        return null;
    }

    private boolean test(PromptInfo prompt, FilterContext filterContext) {
        if (filters.isEmpty()) {
            return true;
        }
        for (PromptFilter filter : filters) {
            try {
                if (!filter.test(prompt, filterContext)) {
                    return false;
                }
            } catch (RuntimeException e) {
                LOG.errorf(e, "Unable to apply filter: %s", filter);
            }
        }
        return true;
    }

    class PromptMethod extends FeatureMetadataInvoker<PromptResponse> implements PromptManager.PromptInfo {

        private PromptMethod(FeatureMetadata<PromptResponse> metadata, Instance<IconsProvider> iconsProviders) {
            super(metadata, iconsProviders);
        }

        @Override
        public String name() {
            return metadata.info().name();
        }

        @Override
        public String title() {
            return metadata.info().title();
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
        public Map<MetaKey, Object> metadata() {
            return metadata.info().metadata().entrySet()
                    .stream()
                    .collect(Collectors.toUnmodifiableMap(e -> MetaKey.from(e.getKey()), e -> Json.decodeValue(e.getValue())));
        }

        @Override
        public boolean isMethod() {
            return true;
        }

        @Override
        public List<PromptArgument> arguments() {
            return metadata.info().serializedArguments().stream()
                    .map(a -> new PromptArgument(a.name(), a.title(), a.description(), a.required(), a.defaultValue()))
                    .toList();
        }

        @Override
        public JsonObject asJson() {
            JsonObject prompt = metadata.asJson();
            if (iconsProvider != null) {
                try {
                    List<Icon> icons = iconsProvider.get(this);
                    prompt.put("icons", icons);
                } catch (Exception e) {
                    LOG.errorf(e, "Unable to get icons for %s", name());
                }
            }
            return prompt;
        }

    }

    class PromptDefinitionImpl
            extends FeatureManagerBase.FeatureDefinitionBase<PromptInfo, PromptArguments, PromptResponse, PromptDefinitionImpl>
            implements PromptManager.PromptDefinition {

        private String title;
        private final List<PromptArgument> arguments;
        private Map<MetaKey, Object> metadata = Map.of();

        PromptDefinitionImpl(String name) {
            super(name, PromptManagerImpl.this.serverNames, PromptManagerImpl.this.validateServerNames);
            this.arguments = new ArrayList<>();
        }

        @Override
        public PromptDefinition setTitle(String title) {
            this.title = title;
            return this;
        }

        @Override
        public PromptDefinition addArgument(String name, String title, String description, boolean required,
                String defaultValue) {
            arguments.add(new PromptArgument(name, title, description, required, defaultValue));
            return this;
        }

        @Override
        public PromptDefinition setMetadata(Map<MetaKey, Object> metadata) {
            this.metadata = metadata;
            return this;
        }

        @Override
        public PromptInfo register() {
            validate();
            PromptDefinitionInfo ret = new PromptDefinitionInfo(name, title, description, serverNames, fun, asyncFun,
                    runOnVirtualThread, arguments, metadata, icons, transportHints, notifyListChanged);
            List<FeatureKey> keys = FeatureKey.list(name, serverNames);
            registrationLock.lock();
            try {
                for (FeatureKey key : keys) {
                    if (prompts.containsKey(key)) {
                        throw promptWithNameAlreadyExists(name, key.serverName());
                    }
                }
                for (FeatureKey key : keys) {
                    prompts.put(key, ret);
                }
            } finally {
                registrationLock.unlock();
            }
            if (ret.notifyListChanged()) {
                notifyConnections(McpMethod.NOTIFICATIONS_PROMPTS_LIST_CHANGED, ret.serverNames());
            }
            return ret;
        }
    }

    class PromptDefinitionInfo extends FeatureManagerBase.FeatureDefinitionInfoBase<PromptArguments, PromptResponse>
            implements PromptManager.PromptInfo {

        private final String title;
        private final List<PromptArgument> arguments;
        private final Map<MetaKey, Object> metadata;
        private final Map<TransportHint, Object> transportHints;

        private PromptDefinitionInfo(String name, String title, String description, Set<String> serverNames,
                Function<PromptArguments, PromptResponse> fun,
                Function<PromptArguments, Uni<PromptResponse>> asyncFun, boolean runOnVirtualThread,
                List<PromptArgument> arguments, Map<MetaKey, Object> metadata, List<Icon> icons,
                Map<TransportHint, Object> transportHints, boolean notifyListChanged) {
            super(name, description, serverNames, fun, asyncFun, runOnVirtualThread, icons, notifyListChanged);
            this.title = title;
            this.arguments = List.copyOf(arguments);
            this.metadata = Map.copyOf(metadata);
            this.transportHints = Map.copyOf(transportHints);
        }

        @Override
        public String title() {
            return title;
        }

        @Override
        public List<PromptArgument> arguments() {
            return arguments;
        }

        @Override
        public Map<MetaKey, Object> metadata() {
            return metadata;
        }

        @Override
        public Map<TransportHint, Object> transportHints() {
            return transportHints;
        }

        @Override
        protected PromptArguments createArguments(ArgumentProviders argumentProviders) {
            Map<String, String> args = new HashMap<>();
            for (Entry<String, Object> e : argumentProviders.args().entrySet()) {
                // A JSON null is treated like a missing argument
                if (e.getValue() != null) {
                    args.put(e.getKey(), e.getValue().toString());
                }
            }
            for (PromptArgument a : arguments) {
                if (a.defaultValue() != null && !args.containsKey(a.name())) {
                    args.put(a.name(), a.defaultValue());
                }
            }
            return new PromptArgumentsImpl(argumentProviders, args,
                    log(Feature.PROMPT.toString().toLowerCase(Locale.ROOT) + ":" + name, name, argumentProviders));
        }

        @Override
        public JsonObject asJson() {
            JsonObject prompt = new JsonObject()
                    .put("name", name())
                    .put("description", description());
            if (title != null) {
                prompt.put("title", title);
            }
            JsonArray arguments = new JsonArray();
            for (PromptArgument a : this.arguments) {
                JsonObject arg = new JsonObject()
                        .put("name", a.name())
                        .put("description", a.description())
                        .put("required", a.required());
                if (a.title() != null) {
                    arg.put("title", a.title());
                }
                arguments.add(arg);
            }
            prompt.put("arguments", arguments);
            if (!metadata.isEmpty()) {
                JsonObject meta = new JsonObject();
                for (Map.Entry<MetaKey, Object> e : metadata.entrySet()) {
                    meta.put(e.getKey().toString(), e.getValue());
                }
                prompt.put("_meta", meta);
            }
            if (icons != null && !icons.isEmpty()) {
                prompt.put("icons", icons);
            }
            return prompt;
        }

    }

    static class PromptArgumentsImpl extends AbstractRequestFeatureArguments implements PromptArguments {

        private final Map<String, String> args;
        private final McpLog log;

        PromptArgumentsImpl(ArgumentProviders argProviders, Map<String, String> args, McpLog log) {
            super(argProviders);
            this.args = Map.copyOf(args);
            this.log = log;
        }

        @Override
        public McpLog log() {
            return log;
        }

        @Override
        public Map<String, String> args() {
            return args;
        }

    }

}
