package io.quarkiverse.mcp.server.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Singleton;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.databind.ObjectMapper;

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
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.ResourceTemplateFilter;
import io.quarkiverse.mcp.server.ResourceTemplateManager;
import io.quarkiverse.mcp.server.ResourceTemplateManager.ResourceTemplateInfo;
import io.quarkiverse.mcp.server.TransportHint;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig;
import io.quarkus.arc.All;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Vertx;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonObject;

@Singleton
public class ResourceTemplateManagerImpl extends FeatureManagerBase<ResourceResponse, ResourceTemplateInfo>
        implements ResourceTemplateManager {

    private static final Logger LOG = Logger.getLogger(ResourceTemplateManagerImpl.class);

    /**
     * Matches a variable in a URI template. Only applied to templates declared by the application, never to a URI
     * received from a client.
     */
    private static final Pattern TEMPLATE_VARIABLE = Pattern.compile("\\{(\\w+)\\}");

    final ConcurrentMap<FeatureKey, ResourceTemplateMetadata> templates;

    final List<ResourceTemplateFilter> filters;

    final Instance<IconsProvider> iconsProviders;

    ResourceTemplateManagerImpl(McpMetadata metadata,
            Vertx vertx,
            ObjectMapper mapper,
            ConnectionManager connectionManager,
            Instance<CurrentIdentityAssociation> currentIdentityAssociation,
            ServerRequests serverRequests,
            CancellationRequests cancellationRequests,
            @All List<ResourceTemplateFilter> filters,
            @Any Instance<IconsProvider> iconsProviders,
            McpServersRuntimeConfig config) {
        super(vertx, mapper, connectionManager, currentIdentityAssociation, serverRequests, cancellationRequests,
                config,
                metadata);
        this.templates = new ConcurrentHashMap<>();
        for (FeatureMetadata<ResourceResponse> fm : metadata.resourceTemplates()) {
            ResourceTemplateMethod templateMethod = new ResourceTemplateMethod(fm, iconsProviders);
            ResourceTemplateMetadata templateMetadata = new ResourceTemplateMetadata(
                    createMatcherFromUriTemplate(fm.info().uri()), templateMethod);
            for (String server : fm.info().serverNames()) {
                this.templates.put(new FeatureKey(fm.info().name(), server), templateMetadata);
            }
        }
        this.filters = filters;
        this.iconsProviders = iconsProviders;
    }

    @Override
    Stream<ResourceTemplateInfo> infos() {
        return templates.values().stream().map(ResourceTemplateMetadata::info).distinct();
    }

    @Override
    Stream<ResourceTemplateInfo> filter(Stream<ResourceTemplateInfo> infos, FilterContext filterContext) {
        return infos.filter(rt -> test(rt, filterContext));
    }

    @Override
    protected McpMethod mcpListMethod() {
        return McpMethod.RESOURCE_TEMPLATES_LIST;
    }

    @Override
    public ResourceTemplateInfo getResourceTemplate(String name, String serverName) {
        ResourceTemplateMetadata metadata = templates
                .get(new FeatureKey(name, serverName));
        return metadata != null ? metadata.info() : null;
    }

    @Override
    public ResourceTemplateInfo getResourceTemplate(String name) {
        Objects.requireNonNull(name);
        List<ResourceTemplateInfo> matches = templates.entrySet().stream()
                .filter(e -> e.getKey().name().equals(name))
                .map(e -> e.getValue().info())
                .distinct()
                .toList();
        if (matches.size() > 1) {
            throw new IllegalStateException(
                    "Multiple resource templates with name [%s] found on different servers; use the variant that accepts a server name"
                            .formatted(name));
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    @Override
    public ResourceTemplateDefinition newResourceTemplate(String name) {
        return new ResourceTemplateDefinitionImpl(name);
    }

    @Override
    public ResourceTemplateInfo removeResourceTemplate(String name, String serverName) {
        FeatureKey key = new FeatureKey(name, serverName);
        AtomicReference<ResourceTemplateInfo> removed = new AtomicReference<>();
        templates.computeIfPresent(key, (k, value) -> {
            if (!value.info().isMethod()) {
                removed.set(value.info());
                if (shouldNotifyListChanged(value.info())) {
                    notifyConnections(McpMethod.NOTIFICATIONS_RESOURCES_LIST_CHANGED, Set.of(serverName));
                }
                return null;
            }
            return value;
        });
        return removed.get();
    }

    @Override
    public ResourceTemplateInfo removeResourceTemplate(String name) {
        AtomicReference<ResourceTemplateInfo> removed = new AtomicReference<>();
        templates.entrySet().removeIf(e -> {
            if (e.getKey().name().equals(name) && !e.getValue().info().isMethod()) {
                removed.set(e.getValue().info());
                return true;
            }
            return false;
        });
        ResourceTemplateInfo removedTemplate = removed.get();
        if (removedTemplate != null && shouldNotifyListChanged(removedTemplate)) {
            notifyConnections(McpMethod.NOTIFICATIONS_RESOURCES_LIST_CHANGED, removedTemplate.serverNames());
        }
        return removedTemplate;
    }

    @Override
    public void notifyListChanged(Predicate<McpConnection> filter) {
        notifyConnections(McpMethod.NOTIFICATIONS_RESOURCES_LIST_CHANGED, Objects.requireNonNull(filter));
    }

    private VariableMatcher getVariableMatcher(String name, String serverName) {
        return templates.get(new FeatureKey(name, serverName)).variableMatcher();
    }

    @SuppressWarnings("unchecked")
    @Override
    protected FeatureInvoker<ResourceResponse> getInvoker(String id, McpRequest mcpRequest, JsonObject message) {
        // This method is used by ResourceManager during "resources/read" - the id is a URI
        // We need to iterate over all templates and find the matching URI template for the given server
        ResourceTemplateInfo found = findMatching(id, mcpRequest.serverName());
        if (found instanceof FeatureInvoker fi
                && test(found, FilterContextImpl.of(McpMethod.RESOURCES_READ, message, mcpRequest))) {
            return fi;
        }
        return null;
    }

    /**
     * Finds a matching template across all servers. Used by transport-level logic that does not have server context.
     */
    public ResourceTemplateInfo findMatching(String uri) {
        List<ResourceTemplateInfo> matching = new ArrayList<>();
        for (Map.Entry<FeatureKey, ResourceTemplateMetadata> e : templates.entrySet()) {
            if (e.getValue().variableMatcher().matches(uri)) {
                matching.add(e.getValue().info());
            }
        }
        // Deduplicate (same info may appear under multiple server keys)
        matching = matching.stream().distinct().toList();
        if (matching.isEmpty()) {
            return null;
        } else if (matching.size() > 1) {
            throw new McpException("Multiple resource templates match uri %s [%s]".formatted(uri,
                    matching.stream().map(ResourceTemplateInfo::name).toList()), JsonRpcErrorCodes.INTERNAL_ERROR);
        } else {
            return matching.get(0);
        }
    }

    public ResourceTemplateInfo findMatching(String uri, String serverName) {
        List<ResourceTemplateInfo> matching = new ArrayList<>();
        for (Map.Entry<FeatureKey, ResourceTemplateMetadata> e : templates.entrySet()) {
            if (e.getKey().serverName().equals(serverName) && e.getValue().variableMatcher().matches(uri)) {
                matching.add(e.getValue().info());
            }
        }
        if (matching.isEmpty()) {
            return null;
        } else if (matching.size() > 1) {
            throw new McpException("Multiple resource templates match uri %s [%s]".formatted(uri,
                    matching.stream().map(ResourceTemplateInfo::name).toList()), JsonRpcErrorCodes.INTERNAL_ERROR);
        } else {
            return matching.get(0);
        }
    }

    private boolean test(ResourceTemplateInfo resourceTemplate, FilterContext filterContext) {
        if (filters.isEmpty()) {
            return true;
        }
        for (ResourceTemplateFilter filter : filters) {
            try {
                if (!filter.test(resourceTemplate, filterContext)) {
                    return false;
                }
            } catch (RuntimeException e) {
                LOG.errorf(e, "Unable to apply filter: %s", filter);
            }
        }
        return true;
    }

    record ResourceTemplateMetadata(VariableMatcher variableMatcher, ResourceTemplateInfo info) {
    }

    IllegalArgumentException resourceTemplateWithNameAlreadyExists(String name, String serverName) {
        return new IllegalArgumentException(
                "A resource template with name [" + name + "] already exists for server configuration [" + serverName + "]");
    }

    @Override
    protected McpException notFound(String id, McpProtocolVersion version) {
        return new McpException("Resource not found: " + id,
                version.isStateless() ? JsonRpcErrorCodes.INVALID_PARAMS : JsonRpcErrorCodes.RESOURCE_NOT_FOUND,
                new JsonObject().put("uri", id));
    }

    @Override
    protected Object[] prepareArguments(FeatureMetadata<?> metadata, ArgumentProviders argProviders) throws McpException {
        // Use variable matching to extract method arguments
        Map<String, Object> matchedVariables = getVariableMatcher(metadata.info().name(), argProviders.serverName())
                .matchVariables(argProviders.uri()).entrySet().stream()
                .collect(Collectors.toMap(Entry::getKey, e -> e.getValue().toString()));
        argProviders = new ArgumentProviders(argProviders.rawMessage(),
                matchedVariables, argProviders.connection(), argProviders.requestId(), argProviders.uri(),
                argProviders.sender(), argProviders.progressToken(), serverRequests, argProviders.serverName(),
                cancellationRequests, argProviders.mcpTracing());
        return super.prepareArguments(metadata, argProviders);
    }

    /**
     * Splits the given URI template into a literal prefix and a list of variables, each paired with the literal that
     * follows it. The result matches a URI by plain string scanning; see {@link VariableMatcher}.
     *
     * @throws IllegalArgumentException if two variables are not separated by a literal
     */
    public static VariableMatcher createMatcherFromUriTemplate(String uriTemplate) {
        List<String> literals = new ArrayList<>();
        List<String> variables = new ArrayList<>();
        Matcher m = TEMPLATE_VARIABLE.matcher(uriTemplate);
        int last = 0;
        while (m.find()) {
            if (m.start() == last && !variables.isEmpty()) {
                // Without a separating literal the split between the two values would be arbitrary
                throw new IllegalArgumentException(
                        "Adjacent variables must be separated by a literal in URI template: " + uriTemplate);
            }
            // literals.get(i) is the literal that precedes variables.get(i)
            literals.add(uriTemplate.substring(last, m.start()));
            variables.add(m.group(1));
            last = m.end();
        }
        // The literal that follows the last variable, empty if the template ends with a variable
        String tail = uriTemplate.substring(last);

        String prefix = literals.isEmpty() ? tail : literals.get(0);
        List<TemplateVariable> templateVariables = new ArrayList<>(variables.size());
        for (int i = 0; i < variables.size(); i++) {
            // The literal preceding the next variable is the one that terminates this variable
            String following = i == variables.size() - 1 ? tail : literals.get(i + 1);
            templateVariables.add(new TemplateVariable(variables.get(i), following));
        }
        return new VariableMatcher(prefix, List.copyOf(templateVariables), List.copyOf(variables));
    }

    @Override
    protected Object wrapResult(FeatureInvoker<?> invoker, Object ret, FeatureMetadata<?> metadata,
            ArgumentProviders argProviders) {
        if (ret == null) {
            throw notFound(argProviders.uri(), argProviders.connection().initialRequest().protocolVersion());
        }
        if (invoker instanceof ResourceTemplateMethod m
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

    /**
     * A variable of a URI template, together with the literal that terminates it. The literal is empty only for a
     * variable that ends the template.
     */
    public record TemplateVariable(String name, String followingLiteral) {
    }

    /**
     * Matches a URI against a URI template.
     * <p>
     * The URI is scanned left to right and each variable is terminated by the literal that follows it, so the match
     * takes a single pass and the work is proportional to the length of the URI. A variable must not be empty and,
     * as before, must not span a {@code /}.
     * <p>
     * A variable followed by another variable ends at the <em>first</em> occurrence of its terminating literal, while
     * the last variable extends to the end of the URI, the terminating literal being anchored at the end. So
     * {@code file:///{name}.txt} still binds {@code name} to {@code my.nested.name} for
     * {@code file:///my.nested.name.txt}, whereas {@code file:///{a}-{b}} binds {@code a} to {@code alpha} rather than
     * {@code alpha-bravo} for {@code file:///alpha-bravo-charlie}.
     * <p>
     * This replaces an earlier implementation that compiled the template into a regular expression. There, a template
     * with several variables separated by a literal other than {@code /}, such as {@code file:///{a}-{b}-{c}-{d}-{e}},
     * produced a pattern in which every variable could end at any separator. A URI that ultimately did not match forced
     * the engine to try all of those splits, which grows polynomially with the length of the URI; a few hundred
     * characters were enough to occupy a thread for seconds, so a client could stall the server with a single
     * {@code resources/read}. Committing to the first occurrence of the terminating literal removes the backtracking
     * altogether.
     */
    public record VariableMatcher(String prefix, List<TemplateVariable> templateVariables, List<String> variables) {

        boolean matches(String uri) {
            return match(uri, null);
        }

        Map<String, String> matchVariables(String uri) {
            Map<String, String> matched = new HashMap<>();
            if (!match(uri, matched)) {
                matched.clear();
            }
            return matched;
        }

        /**
         * @param matched if not {@code null}, the matched values are put into this map; the contents are undefined
         *        unless the method returns {@code true}
         * @return {@code true} if the URI matches the template
         */
        private boolean match(String uri, Map<String, String> matched) {
            if (uri == null || !uri.startsWith(prefix)) {
                return false;
            }
            int pos = prefix.length();
            if (templateVariables.isEmpty()) {
                // A template without variables only matches the literal itself
                return pos == uri.length();
            }
            for (int i = 0; i < templateVariables.size(); i++) {
                TemplateVariable variable = templateVariables.get(i);
                String literal = variable.followingLiteral();
                int valueEnd;
                if (i == templateVariables.size() - 1) {
                    // The last variable extends to the end of the URI
                    valueEnd = uri.length() - literal.length();
                    if (valueEnd < pos || !uri.startsWith(literal, valueEnd)) {
                        return false;
                    }
                } else {
                    // Start at pos + 1 so that the value is never empty
                    valueEnd = uri.indexOf(literal, pos + 1);
                    if (valueEnd < 0) {
                        return false;
                    }
                }
                if (valueEnd <= pos || uri.lastIndexOf('/', valueEnd - 1) >= pos) {
                    // The value is empty, or it spans a '/'
                    return false;
                }
                if (matched != null) {
                    matched.put(variable.name(), uri.substring(pos, valueEnd));
                }
                pos = valueEnd + literal.length();
            }
            return pos == uri.length();
        }

    }

    class ResourceTemplateMethod extends FeatureMetadataInvoker<ResourceResponse>
            implements ResourceTemplateManager.ResourceTemplateInfo {

        private ResourceTemplateMethod(FeatureMetadata<ResourceResponse> metadata, Instance<IconsProvider> iconsProviders) {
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
        public String uriTemplate() {
            return metadata.info().uri();
        }

        @Override
        public String mimeType() {
            return metadata.info().mimeType();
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
            JsonObject resourceTemplate = metadata.asJson();
            if (iconsProvider != null) {
                try {
                    List<Icon> icons = iconsProvider.get(this);
                    resourceTemplate.put("icons", icons);
                } catch (Exception e) {
                    LOG.errorf(e, "Unable to get icons for %s", name());
                }
            }
            return resourceTemplate;
        }

    }

    class ResourceTemplateDefinitionInfo
            extends FeatureManagerBase.FeatureDefinitionInfoBase<ResourceTemplateArguments, ResourceResponse>
            implements ResourceTemplateManager.ResourceTemplateInfo {

        private final String title;
        private final String uriTemplate;
        private final String mimeType;
        private final Content.Annotations annotations;
        private final CacheControl cacheControl;
        private final Map<MetaKey, Object> metadata;
        private final Map<TransportHint, Object> transportHints;

        private ResourceTemplateDefinitionInfo(String name, String title, String description, Set<String> serverNames,
                Function<ResourceTemplateArguments, ResourceResponse> fun,
                Function<ResourceTemplateArguments, Uni<ResourceResponse>> asyncFun, boolean runOnVirtualThread, String uri,
                String mimeType, Content.Annotations annotations, CacheControl cacheControl, Map<MetaKey, Object> metadata,
                List<Icon> icons,
                Map<TransportHint, Object> transportHints, boolean notifyListChanged) {
            super(name, description, serverNames, fun, asyncFun, runOnVirtualThread, icons, notifyListChanged);
            this.title = title;
            this.uriTemplate = uri;
            this.mimeType = mimeType;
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
        public String uriTemplate() {
            return uriTemplate;
        }

        @Override
        public String mimeType() {
            return mimeType;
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
                    .put("uriTemplate", uriTemplate());
            if (mimeType != null) {
                ret.put("mimeType", mimeType);
            }
            if (title != null) {
                ret.put("title", title);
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
        protected ResourceTemplateArguments createArguments(ArgumentProviders argumentProviders) {
            // Use variable matching to extract method arguments
            Map<String, String> matchedVariables = getVariableMatcher(name, argumentProviders.serverName())
                    .matchVariables(argumentProviders.uri());
            return new ResourceTemplateArgumentsImpl(argumentProviders,
                    matchedVariables,
                    new RequestUri(argumentProviders.uri()),
                    log(Feature.RESOURCE_TEMPLATE.toString().toLowerCase(Locale.ROOT) + ":" + name, name, argumentProviders));
        }

    }

    static class ResourceTemplateArgumentsImpl extends AbstractRequestFeatureArguments implements ResourceTemplateArguments {

        private final Map<String, String> args;
        private final RequestUri requestUri;
        private final McpLog log;

        ResourceTemplateArgumentsImpl(ArgumentProviders argProviders, Map<String, String> args, RequestUri requestUri,
                McpLog log) {
            super(argProviders);
            this.args = Map.copyOf(args);
            this.requestUri = requestUri;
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

        @Override
        public RequestUri requestUri() {
            return requestUri;
        }

    }

    class ResourceTemplateDefinitionImpl extends
            FeatureManagerBase.FeatureDefinitionBase<ResourceTemplateInfo, ResourceTemplateArguments, ResourceResponse, ResourceTemplateDefinitionImpl>
            implements ResourceTemplateManager.ResourceTemplateDefinition {

        private String title;
        private String uriTemplate;
        private String mimeType;
        private Annotations annotations;
        private CacheControl cacheControl;
        private Map<MetaKey, Object> metadata = Map.of();

        ResourceTemplateDefinitionImpl(String name) {
            super(name, ResourceTemplateManagerImpl.this.serverNames, ResourceTemplateManagerImpl.this.validateServerNames);
        }

        @Override
        public ResourceTemplateDefinition setTitle(String title) {
            this.title = title;
            return this;
        }

        @Override
        public ResourceTemplateDefinition setUriTemplate(String uriTemplate) {
            this.uriTemplate = Objects.requireNonNull(uriTemplate);
            return this;
        }

        @Override
        public ResourceTemplateDefinition setMimeType(String mimeType) {
            this.mimeType = mimeType;
            return this;
        }

        @Override
        public ResourceTemplateDefinition setAnnotations(Annotations annotations) {
            this.annotations = annotations;
            return this;
        }

        @Override
        public ResourceTemplateDefinition setMetadata(Map<MetaKey, Object> metadata) {
            this.metadata = metadata;
            return this;
        }

        @Override
        public ResourceTemplateDefinition setCacheControl(CacheControl cacheControl) {
            this.cacheControl = cacheControl;
            return this;
        }

        @Override
        public ResourceTemplateInfo register() {
            validate();
            if (uriTemplate == null) {
                throw new IllegalStateException("uriTemplate must be set");
            }
            ResourceTemplateDefinitionInfo ret = new ResourceTemplateDefinitionInfo(name, title, description, serverNames,
                    fun, asyncFun, runOnVirtualThread, uriTemplate, mimeType, annotations, cacheControl, metadata, icons,
                    transportHints, notifyListChanged);
            VariableMatcher variableMatcher = createMatcherFromUriTemplate(uriTemplate);
            ResourceTemplateMetadata templateMetadata = new ResourceTemplateMetadata(variableMatcher, ret);
            List<FeatureKey> keys = FeatureKey.list(name, serverNames);
            registrationLock.lock();
            try {
                for (FeatureKey key : keys) {
                    if (templates.containsKey(key)) {
                        throw resourceTemplateWithNameAlreadyExists(name, key.serverName());
                    }
                }
                for (FeatureKey key : keys) {
                    templates.put(key, templateMetadata);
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
