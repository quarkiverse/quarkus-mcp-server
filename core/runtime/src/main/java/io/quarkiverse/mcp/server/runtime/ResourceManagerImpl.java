package io.quarkiverse.mcp.server.runtime;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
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

import io.quarkiverse.mcp.server.CacheControl;
import io.quarkiverse.mcp.server.Content;
import io.quarkiverse.mcp.server.Content.Annotations;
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
import io.quarkiverse.mcp.server.RequestUri;
import io.quarkiverse.mcp.server.ResourceContentsEncoder.ResourceContentsData;
import io.quarkiverse.mcp.server.ResourceFilter;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceManager.ResourceInfo;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.TransportHint;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig;
import io.quarkus.arc.All;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Vertx;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonObject;
import tools.jackson.databind.ObjectMapper;

@Singleton
public class ResourceManagerImpl extends FeatureManagerBase<ResourceResponse, ResourceInfo> implements ResourceManager {

    private static final Logger LOG = Logger.getLogger(ResourceManagerImpl.class);

    final ResourceTemplateManagerImpl resourceTemplateManager;

    final ConcurrentMap<FeatureKey, ResourceInfo> uriToResource;
    final Set<FeatureKey> resourceNames;

    final ResourceSubscriptions subscriptions;

    final List<ResourceFilter> filters;

    final Instance<IconsProvider> iconsProviders;

    ResourceManagerImpl(McpMetadata metadata,
            Vertx vertx,
            ObjectMapper mapper,
            ResourceTemplateManagerImpl resourceTemplateManager,
            ConnectionManager connectionManager,
            Instance<CurrentIdentityAssociation> currentIdentityAssociation,
            ServerRequests serverRequests,
            CancellationRequests cancellationRequests,
            ResourceSubscriptions subscriptions,
            @All List<ResourceFilter> filters,
            @Any Instance<IconsProvider> iconsProviders,
            McpServersRuntimeConfig config) {
        super(vertx, mapper, connectionManager, currentIdentityAssociation, serverRequests, cancellationRequests,
                config,
                metadata);
        this.resourceTemplateManager = resourceTemplateManager;
        this.uriToResource = new ConcurrentHashMap<>();
        this.resourceNames = Collections.synchronizedSet(new HashSet<>());
        this.subscriptions = subscriptions;
        for (FeatureMetadata<ResourceResponse> f : metadata.resources()) {
            ResourceMethod resourceMethod = new ResourceMethod(f, iconsProviders);
            for (String server : f.info().serverNames()) {
                this.uriToResource.put(new FeatureKey(f.info().uri(), server), resourceMethod);
                this.resourceNames.add(new FeatureKey(f.info().name(), server));
            }
        }
        this.filters = filters;
        this.iconsProviders = iconsProviders;
    }

    @Override
    Stream<ResourceInfo> infos() {
        return uriToResource.values().stream().distinct();
    }

    @Override
    Stream<ResourceInfo> filter(Stream<ResourceInfo> infos, FilterContext filterContext) {
        return infos.filter(r -> test(r, filterContext));
    }

    @Override
    protected McpMethod mcpListMethod() {
        return McpMethod.RESOURCES_LIST;
    }

    @Override
    public ResourceInfo getResource(String uri, String serverName) {
        return uriToResource.get(new FeatureKey(uri, serverName));
    }

    @Override
    public ResourceInfo getResource(String uri) {
        return findUniqueByName(uriToResource, uri, Feature.RESOURCE);
    }

    void subscribe(String uri, McpRequest mcpRequest, JsonObject message) {
        ResourceInfo info = getResource(uri, mcpRequest.serverName());
        if (info == null
                || !test(info, FilterContextImpl.of(McpMethod.RESOURCES_SUBSCRIBE, message, mcpRequest))) {
            throw notFound(uri, mcpRequest.protocolVersion());
        }
        subscriptions.subscribe(uri, mcpRequest.connection().id());
    }

    void unsubscribe(String uri, McpRequest mcpRequest, JsonObject message) {
        // Always remove the local subscription first. Removing a subscription leaks no resource data, and a
        // resource that became hidden after the subscription was created must not leave a stale subscription behind.
        unsubscribe(uri, mcpRequest.connection().id());
        ResourceInfo info = getResource(uri, mcpRequest.serverName());
        if (info == null
                || !test(info, FilterContextImpl.of(McpMethod.RESOURCES_UNSUBSCRIBE, message, mcpRequest))) {
            throw notFound(uri, mcpRequest.protocolVersion());
        }
    }

