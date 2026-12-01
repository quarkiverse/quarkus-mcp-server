package io.quarkiverse.mcp.server.runtime;

import static io.quarkiverse.mcp.server.runtime.Messages.getParams;
import static io.quarkiverse.mcp.server.runtime.Messages.getProgressToken;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.invoke.Invoker;

import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.Cancellation;
import io.quarkiverse.mcp.server.DefaultValueConverter;
import io.quarkiverse.mcp.server.Elicitation;
import io.quarkiverse.mcp.server.ExecutionModel;
import io.quarkiverse.mcp.server.Feature;
import io.quarkiverse.mcp.server.FeatureArgumentProvider;
import io.quarkiverse.mcp.server.FeatureManager;
import io.quarkiverse.mcp.server.FeatureManager.FeatureInfo;
import io.quarkiverse.mcp.server.FilterContext;
import io.quarkiverse.mcp.server.Icon;
import io.quarkiverse.mcp.server.IconsProvider;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.McpLog;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.Meta;
import io.quarkiverse.mcp.server.Progress;
import io.quarkiverse.mcp.server.RawMessage;
import io.quarkiverse.mcp.server.RequestId;
import io.quarkiverse.mcp.server.RequestUri;
import io.quarkiverse.mcp.server.Roots;
import io.quarkiverse.mcp.server.Sampling;
import io.quarkiverse.mcp.server.TransportHint;
import io.quarkiverse.mcp.server.runtime.ResultMappers.Result;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig.AutoListChangedStrategy;
import io.quarkiverse.mcp.server.runtime.config.McpServersRuntimeConfig.InvalidServerNameStrategy;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaCancellationAdapter;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaMcpRequestAdapter;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaProgressAdapter;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.quarkus.virtual.threads.VirtualThreadsRecorder;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;

public abstract class FeatureManagerBase<RESULT, INFO extends FeatureManager.FeatureInfo> {

    private static final Logger LOG = Logger.getLogger(FeatureManagerBase.class);

    protected final Vertx vertx;

    protected final ObjectMapper mapper;

    protected final ConnectionManager connectionManager;

    protected final ConcurrentMap<String, Logger> loggers;

    protected final CurrentIdentityAssociation currentIdentityAssociation;

    // the set of all known server names; used to validate/expand server bindings during programmatic registration
    protected final Set<String> serverNames;

    // whether the server name should be validated during programmatic registration (InvalidServerNameStrategy.FAIL)
    protected final boolean validateServerNames;

    // determines which connections receive the automatic list_changed notification on register/remove
    protected final AutoListChangedStrategy autoListChangedStrategy;

    // used to ensure atomic registration of features across multiple server keys
    protected final Lock registrationLock = new ReentrantLock();

    final ServerRequests serverRequests;

    final CancellationRequests cancellationRequests;

    final McpTracing mcpTracing;

    // cache of resolved custom argument providers, keyed by the FeatureArgumentProvider implementation class
    private final ConcurrentMap<Class<?>, FeatureArgumentProvider<?>> argumentProviders = new ConcurrentHashMap<>();

    protected FeatureManagerBase(Vertx vertx, ObjectMapper mapper, ConnectionManager connectionManager,
            Instance<CurrentIdentityAssociation> currentIdentityAssociation, ServerRequests serverRequests,
            CancellationRequests cancellationRequests, McpServersRuntimeConfig config, McpMetadata metadata) {
        this.vertx = vertx;
        this.mapper = mapper;
        this.connectionManager = connectionManager;
        this.loggers = new ConcurrentHashMap<>();
        this.currentIdentityAssociation = currentIdentityAssociation.isResolvable() ? currentIdentityAssociation.get() : null;
        this.serverRequests = serverRequests;
        this.cancellationRequests = cancellationRequests;
        this.serverNames = metadata.serverNames();
        this.validateServerNames = config.invalidServerNameStrategy() == InvalidServerNameStrategy.FAIL;
        this.autoListChangedStrategy = config.autoListChangedStrategy();
        jakarta.enterprise.inject.Instance<McpTracing> mcpTracingInstance = Arc.container().select(McpTracing.class);
        this.mcpTracing = mcpTracingInstance.isResolvable() ? mcpTracingInstance.get() : null;
    }