    SubscriptionFilter filterResourceSubscriptions(SubscriptionFilter filter, McpRequest mcpRequest, JsonObject message) {
        if (filter.resourceSubscriptions().isEmpty() || filters.isEmpty()) {
            return filter;
        }
        Set<String> visible = filter.resourceSubscriptions().stream()
                .filter(uri -> {
                    ResourceInfo info = getResource(uri, mcpRequest.serverName());
                    return info == null
                            || test(info, FilterContextImpl.of(McpMethod.SUBSCRIPTIONS_LISTEN, message, mcpRequest));
                })
                .collect(Collectors.toSet());
        if (visible.size() == filter.resourceSubscriptions().size()) {
            return filter;
        }
        return new SubscriptionFilter(filter.toolsListChanged(), filter.promptsListChanged(),
                filter.resourcesListChanged(), Set.copyOf(visible));
    }

    void unsubscribe(String uri, String connectionId) {
        subscriptions.unsubscribe(uri, connectionId);
    }

    @Override
    public ResourceDefinition newResource(String name) {
        return new ResourceDefinitionImpl(name);
    }

    private void sendUpdateNotifications(ResourceInfo resource) {
        String uri = resource.uri();
        JsonObject updated = Messages.newNotification(McpMethod.NOTIFICATIONS_RESOURCES_UPDATED.jsonRpcName(),
                new JsonObject().put("uri", uri));
        // Old protocol: resources/subscribe
        for (String connectionId : subscriptions.subscribers(uri)) {
            McpConnectionBase connection = connectionManager.get(connectionId);
            if (connection != null) {
                if (test(resource, FilterContextImpl.ofNotification(McpMethod.NOTIFICATIONS_RESOURCES_UPDATED, null,
                        connection))) {
                    connection.send(updated);
                }
            } else {
                unsubscribe(uri, connectionId);
            }
        }
        // New protocol: route through subscription filters
        for (McpConnectionBase c : connectionManager) {
            if (c.supportsSubscriptionsListen()
                    && test(resource, FilterContextImpl.ofNotification(McpMethod.NOTIFICATIONS_RESOURCES_UPDATED, null, c))) {
                c.sendNotification(updated, uri);
            }
        }
    }

    IllegalArgumentException resourceWithNameAlreadyExists(String name, String serverName) {
        return new IllegalArgumentException(
                "A resource with name [" + name + "] already exists for server configuration [" + serverName + "]");
    }

    IllegalArgumentException resourceWithUriAlreadyExists(String uri, String serverName) {
        return new IllegalArgumentException(
                "A resource with uri [" + uri + "] already exists for server configuration [" + serverName + "]");
    }

    @Override
    public ResourceInfo removeResource(String uri, String serverName) {
        FeatureKey key = new FeatureKey(uri, serverName);
        AtomicReference<ResourceInfo> removed = new AtomicReference<>();
        uriToResource.computeIfPresent(key, (k, value) -> {
            if (!value.isMethod()) {
                removed.set(value);
                resourceNames.remove(new FeatureKey(value.name(), serverName));
                if (shouldNotifyListChanged(value)) {
                    notifyConnections(McpMethod.NOTIFICATIONS_RESOURCES_LIST_CHANGED, Set.of(serverName));
                }
                return null;
            }
            return value;
        });
        return removed.get();
    }

    @Override
    public ResourceInfo removeResource(String uri) {
        AtomicReference<ResourceInfo> removed = new AtomicReference<>();
        uriToResource.entrySet().removeIf(e -> {
            if (e.getKey().name().equals(uri) && !e.getValue().isMethod()) {
                removed.set(e.getValue());
                resourceNames.remove(new FeatureKey(e.getValue().name(), e.getKey().serverName()));
                return true;
            }
            return false;
        });
        ResourceInfo removedResource = removed.get();
        if (removedResource != null && shouldNotifyListChanged(removedResource)) {
            notifyConnections(McpMethod.NOTIFICATIONS_RESOURCES_LIST_CHANGED, removedResource.serverNames());
        }
        return removedResource;
    }

    @Override
    public void notifyListChanged(Predicate<McpConnection> filter) {
        notifyConnections(McpMethod.NOTIFICATIONS_RESOURCES_LIST_CHANGED, Objects.requireNonNull(filter));
    }

    @SuppressWarnings("unchecked")
    @Override
    protected FeatureInvoker<ResourceResponse> getInvoker(String id, McpRequest mcpRequest, JsonObject message) {
        ResourceInfo resource = uriToResource.get(new FeatureKey(id, mcpRequest.serverName()));
        if (resource instanceof FeatureInvoker fi
                && test(resource, FilterContextImpl.of(McpMethod.RESOURCES_READ, message, mcpRequest))) {
            return fi;
        }
        return resourceTemplateManager.getInvoker(id, mcpRequest, message);
    }