    public Future<RESULT> execute(String id, FeatureExecutionContext executionContext) throws McpException {
        FeatureInvoker<RESULT> invoker = getInvoker(id, executionContext.mcpRequest(), executionContext.message());
        if (invoker != null) {
            return execute(invoker.executionModel(), new Callable<Uni<RESULT>>() {
                @Override
                public Uni<RESULT> call() throws Exception {
                    Uni<RESULT> ret = invoker.beforeCall(executionContext)
                            .chain(args -> {
                                ArgumentProviders p = executionContext.argumentProviders();
                                if (p == null) {
                                    p = argProviders(executionContext.message(), executionContext.mcpRequest(), args);
                                }
                                return invoker.call(p);
                            });
                    if (transformsExecutionFailure()) {
                        return ret.onItemOrFailure().transformToUni((r, f) -> {
                            if (f == null) {
                                return invoker.afterCall(executionContext, r);
                            } else {
                                return transformExecutionFailure(f)
                                        .chain(result -> invoker.afterCall(executionContext, result));
                            }
                        });
                    } else {
                        return ret.chain(result -> invoker.afterCall(executionContext, result));
                    }
                }
            });
        }
        throw notFound(id, executionContext.mcpRequest().protocolVersion());
    }

    protected boolean transformsExecutionFailure() {
        return false;
    }

    protected Uni<RESULT> transformExecutionFailure(Throwable failure) {
        return Uni.createFrom().failure(failure);
    }

    protected JsonObject getArguments(JsonObject message) {
        JsonObject params = getParams(message);
        return params != null ? Messages.getArguments(params) : null;
    }

    protected ArgumentProviders argProviders(JsonObject message, McpRequest mcpRequest, JsonObject arguments) {
        Object id = Messages.getId(message);
        Map<String, Object> args = arguments != null ? arguments.getMap() : new HashMap<>();
        return new ArgumentProviders(message, args, mcpRequest.connection(), id, null,
                mcpRequest.sender(), getProgressToken(message), serverRequests, mcpRequest.serverName(),
                cancellationRequests, mcpTracing);
    }

    record FeatureExecutionContext(JsonObject message, McpRequest mcpRequest, ArgumentProviders argumentProviders) {

        public FeatureExecutionContext(JsonObject message, McpRequest mcpRequest) {
            this(message, mcpRequest, null);
        }

        FeatureExecutionContext {
            if (message == null) {
                throw new IllegalArgumentException("message must not be null");
            }
            if (mcpRequest == null) {
                throw new IllegalArgumentException("mcpRequest must not be null");
            }
        }

    }

    protected Object wrapResult(FeatureInvoker<?> invoker, Object ret, FeatureMetadata<?> metadata,
            ArgumentProviders argProviders) {
        return ret;
    }

    public Iterator<INFO> iterator() {
        return infos().sorted().iterator();
    }

    protected McpMethod mcpListMethod() {
        throw new UnsupportedOperationException();
    }

    public Page<INFO> fetchPage(McpRequest mcpRequest, Cursor cursor, int pageSize, JsonObject message) {
        FilterContextImpl filterContext = FilterContextImpl.of(mcpListMethod(), message, mcpRequest);
        if (pageSize <= 0) {
            // Pagination is disabled
            return new Page<>(infosForRequest(filterContext).sorted().toList(), true);
        }
        long count = infosForRequest(filterContext).count();
        if (count == 0) {
            return Page.empty();
        }
        if (count <= pageSize && cursor.isInitial()) {
            // Pagination is not needed for the initial request
            return new Page<>(infosForRequest(filterContext).sorted().toList(), true);
        }
        List<INFO> result = infosForRequest(filterContext)
                .filter(r -> {
                    if (r.createdAt().isAfter(cursor.createdAt())
                            && r.createdAt().isBefore(cursor.snapshotTimestamp())) {
                        return true;
                    }
                    LOG.debugf("Skip %s [%s] for %s", r.getClass().getSimpleName(), r.name(), cursor);
                    return false;
                })
                .sorted()
                // (pageSize + 1) so that we know if a next page exists
                .limit(pageSize + 1)
                .toList();
        if (result.size() > pageSize) {
            return new Page<>(result.subList(0, result.size() - 1), false);
        }
        return new Page<>(result, true);
    }