    @Override
    protected Object wrapResult(FeatureInvoker<?> invoker, Object ret, FeatureMetadata<?> metadata,
            ArgumentProviders argProviders) {
        if (invoker instanceof ResourceMethod m
                && metadata.resultMapper() instanceof EncoderMapper) {
            // We need to wrap the returned value with ResourceContentsData
            // Supported variants are Uni<X>, List<X>, Uni<List<X>
            if (ret instanceof Uni<?> uni) {
                return uni.map(i -> {
                    if (i instanceof List<?> list) {
                        return list.stream().map(
                                e -> new ResourceContentsData<>(new RequestUri(argProviders.uri()), e, m))
                                .toList();
                    }
                    return new ResourceContentsData<>(new RequestUri(argProviders.uri()), i, m);
                });
            } else if (ret instanceof List<?> list) {
                return list.stream()
                        .map(e -> new ResourceContentsData<>(new RequestUri(argProviders.uri()), e, m))
                        .toList();
            }
            return new ResourceContentsData<>(new RequestUri(argProviders.uri()), ret, m);
        }
        return super.wrapResult(invoker, ret, metadata, argProviders);
    }

    @Override
    protected McpException notFound(String id, McpProtocolVersion version) {
        return new McpException("Resource not found: " + id,
                version.isStateless() ? JsonRpcErrorCodes.INVALID_PARAMS : JsonRpcErrorCodes.RESOURCE_NOT_FOUND,
                new JsonObject().put("uri", id));
    }

    private boolean test(ResourceInfo resource, FilterContext filterContext) {
        if (filters.isEmpty()) {
            return true;
        }
        for (ResourceFilter filter : filters) {
            try {
                if (!filter.test(resource, filterContext)) {
                    return false;
                }
            } catch (RuntimeException e) {
                LOG.errorf(e, "Unable to apply filter: %s", filter);
            }
        }
        return true;
    }

    class ResourceMethod extends FeatureMetadataInvoker<ResourceResponse> implements ResourceManager.ResourceInfo {