    Stream<INFO> infosForRequest(FilterContextImpl filterContext) {
        return filter(infos().filter(i -> matchesServer(i, filterContext.mcpRequest)), filterContext);
    }

    /**
     *
     * @return the stream of all infos
     */
    abstract Stream<INFO> infos();

    Stream<INFO> filter(Stream<INFO> infos, FilterContext filterContext) {
        return infos;
    }

    boolean hasInfos(FilterContextImpl filterContext) {
        return infosForRequest(filterContext).count() > 0;
    }

    protected boolean matchesServer(INFO info, McpRequest mcpRequest) {
        return info.serverNames().contains(mcpRequest.serverName());
    }

    protected Object[] prepareArguments(FeatureMetadata<?> metadata, ArgumentProviders argProviders) throws McpException {
        if (metadata.info().arguments().isEmpty()) {
            return new Object[0];
        }
        Object[] ret = new Object[metadata.info().arguments().size()];
        int idx = 0;
        for (FeatureArgument arg : metadata.info().arguments()) {
            ret[idx] = switch (arg.provider()) {
                case MCP_CONNECTION -> argProviders.connection();
                case REQUEST_ID -> new RequestId(argProviders.requestId());
                case REQUEST_URI -> new RequestUri(argProviders.uri());
                case MCP_LOG -> log(logKey(metadata), metadata.info().declaringClassName(), argProviders);
                case PROGRESS -> ProgressImpl.from(argProviders);
                case ROOTS -> RootsImpl.from(argProviders);
                case SAMPLING -> SamplingImpl.from(argProviders);
                case CANCELLATION -> CancellationImpl.from(argProviders);
                case RAW_MESSAGE -> RawMessageImpl.from(argProviders);
                case COMPLETE_CONTEXT -> CompleteContextImpl.from(argProviders);
                case META -> MetaImpl.from(Messages.getParams(argProviders.rawMessage()));
                case ELICITATION -> ElicitationImpl.from(argProviders);
                case MCPJAVA_PROGRESS -> McpJavaProgressAdapter.from(argProviders);
                case MCPJAVA_CANCELLATION -> McpJavaCancellationAdapter.from(argProviders);
                case MCPJAVA_MCP_REQUEST -> McpJavaMcpRequestAdapter.from(argProviders);
                case MCPJAVA_COMPLETION_CONTEXT -> CompleteContextImpl.from(argProviders);
                case CUSTOM -> resolveCustomArgument(metadata, arg, argProviders);
                case PARAMS -> handleParam(metadata, argProviders.serverName(), arg, argProviders.getArg(arg.name()));
                default -> throw new IllegalArgumentException("Unexpected argument provider: " + arg.provider());
            };
            idx++;
        }
        return ret;
    }

    private Object resolveCustomArgument(FeatureMetadata<?> metadata, FeatureArgument arg, ArgumentProviders argProviders) {
        FeatureArgumentProvider<?> provider = argumentProvider(arg.providerClass());
        FeatureManager.RequestFeatureArguments context = new AbstractRequestFeatureArguments(argProviders) {
            @Override
            public McpLog log() {
                return FeatureManagerBase.this.log(logKey(metadata), metadata.info().declaringClassName(), argProviders);
            }
        };
        return provider.provide(context);
    }