        private ResourceMethod(FeatureMetadata<ResourceResponse> metadata, Instance<IconsProvider> iconsProviders) {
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
        public String uri() {
            return metadata.info().uri();
        }

        @Override
        public String mimeType() {
            return metadata.info().mimeType();
        }

        @Override
        public OptionalInt size() {
            return metadata.info().size() > 0 ? OptionalInt.of(metadata.info().size()) : OptionalInt.empty();
        }

        @Override
        public Optional<Annotations> annotations() {
            return Optional.ofNullable(metadata.info().resourceAnnotations());
        }

        @Override
        public Optional<CacheControl> cacheControl() {
            return Optional.ofNullable(metadata.info().cacheControl());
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
        public JsonObject asJson() {
            JsonObject resource = metadata.asJson();
            if (iconsProvider != null) {
                try {
                    List<Icon> icons = iconsProvider.get(this);
                    resource.put("icons", icons);
                } catch (Exception e) {
                    LOG.errorf(e, "Unable to get icons for %s", name());
                }
            }
            return resource;
        }

        @Override
        public void sendUpdateAndForget() {
            ResourceManagerImpl.this.sendUpdateNotifications(this);
        }

    }

    class ResourceDefinitionInfo extends FeatureManagerBase.FeatureDefinitionInfoBase<ResourceArguments, ResourceResponse>
            implements ResourceManager.ResourceInfo {

        private final String title;
        private final String uri;
        private final String mimeType;
        private final int size;
        private final Content.Annotations annotations;
        private final CacheControl cacheControl;
        private final Map<MetaKey, Object> metadata;
        private final Map<TransportHint, Object> transportHints;

        private ResourceDefinitionInfo(String name, String title, String description, Set<String> serverNames,
                Function<ResourceArguments, ResourceResponse> fun,
                Function<ResourceArguments, Uni<ResourceResponse>> asyncFun, boolean runOnVirtualThread, String uri,
                String mimeType, int size, Content.Annotations annotations, CacheControl cacheControl,
                Map<MetaKey, Object> metadata, List<Icon> icons,
                Map<TransportHint, Object> transportHints, boolean notifyListChanged) {
            super(name, description, serverNames, fun, asyncFun, runOnVirtualThread, icons, notifyListChanged);
            this.title = title;
            this.uri = uri;
            this.mimeType = mimeType;
            this.size = size;
            this.annotations = annotations;
            this.cacheControl = cacheControl;
            this.metadata = Map.copyOf(metadata);
            this.transportHints = Map.copyOf(transportHints);
        }

        @Override
        public String title() {
            return title;
        }

        @Override
        public String uri() {
            return uri;
        }

        @Override
        public String mimeType() {
            return mimeType;
        }

        @Override
        public OptionalInt size() {
            return size > 0 ? OptionalInt.of(size) : OptionalInt.empty();
        }

        @Override
        public Optional<Annotations> annotations() {
            return Optional.ofNullable(annotations);
        }

        @Override
        public Optional<CacheControl> cacheControl() {
            return Optional.ofNullable(cacheControl);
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
        public JsonObject asJson() {
            JsonObject ret = new JsonObject().put("name", name())
                    .put("description", description())
                    .put("uri", uri);
            if (mimeType != null) {
                ret.put("mimeType", mimeType);
            }
            if (title != null) {
                ret.put("title", title);
            }
            if (size > 0) {
                ret.put("size", size);
            }
            if (annotations != null) {
                ret.put("annotations", annotations);
            }
            if (!metadata.isEmpty()) {
                JsonObject meta = new JsonObject();
                for (Map.Entry<MetaKey, Object> e : metadata.entrySet()) {
                    meta.put(e.getKey().toString(), e.getValue());
                }
                ret.put("_meta", meta);
            }
            if (icons != null && !icons.isEmpty()) {
                ret.put("icons", icons);
            }
            return ret;
        }

        @Override
        protected ResourceArguments createArguments(ArgumentProviders argumentProviders) {
            return new ResourceArgumentsImpl(
                    argumentProviders,
                    new RequestUri(argumentProviders.uri()),
                    log(Feature.RESOURCE.toString().toLowerCase(Locale.ROOT) + ":" + name, name, argumentProviders));
        }

        @Override
        public void sendUpdateAndForget() {
            ResourceManagerImpl.this.sendUpdateNotifications(this);
        }
    }

    static class ResourceArgumentsImpl extends AbstractRequestFeatureArguments implements ResourceArguments {

        private final RequestUri requestUri;
        private final McpLog log;

        ResourceArgumentsImpl(ArgumentProviders argProviders, RequestUri requestUri, McpLog log) {
            super(argProviders);
            this.requestUri = requestUri;
            this.log = log;
        }

        @Override
        public McpLog log() {
            return log;
        }

        @Override
        public RequestUri requestUri() {
            return requestUri;
        }

    }

    class ResourceDefinitionImpl extends
            FeatureManagerBase.FeatureDefinitionBase<ResourceInfo, ResourceArguments, ResourceResponse, ResourceDefinitionImpl>
            implements ResourceManager.ResourceDefinition {

        private String title;
        private String uri;
        private String mimeType;
        private int size = -1;
        private Content.Annotations annotations;
        private CacheControl cacheControl;
        private Map<MetaKey, Object> metadata = Map.of();

        ResourceDefinitionImpl(String name) {
            super(name, ResourceManagerImpl.this.serverNames, ResourceManagerImpl.this.validateServerNames);
        }

        @Override
        public ResourceDefinition setTitle(String title) {
            this.title = title;
            return this;
        }

        @Override
        public ResourceDefinition setUri(String uri) {
            this.uri = Objects.requireNonNull(uri);
            return this;
        }

        @Override
        public ResourceDefinition setMimeType(String mimeType) {
            this.mimeType = mimeType;
            return this;
        }

        @Override
        public ResourceDefinition setSize(int size) {
            this.size = size;
            return this;
        }

        @Override
        public ResourceDefinition setAnnotations(Annotations annotations) {
            this.annotations = annotations;
            return this;
        }

        @Override
        public ResourceDefinition setMetadata(Map<MetaKey, Object> metadata) {
            this.metadata = metadata;
            return this;
        }

        @Override
        public ResourceDefinition setCacheControl(CacheControl cacheControl) {
            this.cacheControl = cacheControl;
            return this;
        }

        @Override
        public ResourceInfo register() {
            validate();
            if (uri == null) {
                throw new IllegalStateException("uri must be set");
            }
            ResourceDefinitionInfo ret = new ResourceDefinitionInfo(name, title, description, serverNames, fun, asyncFun,
                    runOnVirtualThread, uri, mimeType, size, annotations, cacheControl, metadata, icons, transportHints,
                    notifyListChanged);
            List<FeatureKey> nameKeys = FeatureKey.list(name, serverNames);
            List<FeatureKey> uriKeys = FeatureKey.list(uri, serverNames);
            registrationLock.lock();
            try {
                for (FeatureKey nameKey : nameKeys) {
                    if (resourceNames.contains(nameKey)) {
                        throw resourceWithNameAlreadyExists(name, nameKey.serverName());
                    }
                }
                for (FeatureKey uriKey : uriKeys) {
                    if (uriToResource.containsKey(uriKey)) {
                        throw resourceWithUriAlreadyExists(uri, uriKey.serverName());
                    }
                }
                for (int i = 0; i < nameKeys.size(); i++) {
                    resourceNames.add(nameKeys.get(i));
                    uriToResource.put(uriKeys.get(i), ret);
                }
            } finally {
                registrationLock.unlock();
            }
            if (ret.notifyListChanged()) {
                notifyConnections(McpMethod.NOTIFICATIONS_RESOURCES_LIST_CHANGED, ret.serverNames());
            }
            return ret;
        }
    }

}