    private FeatureArgumentProvider<?> argumentProvider(Class<?> providerClass) {
        return argumentProviders.computeIfAbsent(providerClass, clazz -> {
            InstanceHandle<?> handle = Arc.container().instance(clazz, Any.Literal.INSTANCE);
            if (handle.isAvailable()) {
                return (FeatureArgumentProvider<?>) handle.get();
            }
            try {
                return (FeatureArgumentProvider<?>) clazz.getConstructor().newInstance();
            } catch (Exception e) {
                throw new IllegalStateException("Unable to instantiate feature argument provider: " + clazz, e);
            }
        });
    }

    protected RuntimeException invalidArgument(FeatureMetadata<?> metadata, String serverName, String message) {
        return new McpException(message, JsonRpcErrorCodes.INVALID_PARAMS);
    }

    private Object handleParam(FeatureMetadata<?> metadata, String serverName, FeatureArgument arg, Object val) {
        if (val == null) {
            if (arg.defaultValue() != null) {
                // Try to use the default value
                val = convert(arg.defaultValue(), arg.type());
            }
            if (val == null && arg.required()) {
                throw invalidArgument(metadata, serverName, "Missing required argument: " + arg.name());
            }
        } else if (!isAssignable(val, arg.type())) {
            JavaType javaType = mapper.getTypeFactory().constructType(arg.type());
            try {
                val = mapper.convertValue(val, javaType);
            } catch (JacksonException | IllegalArgumentException e) {
                throw invalidArgument(metadata, serverName,
                        "Invalid argument [%s] - unable to convert value".formatted(arg.name()));
            }
        }

        if (arg.isOptional()) {
            val = switch (arg.optionalKind()) {
                case GENERIC -> Optional.ofNullable(val);
                case INT -> val == null ? OptionalInt.empty() : OptionalInt.of(((Number) val).intValue());
                case LONG -> val == null ? OptionalLong.empty() : OptionalLong.of(((Number) val).longValue());
                case DOUBLE -> val == null ? OptionalDouble.empty() : OptionalDouble.of(((Number) val).doubleValue());
                default -> throw new IllegalStateException("Unexpected optional kind: " + arg.optionalKind());
            };
        }
        return val;
    }

    private static boolean isAssignable(Object val, Type type) {
        if (type instanceof Class<?> clazz) {
            if (clazz.isPrimitive()) {
                clazz = (Class<?>) box(clazz);
            }
            return clazz.isInstance(val);
        }
        // Parameterized types (e.g. List<MyPojo>) always need Jackson
        // to handle element-level conversion
        return false;
    }

    protected abstract FeatureInvoker<RESULT> getInvoker(String id, McpRequest mcpRequest, JsonObject message);

    protected abstract McpException notFound(String id, McpProtocolVersion version);

    protected Future<RESULT> execute(ExecutionModel executionModel, Callable<Uni<RESULT>> action) {
        Promise<RESULT> ret = Promise.promise();
        if (executionModel == ExecutionModel.VIRTUAL_THREAD) {
            VirtualThreadsRecorder.getCurrent().execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        action.call().subscribe().with(ret::complete, ret::fail);
                    } catch (Throwable e) {
                        ret.fail(e);
                    }
                }
            });
        } else if (executionModel == ExecutionModel.WORKER_THREAD) {
            vertx.executeBlocking(new Callable<Void>() {
                @Override
                public Void call() {
                    try {
                        action.call().subscribe().with(ret::complete, ret::fail);
                    } catch (Throwable e) {
                        ret.fail(e);
                    }
                    return null;
                }
            }, false);
        } else {
            // Event loop - operation is always executed on a new duplicated context
            try {
                action.call().subscribe().with(ret::complete, ret::fail);
            } catch (Throwable e) {
                ret.fail(e);
            }
        }
        return ret.future();
    }

    protected McpLog log(String key, String loggerName, ArgumentProviders argProviders) {
        Logger logger = loggers.computeIfAbsent(key, k -> Logger.getLogger(loggerName));
        return new McpLogImpl(argProviders.connection()::logLevel, logger, key, argProviders.sender());
    }

    private String logKey(FeatureMetadata<?> metadata) {
        return metadata.feature().toString().toLowerCase(Locale.ROOT) + ":" + metadata.info().name();
    }

    /**
     * Notifies the connections affected by a change of the features registered for the specified servers.
     * <p>
     * Depending on {@link AutoListChangedStrategy}, this either notifies only the connections whose server name is in
     * {@code serverNames} ({@link AutoListChangedStrategy#MATCHING_SERVER}) or all open connections
     * ({@link AutoListChangedStrategy#ALL}).
     *
     * @param method the notification method
     * @param serverNames the server names the affected feature is registered for
     */
    protected void notifyConnections(McpMethod method, Set<String> serverNames) {
        if (autoListChangedStrategy == AutoListChangedStrategy.ALL) {
            notifyConnections(method, (Predicate<McpConnection>) null);
        } else {
            notifyConnections(method, c -> serverNames.contains(c.serverName()));
        }
    }

    /**
     * @param info the feature that was registered or removed
     * @return {@code true} if the automatic {@code list_changed} notification should be sent for the given feature
     * @see FeatureManager.FeatureDefinition#setNotifyListChanged(boolean)
     */
    protected static boolean shouldNotifyListChanged(FeatureManager.FeatureInfo info) {
        if (info instanceof FeatureDefinitionInfoBase<?, ?> def) {
            return def.notifyListChanged();
        }
        return true;
    }

    protected void notifyConnections(McpMethod method, Predicate<McpConnection> filter) {
        Objects.requireNonNull(method);
        JsonObject notification = Messages.newNotification(method.jsonRpcName());
        for (McpConnectionBase c : connectionManager) {
            if (c.status() != McpConnection.Status.IN_OPERATION) {
                continue;
            }
            if (filter != null && !filter.test(c)) {
                continue;
            }
            if (c.supportsSubscriptionsListen()) {
                c.sendNotification(notification, null);
            } else {
                c.send(notification);
            }
        }
    }

    interface FeatureInvoker<R> {

        ExecutionModel executionModel();

        default Uni<JsonObject> beforeCall(FeatureExecutionContext context) {
            JsonObject params = getParams(context.message());
            if (params == null) {
                return Uni.createFrom().nullItem();
            }
            return Uni.createFrom().item(Messages.getArguments(params));
        }

        Uni<R> call(ArgumentProviders argProviders);

        default Uni<R> afterCall(FeatureExecutionContext context, R result) {
            return Uni.createFrom().item(result);
        }

    }

    class FeatureMetadataInvoker<RESPONSE> implements FeatureInvoker<RESPONSE> {

        protected final FeatureMetadata<RESPONSE> metadata;

        private final Instant createdAt;

        private final Instance<IconsProvider> iconsProviders;
        protected final IconsProvider iconsProvider;

        private volatile Optional<Method> method;

        FeatureMetadataInvoker(FeatureMetadata<RESPONSE> metadata, Instance<IconsProvider> iconsProviders) {
            this.metadata = metadata;
            this.createdAt = Timestamps.next();
            this.iconsProviders = iconsProviders;
            this.iconsProvider = initIconsProvider(metadata.info().iconsProvider());
        }

        @Override
        public ExecutionModel executionModel() {
            return metadata.executionModel();
        }

        public Instant createdAt() {
            return createdAt;
        }

        public Optional<Method> method() {
            Optional<Method> ret = method;
            if (ret == null) {
                ret = resolveMethod();
                method = ret;
            }
            return ret;
        }

        private Optional<Method> resolveMethod() {
            FeatureMethodInfo info = metadata.info();
            Class<?>[] paramTypes = info.arguments().stream()
                    .map(this::parameterType)
                    .toArray(Class<?>[]::new);
            try {
                Class<?> declaringClass = Thread.currentThread().getContextClassLoader().loadClass(info.declaringClassName());
                return Optional.of(declaringClass.getDeclaredMethod(info.methodName(), paramTypes));
            } catch (NoSuchMethodException | ClassNotFoundException e) {
                LOG.errorf(e, "Unable to resolve method: %s#%s", info.declaringClassName(), info.methodName());
                return Optional.empty();
            }
        }

        private Class<?> parameterType(FeatureArgument arg) {
            return switch (arg.optionalKind()) {
                case GENERIC -> Optional.class;
                case INT -> OptionalInt.class;
                case LONG -> OptionalLong.class;
                case DOUBLE -> OptionalDouble.class;
                case NONE -> rawType(arg.type());
            };
        }

        private Class<?> rawType(Type type) {
            if (type instanceof Class<?> c) {
                return c;
            } else if (type instanceof ParameterizedType pt) {
                return (Class<?>) pt.getRawType();
            }
            throw new IllegalArgumentException("Unsupported type: " + type);
        }

        @Override
        public Uni<RESPONSE> call(ArgumentProviders argProviders) {
            Invoker<Object, Object> invoker = metadata.invoker();
            Object[] arguments = prepareArguments(metadata, argProviders);
            try {
                Function<Result<Object>, Uni<RESPONSE>> resultMapper = metadata.resultMapper();
                Object ret = invoker.invoke(null, arguments);
                if (ret instanceof CompletionStage<?> cs) {
                    ret = Uni.createFrom().completionStage(cs);
                }
                ret = wrapResult(this, ret, metadata, argProviders);
                return resultMapper.apply(new Result<>(ret, argProviders.serverName()));
            } catch (Throwable e) {
                return Uni.createFrom().failure(e);
            }
        }

        protected IconsProvider initIconsProvider(Class<? extends IconsProvider> clazz) {
            if (clazz == null || iconsProviders == null) {
                return null;
            }
            Instance<? extends IconsProvider> child = iconsProviders.select(clazz);
            if (child.isResolvable()) {
                return child.get();
            } else {
                try {
                    return clazz.getConstructor().newInstance();
                } catch (Exception e) {
                    LOG.errorf(e, "Unable to instantiate icons provider: %s", clazz);
                    return null;
                }
            }
        }

    }

    protected static abstract class FeatureDefinitionBase<INFO extends FeatureInfo, ARGUMENTS, RESPONSE, THIS extends FeatureDefinitionBase<INFO, ARGUMENTS, RESPONSE, THIS>> {

        protected final String name;
        protected final Set<String> knownServerNames;
        protected final boolean validateServerNames;
        protected String description;
        protected Function<ARGUMENTS, RESPONSE> fun;
        protected Function<ARGUMENTS, Uni<RESPONSE>> asyncFun;
        protected boolean runOnVirtualThread;
        protected Set<String> serverNames;
        protected List<Icon> icons = List.of();
        protected Map<TransportHint, Object> transportHints = Map.of();
        protected boolean notifyListChanged = true;

        protected FeatureDefinitionBase(String name, Set<String> knownServerNames, boolean validateServerNames) {
            this.name = Objects.requireNonNull(name);
            this.knownServerNames = knownServerNames;
            this.validateServerNames = validateServerNames;
            this.serverNames = Set.of(McpServer.DEFAULT);
        }

        @SuppressWarnings("unchecked")
        protected THIS self() {
            return (THIS) this;
        }

        public THIS setDescription(String description) {
            this.description = Objects.requireNonNull(description);
            return self();
        }

        public THIS setServerName(String serverName) {
            this.serverNames = expandAll(Set.of(Objects.requireNonNull(serverName)));
            return self();
        }

        public THIS setServerNames(String... serverNames) {
            Objects.requireNonNull(serverNames);
            if (serverNames.length == 0) {
                throw new IllegalArgumentException("Server names must not be empty");
            }
            this.serverNames = expandAll(Set.of(serverNames));
            return self();
        }

        // Expands McpServer.ALL to the set of all known server names
        private Set<String> expandAll(Set<String> serverNames) {
            return serverNames.contains(McpServer.ALL) ? knownServerNames : serverNames;
        }

        public THIS setHandler(Function<ARGUMENTS, RESPONSE> fun, boolean runOnVirtualThread) {
            this.fun = Objects.requireNonNull(fun);
            this.runOnVirtualThread = runOnVirtualThread;
            return self();
        }

        public THIS setAsyncHandler(Function<ARGUMENTS, Uni<RESPONSE>> asyncFun) {
            this.asyncFun = Objects.requireNonNull(asyncFun);
            return self();
        }

        public THIS setIcons(Icon... icons) {
            this.icons = List.of(icons);
            return self();
        }

        public THIS setNotifyListChanged(boolean value) {
            this.notifyListChanged = value;
            return self();
        }

        public THIS addHint(TransportHint hint) {
            return addHint(hint, true);
        }

        public THIS addHint(TransportHint hint, Object value) {
            if (transportHints.isEmpty()) {
                transportHints = new HashMap<>();
            }
            transportHints.put(Objects.requireNonNull(hint), value);
            return self();
        }

        protected void validate() {
            validate(true);
        }

        protected void validate(boolean requireDescription) {
            if (fun == null && asyncFun == null) {
                throw new IllegalStateException("Either sync or async logic must be set");
            }
            if (name == null) {
                throw new IllegalStateException("Name must be set");
            }
            if (requireDescription && description == null) {
                throw new IllegalStateException("Description must be set");
            }
            if (validateServerNames) {
                // Validate server name if InvalidServerNameStrategy.FAIL
                for (String serverName : serverNames) {
                    if (!knownServerNames.contains(serverName)) {
                        throw new IllegalStateException("Invalid server name: " + serverName);
                    }
                }
            }
        }

    }

    protected static abstract class FeatureDefinitionInfoBase<ARGUMENTS, RESPONSE>
            implements FeatureManager.FeatureInfo, FeatureInvoker<RESPONSE> {

        protected final String name;
        protected final String description;
        protected final Set<String> serverNames;
        protected final Instant createdAt;
        protected final Function<ARGUMENTS, RESPONSE> fun;
        protected final Function<ARGUMENTS, Uni<RESPONSE>> asyncFun;
        protected final boolean runOnVirtualThread;
        protected final List<Icon> icons;
        protected final boolean notifyListChanged;

        protected FeatureDefinitionInfoBase(String name, String description, Set<String> serverNames,
                Function<ARGUMENTS, RESPONSE> fun,
                Function<ARGUMENTS, Uni<RESPONSE>> asyncFun, boolean runOnVirtualThread, List<Icon> icons) {
            this(name, description, serverNames, fun, asyncFun, runOnVirtualThread, icons, true);
        }

        protected FeatureDefinitionInfoBase(String name, String description, Set<String> serverNames,
                Function<ARGUMENTS, RESPONSE> fun,
                Function<ARGUMENTS, Uni<RESPONSE>> asyncFun, boolean runOnVirtualThread, List<Icon> icons,
                boolean notifyListChanged) {
            this.name = name;
            this.description = description;
            this.serverNames = serverNames;
            this.createdAt = Timestamps.next();
            this.fun = fun;
            this.asyncFun = asyncFun;
            this.runOnVirtualThread = runOnVirtualThread;
            this.icons = icons;
            this.notifyListChanged = notifyListChanged;
        }

        public boolean notifyListChanged() {
            return notifyListChanged;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String description() {
            return description;
        }

        @Override
        public Set<String> serverNames() {
            return serverNames;
        }

        @Override
        public boolean isMethod() {
            return false;
        }

        @Override
        public Instant createdAt() {
            return createdAt;
        }

        @Override
        public ExecutionModel executionModel() {
            if (runOnVirtualThread) {
                return ExecutionModel.VIRTUAL_THREAD;
            }
            return fun != null ? ExecutionModel.WORKER_THREAD : ExecutionModel.EVENT_LOOP;
        }

        protected abstract ARGUMENTS createArguments(ArgumentProviders argumentProviders);

        @Override
        public Uni<RESPONSE> call(ArgumentProviders argumentProviders) {
            Uni<RESPONSE> ret;
            ARGUMENTS args = createArguments(argumentProviders);
            if (fun != null) {
                ret = Uni.createFrom().item(fun.apply(args));
            } else {
                ret = asyncFun.apply(args);
            }
            return ret;
        }

    }

    /**
     * Finds a unique info by name across all servers. Throws {@link IllegalStateException} if multiple distinct infos with the
     * given name exist on different servers.
     *
     * @return the info or {@code null}
     */
    protected static <INFO extends FeatureInfo> INFO findUniqueByName(ConcurrentMap<FeatureKey, INFO> map, String name,
            Feature feature) {
        Objects.requireNonNull(name);
        List<INFO> matches = map.entrySet().stream()
                .filter(e -> e.getKey().name().equals(name))
                .map(Map.Entry::getValue)
                .distinct()
                .toList();
        if (matches.size() > 1) {
            throw new IllegalStateException(
                    "Multiple %s definitions with name [%s] found on different servers; use the method variant that accepts a server name"
                            .formatted(feature, name));
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    protected Map<Type, DefaultValueConverter<?>> defaultValueConverters() {
        return Map.of();
    }

    Object convert(String value, Type type) {
        return convert(value, type, defaultValueConverters());
    }

    static Object convert(String value, Type type, Map<Type, DefaultValueConverter<?>> defaultValueConverters) {
        if (String.class.equals(type)) {
            return value;
        }
        type = box(type);
        DefaultValueConverter<?> converter = defaultValueConverters.get(type);
        if (converter != null) {
            return converter.convert(value);
        }
        if (type instanceof Class clazz) {
            if (clazz.isEnum()) {
                for (Object constant : clazz.getEnumConstants()) {
                    if (constant.toString().equalsIgnoreCase(value)) {
                        return constant;
                    }
                }
            }
        }
        throw new IllegalArgumentException(
                "Unable to convert the default value for argument type [" + type
                        + "] - provide a custom converter implementation");
    }

    static Type box(Type type) {
        if (type instanceof Class clazz) {
            if (!clazz.isPrimitive()) {
                return type;
            } else if (clazz.equals(Boolean.TYPE)) {
                return Boolean.class;
            } else if (clazz.equals(Character.TYPE)) {
                return Character.class;
            } else if (clazz.equals(Byte.TYPE)) {
                return Byte.class;
            } else if (clazz.equals(Short.TYPE)) {
                return Short.class;
            } else if (clazz.equals(Integer.TYPE)) {
                return Integer.class;
            } else if (clazz.equals(Long.TYPE)) {
                return Long.class;
            } else if (clazz.equals(Float.TYPE)) {
                return Float.class;
            } else if (clazz.equals(Double.TYPE)) {
                return Double.class;
            }
        }
        return type;
    }

    static abstract class AbstractFeatureArguments implements FeatureManager.FeatureArguments {

        protected final ArgumentProviders argProviders;

        AbstractFeatureArguments(ArgumentProviders argProviders) {
            this.argProviders = argProviders;
        }

        @Override
        public McpConnection connection() {
            return argProviders.connection();
        }

        @Override
        public Roots roots() {
            return RootsImpl.from(argProviders);
        }

        @Override
        public Sampling sampling() {
            return SamplingImpl.from(argProviders);
        }

        @Override
        public Elicitation elicitation() {
            return ElicitationImpl.from(argProviders);
        }

        @Override
        public RawMessage rawMessage() {
            return RawMessageImpl.from(argProviders);
        }

        @Override
        public Meta meta() {
            return MetaImpl.from(Messages.getParams(argProviders.rawMessage()));
        }

    }

    static abstract class AbstractRequestFeatureArguments extends AbstractFeatureArguments
            implements FeatureManager.RequestFeatureArguments {

        AbstractRequestFeatureArguments(ArgumentProviders argProviders) {
            super(argProviders);
        }

        @Override
        public RequestId requestId() {
            return new RequestId(argProviders.requestId());
        }

        @Override
        public Progress progress() {
            return ProgressImpl.from(argProviders);
        }

        @Override
        public Cancellation cancellation() {
            return CancellationImpl.from(argProviders);
        }

    }

}
