package io.quarkiverse.mcp.server.deployment;

import static io.quarkiverse.mcp.server.Feature.EXTENSION_METHOD;
import static io.quarkiverse.mcp.server.Feature.NOTIFICATION;
import static io.quarkiverse.mcp.server.Feature.PROMPT;
import static io.quarkiverse.mcp.server.Feature.PROMPT_COMPLETE;
import static io.quarkiverse.mcp.server.Feature.RESOURCE;
import static io.quarkiverse.mcp.server.Feature.RESOURCE_TEMPLATE;
import static io.quarkiverse.mcp.server.Feature.RESOURCE_TEMPLATE_COMPLETE;
import static io.quarkiverse.mcp.server.Feature.TOOL;
import static io.quarkus.deployment.annotations.ExecutionTime.RUNTIME_INIT;
import static io.quarkus.deployment.annotations.ExecutionTime.STATIC_INIT;

import java.lang.annotation.Annotation;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.annotation.Priority;
import jakarta.enterprise.invoke.Invoker;
import jakarta.inject.Singleton;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.ClassInfo.NestingType;
import org.jboss.jandex.ClassType;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.MethodParameterInfo;
import org.jboss.jandex.PrimitiveType;
import org.jboss.jandex.Type;
import org.jboss.jandex.Type.Kind;
import org.jboss.jandex.gizmo2.Jandex2Gizmo;
import org.jboss.logging.Logger;
import org.mcpjava.server.spi.McpServerSPI;

import io.quarkiverse.mcp.server.AudioContent;
import io.quarkiverse.mcp.server.BlobResourceContents;
import io.quarkiverse.mcp.server.CacheControl;
import io.quarkiverse.mcp.server.CacheScope;
import io.quarkiverse.mcp.server.CompleteArg;
import io.quarkiverse.mcp.server.Content;
import io.quarkiverse.mcp.server.DefaultValueConverter;
import io.quarkiverse.mcp.server.DestructiveConfirmGuardrail;
import io.quarkiverse.mcp.server.EmbeddedResource;
import io.quarkiverse.mcp.server.ExecutionModel;
import io.quarkiverse.mcp.server.Feature;
import io.quarkiverse.mcp.server.FeatureArgumentProvider;
import io.quarkiverse.mcp.server.GlobalGuardrail;
import io.quarkiverse.mcp.server.GlobalInputSchemaGenerator;
import io.quarkiverse.mcp.server.GlobalOutputSchemaGenerator;
import io.quarkiverse.mcp.server.Icon;
import io.quarkiverse.mcp.server.ImageContent;
import io.quarkiverse.mcp.server.InitialCheck;
import io.quarkiverse.mcp.server.McpExtensionMethodArg;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.McpTrafficListener;
import io.quarkiverse.mcp.server.MetaField;
import io.quarkiverse.mcp.server.MetaKey;
import io.quarkiverse.mcp.server.ModelHint;
import io.quarkiverse.mcp.server.ModelPreferences;
import io.quarkiverse.mcp.server.PromptArg;
import io.quarkiverse.mcp.server.PromptFilter;
import io.quarkiverse.mcp.server.PromptMessage;
import io.quarkiverse.mcp.server.PromptResponse;
import io.quarkiverse.mcp.server.ResourceContents;
import io.quarkiverse.mcp.server.ResourceFilter;
import io.quarkiverse.mcp.server.ResourceLink;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.ResourceTemplateArg;
import io.quarkiverse.mcp.server.ResourceTemplateFilter;
import io.quarkiverse.mcp.server.Role;
import io.quarkiverse.mcp.server.SamplingMessage;
import io.quarkiverse.mcp.server.SamplingRequest.IncludeContext;
import io.quarkiverse.mcp.server.TextContent;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.ToolArg;
import io.quarkiverse.mcp.server.ToolFilter;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import io.quarkiverse.mcp.server.ToolManager;
import io.quarkiverse.mcp.server.ToolManager.ToolAnnotations;
import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.WrapBusinessError;
import io.quarkiverse.mcp.server.runtime.BuiltinDefaultValueConverters;
import io.quarkiverse.mcp.server.runtime.CancellationRequests;
import io.quarkiverse.mcp.server.runtime.DefaultResourceContentsEncoder;
import io.quarkiverse.mcp.server.runtime.DefaultSchemaGenerator;
import io.quarkiverse.mcp.server.runtime.ExtensionMetadata;
import io.quarkiverse.mcp.server.runtime.ExtensionMethodManagerImpl;
import io.quarkiverse.mcp.server.runtime.FeatureArgument;
import io.quarkiverse.mcp.server.runtime.FeatureArgument.Provider;
import io.quarkiverse.mcp.server.runtime.FeatureKey;
import io.quarkiverse.mcp.server.runtime.FeatureMetadata;
import io.quarkiverse.mcp.server.runtime.FeatureMethodInfo;
import io.quarkiverse.mcp.server.runtime.JsonTextContentEncoder;
import io.quarkiverse.mcp.server.runtime.McpMetadata;
import io.quarkiverse.mcp.server.runtime.McpObjectMapperCustomizer;
import io.quarkiverse.mcp.server.runtime.McpServerRecorder;
import io.quarkiverse.mcp.server.runtime.MicrometerMcpMetrics;
import io.quarkiverse.mcp.server.runtime.NotificationManagerImpl;
import io.quarkiverse.mcp.server.runtime.PromptCompletionManagerImpl;
import io.quarkiverse.mcp.server.runtime.PromptEncoderResultMapper;
import io.quarkiverse.mcp.server.runtime.PromptManagerImpl;
import io.quarkiverse.mcp.server.runtime.RequestIdGenerator;
import io.quarkiverse.mcp.server.runtime.ResourceContentsEncoderResultMapper;
import io.quarkiverse.mcp.server.runtime.ResourceManagerImpl;
import io.quarkiverse.mcp.server.runtime.ResourceSubscriptions;
import io.quarkiverse.mcp.server.runtime.ResourceTemplateCompletionManagerImpl;
import io.quarkiverse.mcp.server.runtime.ResourceTemplateManagerImpl;
import io.quarkiverse.mcp.server.runtime.ResultMappers;
import io.quarkiverse.mcp.server.runtime.SamplingRequestImpl;
import io.quarkiverse.mcp.server.runtime.ServerRequests;
import io.quarkiverse.mcp.server.runtime.ToolEncoderResultMapper;
import io.quarkiverse.mcp.server.runtime.ToolManagerImpl;
import io.quarkiverse.mcp.server.runtime.ToolStructuredContentResultMapper;
import io.quarkiverse.mcp.server.runtime.TrafficListeners;
import io.quarkiverse.mcp.server.runtime.TrafficLogger;
import io.quarkiverse.mcp.server.runtime.WrapBusinessErrorInterceptor;
import io.quarkiverse.mcp.server.runtime.config.McpServerBuildTimeConfig;
import io.quarkiverse.mcp.server.runtime.config.McpServersBuildTimeConfig;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaContentBlockEncoder;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaPromptMessageEncoder;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaPromptResponseEncoder;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaResourceContentsEncoder;
import io.quarkiverse.mcp.server.runtime.mcpjava.McpJavaToolResponseEncoder;
import io.quarkiverse.mcp.server.runtime.tracing.McpTracingInstrumenter;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ArcContainer;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.AutoAddScopeBuildItem;
import io.quarkus.arc.deployment.BeanArchiveIndexBuildItem;
import io.quarkus.arc.deployment.BeanDiscoveryFinishedBuildItem;
import io.quarkus.arc.deployment.InvokerFactoryBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.deployment.TransformedAnnotationsBuildItem;
import io.quarkus.arc.deployment.UnremovableBeanBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem;
import io.quarkus.arc.processor.Annotations;
import io.quarkus.arc.processor.BeanDeploymentValidator.ValidationContext;
import io.quarkus.arc.processor.BeanInfo;
import io.quarkus.arc.processor.BuiltinScope;
import io.quarkus.arc.processor.InjectionPointInfo;
import io.quarkus.arc.processor.InvokerBuilder;
import io.quarkus.arc.processor.RuntimeTypeCreator;
import io.quarkus.deployment.GeneratedClassGizmo2Adaptor;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.AdditionalIndexedClassesBuildItem;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.GeneratedClassBuildItem;
import io.quarkus.deployment.builditem.GeneratedResourceBuildItem;
import io.quarkus.deployment.builditem.OpenTelemetrySdkBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveHierarchyBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveMethodBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ServiceProviderBuildItem;
import io.quarkus.deployment.execannotations.ExecutionModelAnnotationsAllowedBuildItem;
import io.quarkus.deployment.metrics.MetricsCapabilityBuildItem;
import io.quarkus.deployment.recording.RecorderContext;
import io.quarkus.deployment.util.JandexUtil;
import io.quarkus.gizmo2.ClassOutput;
import io.quarkus.gizmo2.Const;
import io.quarkus.gizmo2.Expr;
import io.quarkus.gizmo2.Gizmo;
import io.quarkus.gizmo2.LocalVar;
import io.quarkus.gizmo2.Var;
import io.quarkus.gizmo2.creator.BlockCreator;
import io.quarkus.gizmo2.creator.ClassCreator;
import io.quarkus.gizmo2.desc.ConstructorDesc;
import io.quarkus.gizmo2.desc.Descs.MD_Collection;
import io.quarkus.gizmo2.desc.Descs.MD_Map;
import io.quarkus.gizmo2.desc.FieldDesc;
import io.quarkus.gizmo2.desc.MethodDesc;
import io.quarkus.runtime.metrics.MetricsFactory;
import io.vertx.core.json.DecodeException;
import io.vertx.core.json.Json;

class McpServerProcessor {

    private static final Logger LOG = Logger.getLogger(McpServerProcessor.class);

    @BuildStep
    FeatureAnnotationsBuildItem featureAnnotations(McpServersBuildTimeConfig config) {
        Map<DotName, Feature> annotationToFeature = new HashMap<>();
        annotationToFeature.put(DotNames.PROMPT, PROMPT);
        annotationToFeature.put(DotNames.COMPLETE_PROMPT, PROMPT_COMPLETE);
        annotationToFeature.put(DotNames.RESOURCE, RESOURCE);
        annotationToFeature.put(DotNames.RESOURCE_TEMPLATE, RESOURCE_TEMPLATE);
        annotationToFeature.put(DotNames.COMPLETE_RESOURCE_TEMPLATE, RESOURCE_TEMPLATE_COMPLETE);
        annotationToFeature.put(DotNames.TOOL, TOOL);
        annotationToFeature.put(DotNames.NOTIFICATION, NOTIFICATION);
        annotationToFeature.put(DotNames.MCP_EXTENSION_METHOD, EXTENSION_METHOD);
        if (config.supportLangchain4jAnnotations()) {
            annotationToFeature.put(DotNames.LANGCHAIN4J_TOOL, TOOL);
        }
        // java-mcp-annotations
        annotationToFeature.put(DotNames.MCPJAVA_TOOL, TOOL);
        annotationToFeature.put(DotNames.MCPJAVA_PROMPT, PROMPT);
        annotationToFeature.put(DotNames.MCPJAVA_RESOURCE, RESOURCE);
        annotationToFeature.put(DotNames.MCPJAVA_RESOURCE_TEMPLATE, RESOURCE_TEMPLATE);
        annotationToFeature.put(DotNames.MCPJAVA_COMPLETE_PROMPT, PROMPT_COMPLETE);
        annotationToFeature.put(DotNames.MCPJAVA_COMPLETE_RESOURCE_TEMPLATE, RESOURCE_TEMPLATE_COMPLETE);
        return new FeatureAnnotationsBuildItem(annotationToFeature);
    }

    @BuildStep
    void serverNames(BuildProducer<ServerNameBuildItem> serverNames) {
        serverNames.produce(new ServerNameBuildItem(McpServer.DEFAULT));
    }

    @Record(STATIC_INIT)
    @BuildStep
    void registerDestructiveConfirmGuardrail(McpServersBuildTimeConfig config, McpServerRecorder recorder,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {
        if (config.servers().values().stream()
                .anyMatch(server -> server.tools().destructiveConfirm().enabled())) {
            syntheticBeans.produce(SyntheticBeanBuildItem.configure(DestructiveConfirmGuardrail.class)
                    .addType(ToolInputGuardrail.class)
                    .scope(Singleton.class)
                    .addQualifier(GlobalGuardrail.class)
                    .unremovable()
                    .createWith(recorder.createDestructiveConfirmGuardrail())
                    .done());
        }
    }

    @BuildStep
    void addBeans(BuildProducer<AdditionalBeanBuildItem> additionalBeans) {
        AdditionalBeanBuildItem.Builder unremovable = AdditionalBeanBuildItem.builder().setUnremovable();
        unremovable.addBeanClass("io.quarkiverse.mcp.server.runtime.ConnectionManager");
        unremovable.addBeanClass(TrafficListeners.class);
        unremovable.addBeanClass(TrafficLogger.class);
        unremovable.addBeanClass(ServerRequests.class);
        unremovable.addBeanClass(RequestIdGenerator.class);
        unremovable.addBeanClass(CancellationRequests.class);
        unremovable.addBeanClass(ResourceSubscriptions.class);
        unremovable.addBeanClass(DefaultSchemaGenerator.class);
        unremovable.addBeanClass(McpObjectMapperCustomizer.class);
        // Managers
        unremovable.addBeanClasses(PromptManagerImpl.class, ToolManagerImpl.class, ResourceManagerImpl.class,
                PromptCompletionManagerImpl.class, ResourceTemplateManagerImpl.class,
                ResourceTemplateCompletionManagerImpl.class, NotificationManagerImpl.class, ExtensionMethodManagerImpl.class);
        // Encoders
        unremovable.addBeanClasses(JsonTextContentEncoder.class, DefaultResourceContentsEncoder.class);
        // mcpjava encoders
        unremovable.addBeanClasses(McpJavaContentBlockEncoder.class, McpJavaToolResponseEncoder.class,
                McpJavaPromptResponseEncoder.class, McpJavaPromptMessageEncoder.class,
                McpJavaResourceContentsEncoder.class);
        // Result mappers
        unremovable.addBeanClasses(ToolEncoderResultMapper.class, ResourceContentsEncoderResultMapper.class,
                PromptEncoderResultMapper.class, ToolStructuredContentResultMapper.class);
        // Qualifiers must be registered so that they are always recognized by ArC
        unremovable.addBeanClass(GlobalGuardrail.class);
        additionalBeans.produce(unremovable.build());
        additionalBeans
                .produce(new AdditionalBeanBuildItem(WrapBusinessError.class, WrapBusinessErrorInterceptor.class));
    }

    @BuildStep
    void autoScopes(BuildProducer<AutoAddScopeBuildItem> autoScopes, FeatureAnnotationsBuildItem featureAnnotations) {
        // Add @Singleton to a class that contains a feature annotation
        // and at least one non-static method annotated with a feature annotation
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .containsAnnotations(featureAnnotations.annotationToFeature().keySet().toArray(DotName[]::new))
                .anyMethodMatches(featureAnnotations::isFeatureMethod)
                .defaultScope(BuiltinScope.SINGLETON)
                .build());
        // Add @Singleton to filters
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .implementsInterface(DotName.createSimple(ToolFilter.class))
                .defaultScope(BuiltinScope.SINGLETON)
                .build());
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .implementsInterface(DotName.createSimple(PromptFilter.class))
                .defaultScope(BuiltinScope.SINGLETON)
                .build());
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .implementsInterface(DotName.createSimple(ResourceFilter.class))
                .defaultScope(BuiltinScope.SINGLETON)
                .build());
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .implementsInterface(DotName.createSimple(ResourceTemplateFilter.class))
                .defaultScope(BuiltinScope.SINGLETON)
                .build());
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .implementsInterface(DotName.createSimple(InitialCheck.class))
                .defaultScope(BuiltinScope.SINGLETON)
                .build());
        // Add @Singleton to global guardrail classes
        // Note that we cannot use containsAnnotations() because it would also match a class that declares a producer
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .match((clazz, annotations, index) -> annotations.stream()
                        .anyMatch(a -> a.name().equals(DotNames.GLOBAL_GUARDRAIL)))
                .defaultScope(BuiltinScope.SINGLETON)
                .unremovable()
                .build());
        autoScopes.produce(AutoAddScopeBuildItem.builder()
                .implementsInterface(DotName.createSimple(McpTrafficListener.class))
                .defaultScope(BuiltinScope.SINGLETON)
                .build());
    }

    @BuildStep
    ExecutionModelAnnotationsAllowedBuildItem executionModelAnnotations(FeatureAnnotationsBuildItem featureAnnotations,
            TransformedAnnotationsBuildItem transformedAnnotations) {
        Set<DotName> annotations = featureAnnotations.annotationToFeature().keySet();
        return new ExecutionModelAnnotationsAllowedBuildItem(new Predicate<MethodInfo>() {
            @Override
            public boolean test(MethodInfo method) {
                return Annotations.containsAny(transformedAnnotations.getAnnotations(method), annotations);
            }
        });
    }

    @BuildStep
    void collectFeatureMethods(McpServersBuildTimeConfig config,
            BeanDiscoveryFinishedBuildItem beanDiscovery,
            InvokerFactoryBuildItem invokerFactory,
            List<DefaultValueConverterBuildItem> defaultValueConverters,
            List<FeatureArgumentProviderBuildItem> customArguments,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            TransformedAnnotationsBuildItem transformedAnnotations,
            FeatureAnnotationsBuildItem featureAnnotations,
            List<ServerNameBuildItem> serverNames,
            BuildProducer<FeatureMethodBuildItem> features,
            BuildProducer<ValidationErrorBuildItem> errors) {

        Set<String> knownServerNames = serverNames.stream().map(ServerNameBuildItem::getName)
                .collect(Collectors.toUnmodifiableSet());

        Map<DotName, FeatureArgumentProviderBuildItem> customArgumentProviders = customArgumentProviders(customArguments);

        List<Throwable> wrongUsages = FeatureMethods.findWrongAnnotationUsage(beanArchiveIndex.getIndex(),
                featureAnnotations, errors);
        if (!wrongUsages.isEmpty()) {
            errors.produce(new ValidationErrorBuildItem(wrongUsages));
        }

        Map<Feature, List<FeatureMethodBuildItem>> found = new HashMap<>();

        for (BeanInfo bean : beanDiscovery.beanStream().classBeans().filter(featureAnnotations::hasFeatureMethod)) {
            ClassInfo beanClass = bean.getTarget().get().asClass();
            feature: for (MethodInfo method : beanClass.methods()) {
                AnnotationInstance featureAnnotation = featureAnnotations.getFeatureAnnotation(method);
                if (featureAnnotation != null) {
                    Feature feature = featureAnnotations.getFeature(featureAnnotation);
                    FeatureMethods.validateFeatureMethod(method, feature, featureAnnotation,
                            defaultValueConverters, beanArchiveIndex.getIndex(), customArgumentProviders);
                    String name;
                    if (feature == PROMPT_COMPLETE
                            || feature == RESOURCE_TEMPLATE_COMPLETE
                            || feature == EXTENSION_METHOD) {
                        name = featureAnnotation.value().asString();
                    } else {
                        AnnotationValue nameValue = featureAnnotation.value("name");
                        name = nameValue != null ? nameValue.asString() : method.name();
                    }

                    if (feature == EXTENSION_METHOD) {
                        // The declaring class must be annotated with @McpExtension
                        if (method.declaringClass().declaredAnnotation(DotNames.MCP_EXTENSION) == null) {
                            errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                                    "The class that declares an @McpExtensionMethod must be annotated with @McpExtension: "
                                            + method.declaringClass().name() + "#" + method.name())));
                            break feature;
                        }
                        // A custom method must not shadow a built-in MCP method (built-in methods are bound to every
                        // server, so reusing one would always collide)
                        if (McpMethod.from(name) != null) {
                            errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                                    "The @McpExtensionMethod name [%s] clashes with a built-in MCP method: %s#%s"
                                            .formatted(name, method.declaringClass().name(), method.name()))));
                            break feature;
                        }
                        // An extension binds as a unit at the class level; @McpServer is not allowed on a single
                        // extension method (use McpConnection#serverName() for per-server behavior instead)
                        if (!method.declaredAnnotationsWithRepeatable(DotNames.MCP_SERVER, beanArchiveIndex.getIndex())
                                .isEmpty()
                                || !method
                                        .declaredAnnotationsWithRepeatable(DotNames.MCPJAVA_MCP_SERVER,
                                                beanArchiveIndex.getIndex())
                                        .isEmpty()) {
                            errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                                    "@McpServer must be declared on the @McpExtension class, not on the extension method: %s#%s"
                                            .formatted(method.declaringClass().name(), method.name()))));
                            break feature;
                        }
                    }

                    String title = null;
                    AnnotationValue titleValue = featureAnnotation.value("title");
                    if (titleValue != null) {
                        title = titleValue.asString();
                    }

                    String description;
                    if (feature == TOOL && method.hasDeclaredAnnotation(DotNames.LANGCHAIN4J_TOOL)) {
                        AnnotationValue value = featureAnnotation.value();
                        description = value != null ? Arrays.stream(value.asStringArray()).collect(Collectors.joining())
                                : "";
                    } else if (feature == NOTIFICATION) {
                        // Description holds the notification type
                        description = featureAnnotation.value().asEnum();
                    } else {
                        AnnotationValue descValue = featureAnnotation.value("description");
                        description = descValue != null ? descValue.asString() : "";
                    }

                    InvokerBuilder invokerBuilder = invokerFactory.createInvoker(bean, method)
                            .withInstanceLookup();

                    String uri = null;
                    String mimeType = null;
                    int size = -1;
                    boolean structuredContent = false;
                    org.jboss.jandex.Type outputSchemaFrom = null;
                    org.jboss.jandex.Type outputSchemaGenerator = null;
                    org.jboss.jandex.Type inputSchemaGenerator = null;
                    ToolManager.ToolAnnotations toolAnnotations = null;
                    Content.Annotations resourceAnnotations = null;
                    CacheControl cacheControl = null;
                    Map<String, String> metadata = new HashMap<>();

                    if (feature == RESOURCE) {
                        AnnotationValue uriValue = featureAnnotation.value("uri");
                        if (uriValue != null)
                            uri = uriValue.asString();
                        AnnotationValue mimeTypeValue = featureAnnotation.value("mimeType");
                        if (mimeTypeValue != null)
                            mimeType = mimeTypeValue.asString();
                        AnnotationValue sizeValue = featureAnnotation.value("size");
                        if (sizeValue != null)
                            size = sizeValue.asInt();
                        resourceAnnotations = parseResourceAnnotations(featureAnnotation);
                        cacheControl = parseCacheControl(featureAnnotation);
                    } else if (feature == RESOURCE_TEMPLATE) {
                        AnnotationValue uriValue = featureAnnotation.value("uriTemplate");
                        if (uriValue != null)
                            uri = uriValue.asString();
                        AnnotationValue mimeTypeValue = featureAnnotation.value("mimeType");
                        if (mimeTypeValue != null)
                            mimeType = mimeTypeValue.asString();
                        resourceAnnotations = parseResourceAnnotations(featureAnnotation);
                        cacheControl = parseCacheControl(featureAnnotation);
                    } else if (feature == TOOL) {
                        // Tool annotations
                        AnnotationValue annotations = featureAnnotation.value("annotations");
                        if (annotations != null) {
                            AnnotationInstance annotationsAnnotation = annotations.asNested();
                            AnnotationValue annoTitleValue = annotationsAnnotation.value("title");
                            AnnotationValue readOnlyHintValue = annotationsAnnotation.value("readOnlyHint");
                            AnnotationValue destructiveHintValue = annotationsAnnotation.value("destructiveHint");
                            AnnotationValue idempotentHintValue = annotationsAnnotation.value("idempotentHint");
                            AnnotationValue openWorldHintValue = annotationsAnnotation.value("openWorldHint");
                            toolAnnotations = new ToolAnnotations(
                                    annoTitleValue != null ? annoTitleValue.asString() : null,
                                    readOnlyHintValue != null ? readOnlyHintValue.asBoolean() : false,
                                    destructiveHintValue != null ? destructiveHintValue.asBoolean() : true,
                                    idempotentHintValue != null ? idempotentHintValue.asBoolean() : false,
                                    openWorldHintValue != null ? openWorldHintValue.asBoolean() : true);
                        }
                        AnnotationValue structuredContentValue = featureAnnotation.value("structuredContent");
                        if (structuredContentValue != null)
                            structuredContent = structuredContentValue.asBoolean();

                        if (DotNames.isMcpJavaAnnotation(featureAnnotation.name())) {
                            // java-mcp-annotations uses a flat outputSchemaFrom attribute
                            AnnotationValue outputSchemaFromValue = featureAnnotation.value("outputSchemaFrom");
                            if (outputSchemaFromValue != null
                                    && !outputSchemaFromValue.asClass().name().equals(DotNames.VOID)) {
                                outputSchemaFrom = outputSchemaFromValue.asClass();
                                outputSchemaGenerator = ClassType.create(GlobalOutputSchemaGenerator.class);
                            } else if (structuredContent) {
                                outputSchemaFrom = outputSchemaFromReturnType(method.returnType());
                                outputSchemaGenerator = ClassType.create(GlobalOutputSchemaGenerator.class);
                            }
                        } else {
                            AnnotationValue outputSchemaValue = featureAnnotation.value("outputSchema");
                            if (outputSchemaValue != null) {
                                AnnotationValue outputSchemaFromValue = outputSchemaValue.asNested().value("from");
                                if (outputSchemaFromValue != null) {
                                    outputSchemaFrom = outputSchemaFromValue.asClass();
                                } else {
                                    outputSchemaFrom = outputSchemaFromReturnType(method.returnType());
                                }
                                AnnotationValue outputSchemaGeneratorValue = outputSchemaValue.asNested()
                                        .value("generator");
                                if (outputSchemaGeneratorValue != null) {
                                    outputSchemaGenerator = outputSchemaGeneratorValue.asClass();
                                } else {
                                    outputSchemaGenerator = ClassType.create(GlobalOutputSchemaGenerator.class);
                                }
                            } else if (structuredContent) {
                                outputSchemaFrom = outputSchemaFromReturnType(method.returnType());
                                outputSchemaGenerator = ClassType.create(GlobalOutputSchemaGenerator.class);
                            }

                            AnnotationValue inputSchemaValue = featureAnnotation.value("inputSchema");
                            if (inputSchemaValue != null) {
                                AnnotationValue inputSchemaValueGeneratorValue = inputSchemaValue.asNested()
                                        .value("generator");
                                if (inputSchemaValueGeneratorValue != null) {
                                    inputSchemaGenerator = inputSchemaValueGeneratorValue.asClass();
                                } else {
                                    inputSchemaGenerator = ClassType.create(GlobalInputSchemaGenerator.class);
                                }
                            }
                        }
                    }

                    // @McpServer bindings
                    Set<String> servers = FeatureMethods.initServerBindings(config, beanArchiveIndex.getIndex(), method,
                            knownServerNames);

                    // Process metadata entries
                    AnnotationInstance metaField = method.declaredAnnotation(DotNames.META_FIELD);
                    if (metaField == null) {
                        metaField = method.declaredAnnotation(DotNames.MCPJAVA_META_FIELD);
                    }
                    if (metaField != null) {
                        addMetaField(metadata, metaField);
                    } else {
                        AnnotationInstance metaFields = method.declaredAnnotation(DotNames.META_FIELDS);
                        if (metaFields == null) {
                            metaFields = method.declaredAnnotation(DotNames.MCPJAVA_META_FIELDS);
                        }
                        if (metaFields != null) {
                            for (AnnotationInstance entry : metaFields.value().asNestedArray()) {
                                addMetaField(metadata, entry);
                            }
                        }
                    }

                    // Input/output guardrails
                    List<DotName> inputGuardrails = List.of();
                    List<DotName> outputGuardrails = List.of();
                    if (feature == TOOL) {
                        AnnotationInstance guardrails = method.declaredAnnotation(DotNames.TOOL_GUARDRAILS);
                        if (guardrails != null) {
                            AnnotationValue input = guardrails.value("input");
                            if (input != null) {
                                inputGuardrails = new ArrayList<>();
                                for (org.jboss.jandex.Type clazz : input.asClassArray()) {
                                    inputGuardrails.add(clazz.name());
                                }
                            }
                            AnnotationValue output = guardrails.value("output");
                            if (output != null) {
                                outputGuardrails = new ArrayList<>();
                                for (org.jboss.jandex.Type clazz : output.asClassArray()) {
                                    outputGuardrails.add(clazz.name());
                                }
                            }
                        }
                    }

                    // Icons
                    DotName iconsProvider = null;
                    AnnotationInstance icons = method.declaredAnnotation(DotNames.ICONS);
                    if (icons == null) {
                        icons = method.declaredAnnotation(DotNames.MCPJAVA_ICONS);
                    }
                    if (icons != null) {
                        AnnotationValue value = DotNames.isMcpJavaAnnotation(icons.name())
                                ? icons.value("iconProvider")
                                : icons.value();
                        if (value != null) {
                            iconsProvider = value.asClass().name();
                        }
                    }

                    if (feature == TOOL) {
                        for (String server : servers) {
                            McpServerBuildTimeConfig serverConfig = config.servers().get(server);
                            OptionalInt nameMaxLength = serverConfig.tools().nameMaxLength();
                            if (nameMaxLength.isPresent()
                                    && name.length() > nameMaxLength.getAsInt()) {
                                String message = "Tool name [%s] exceeds the maximum length of %s characters"
                                        .formatted(name, nameMaxLength.getAsInt());
                                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
                                break feature;
                            }
                            Optional<Pattern> namePattern = serverConfig.tools().namePattern();
                            if (namePattern.isPresent()
                                    && !namePattern.get().matcher(name).matches()) {
                                String message = "Tool name [%s] does not match the pattern: %s"
                                        .formatted(name, namePattern.get());
                                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
                                break feature;
                            }
                        }
                    }

                    FeatureMethodBuildItem fm = new FeatureMethodBuildItem(bean, method, invokerBuilder.build(), name,
                            title, description, uri, mimeType, size, feature, toolAnnotations,
                            servers, structuredContent,
                            outputSchemaFrom, outputSchemaGenerator, inputSchemaGenerator, resourceAnnotations,
                            cacheControl,
                            metadata,
                            inputGuardrails, outputGuardrails,
                            FeatureMethods.executionModel(method, transformedAnnotations),
                            iconsProvider);
                    features.produce(fm);
                    found.compute(feature, (f, list) -> {
                        if (list == null) {
                            list = new ArrayList<>();
                        }
                        list.add(fm);
                        return list;
                    });
                }
            }
        }

        // Check duplicate names - only report errors when features with the same name
        // have overlapping server bindings
        for (List<FeatureMethodBuildItem> featureMethods : found.values()) {
            Map<String, List<FeatureMethodBuildItem>> byName = featureMethods.stream()
                    .collect(Collectors.toMap(fm -> getDuplicateValidationName(fm, customArgumentProviders), List::of,
                            (v1, v2) -> {
                                List<FeatureMethodBuildItem> list = new ArrayList<>();
                                list.addAll(v1);
                                list.addAll(v2);
                                return list;
                            }));
            for (Entry<String, List<FeatureMethodBuildItem>> e : byName.entrySet()) {
                if (e.getValue().size() > 1) {
                    checkOverlappingServers(e.getKey(), e.getValue(), "Duplicate feature method", errors);
                }
            }
        }

        // Check duplicate uris for resources
        List<FeatureMethodBuildItem> resources = found.get(RESOURCE);
        if (resources != null) {
            Map<String, List<FeatureMethodBuildItem>> byUri = resources.stream()
                    .collect(Collectors.toMap(FeatureMethodBuildItem::getUri, List::of, (v1, v2) -> {
                        List<FeatureMethodBuildItem> list = new ArrayList<>();
                        list.addAll(v1);
                        list.addAll(v2);
                        return list;
                    }));
            for (Map.Entry<String, List<FeatureMethodBuildItem>> e : byUri.entrySet()) {
                if (e.getValue().size() > 1) {
                    checkOverlappingServers(e.getKey(), e.getValue(), "Duplicate resource uri", errors);
                }
            }
        }

        // Check duplicate uris for resource templates
        List<FeatureMethodBuildItem> resourceTemplates = found.get(RESOURCE_TEMPLATE);
        if (resourceTemplates != null) {
            Map<String, List<FeatureMethodBuildItem>> byUri = resourceTemplates.stream()
                    .collect(Collectors.toMap(FeatureMethodBuildItem::getUri, List::of, (v1, v2) -> {
                        List<FeatureMethodBuildItem> list = new ArrayList<>();
                        list.addAll(v1);
                        list.addAll(v2);
                        return list;
                    }));
            for (Map.Entry<String, List<FeatureMethodBuildItem>> e : byUri.entrySet()) {
                if (e.getValue().size() > 1) {
                    checkOverlappingServers(e.getKey(), e.getValue(), "Duplicate resource template uri", errors);
                }
            }
        }

        // Check existing prompts for completions
        List<FeatureMethodBuildItem> prompts = found.get(PROMPT);
        List<FeatureMethodBuildItem> promptCompletions = found.get(PROMPT_COMPLETE);
        if (promptCompletions != null) {
            for (FeatureMethodBuildItem completion : promptCompletions) {
                if (prompts == null || prompts.stream().noneMatch(p -> p.getName().equals(completion.getName()))) {
                    String message = "Prompt %s does not exist for completion: %s"
                            .formatted(completion.getName(), completion);
                    errors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
                }
            }
        }

        // Check existing resource templates for completions
        List<FeatureMethodBuildItem> resourceTemplateCompletions = found.get(RESOURCE_TEMPLATE_COMPLETE);
        if (resourceTemplateCompletions != null) {
            for (FeatureMethodBuildItem completion : resourceTemplateCompletions) {
                if (resourceTemplates == null
                        || resourceTemplates.stream().noneMatch(p -> p.getName().equals(completion.getName()))) {
                    String message = "Resource template %s does not exist for completion: %s"
                            .formatted(completion.getName(), completion);
                    errors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
                }
            }
        }
    }

    @BuildStep
    void validateGuardrailsAndIconProviders(BeanArchiveIndexBuildItem beanArchiveIndex,
            List<FeatureMethodBuildItem> featureMethods,
            ValidationPhaseBuildItem validationPhase,
            BuildProducer<ValidationErrorBuildItem> errors,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClasses) {
        for (FeatureMethodBuildItem featureMethod : featureMethods) {
            if (featureMethod.isTool()) {
                for (DotName inputGuardRail : featureMethod.getInputGuardrails()) {
                    validateGuardrail(beanArchiveIndex.getIndex(), featureMethod, inputGuardRail,
                            validationPhase.getContext(),
                            errors, reflectiveClasses);
                }
                for (DotName outputGuardRail : featureMethod.getOutputGuardrails()) {
                    validateGuardrail(beanArchiveIndex.getIndex(), featureMethod, outputGuardRail,
                            validationPhase.getContext(),
                            errors, reflectiveClasses);
                }
            }
            DotName iconsProviderClazzName = featureMethod.getIconsProvider();
            if (iconsProviderClazzName != null) {
                validateBeanOrPublicNoArgsConstructor("IconsProvider", iconsProviderClazzName, declaredOn(featureMethod),
                        beanArchiveIndex.getIndex(),
                        validationPhase.getContext(), errors, reflectiveClasses);
            }
        }
        validateGlobalGuardrails(beanArchiveIndex.getIndex(), validationPhase.getContext(), errors);
    }

    private void validateGlobalGuardrails(IndexView index, ValidationContext validationContext,
            BuildProducer<ValidationErrorBuildItem> errors) {
        Set<DotName> globalGuardrailClassBeans = new HashSet<>();
        for (BeanInfo bean : validationContext.beans().withQualifier(DotNames.GLOBAL_GUARDRAIL)) {
            if (bean.isClassBean()) {
                globalGuardrailClassBeans.add(bean.getImplClazz().name());
            }
            if (!bean.hasType(DotNames.TOOL_INPUT_GUARDRAIL) && !bean.hasType(DotNames.TOOL_OUTPUT_GUARDRAIL)) {
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                        "Global guardrail must implement %s or %s: %s".formatted(DotNames.TOOL_INPUT_GUARDRAIL,
                                DotNames.TOOL_OUTPUT_GUARDRAIL, bean))));
            }
            // @SupportedExecutionModels is declared on a class: the bean class, or the declared type of a producer
            DotName typeName;
            if (bean.isProducerMethod()) {
                typeName = bean.getTarget().get().asMethod().returnType().name();
            } else if (bean.isProducerField()) {
                typeName = bean.getTarget().get().asField().type().name();
            } else {
                typeName = bean.getImplClazz() != null ? bean.getImplClazz().name() : null;
            }
            ClassInfo clazz = typeName != null ? index.getClassByName(typeName) : null;
            if (clazz == null || clazz.isInterface()) {
                // Cannot be validated
                continue;
            }
            AnnotationInstance supportedExecutionModels = clazz.declaredAnnotation(DotNames.SUPPORTED_EXEC_MODELS);
            if (supportedExecutionModels != null && supportedExecutionModels.value() != null) {
                Set<String> supported = Set.of(supportedExecutionModels.value().asEnumArray());
                for (ExecutionModel model : ExecutionModel.values()) {
                    if (!supported.contains(model.toString())) {
                        errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                                "Global guardrail %s must support all execution models but %s is not supported"
                                        .formatted(bean, model))));
                        break;
                    }
                }
            }
        }
        // A class annotated with @GlobalGuardrail that is not a bean
        for (AnnotationInstance annotation : index.getAnnotations(DotNames.GLOBAL_GUARDRAIL)) {
            if (annotation.target().kind() == AnnotationTarget.Kind.CLASS
                    && !globalGuardrailClassBeans.contains(annotation.target().asClass().name())) {
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                        "Global guardrail must be a CDI bean: " + annotation.target())));
            }
        }
    }

    private static String declaredOn(FeatureMethodBuildItem featureMethod) {
        return featureMethod.getMethod().declaringClass().name() + "#" + featureMethod.getMethod().name() + "()";
    }

    private void validateBeanOrPublicNoArgsConstructor(String componentType,
            DotName clazzName,
            String declaredOn,
            IndexView index,
            ValidationContext validationContext,
            BuildProducer<ValidationErrorBuildItem> errors,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClasses) {
        ClassInfo clazz = index.getClassByName(clazzName);
        if (clazz != null) {
            List<BeanInfo> beans = validationContext.beans().withBeanType(clazzName).collect();
            if (beans.size() > 1) {
                String message = String.format(
                        "There must be exactly one bean that matches %s: \"%s\" declared on: %s; beans: %s",
                        componentType,
                        clazzName,
                        declaredOn,
                        beans);
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
            } else if (beans.isEmpty()) {
                if (clazz.nestingType() == NestingType.INNER && !Modifier.isStatic(clazz.flags())) {
                    errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                            componentType + " implementations must not be inner classes: "
                                    + clazz)));
                } else {
                    MethodInfo noArgsConstructor = clazz.method("<init>");
                    if (noArgsConstructor == null || !Modifier.isPublic(noArgsConstructor.flags())) {
                        errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                                componentType
                                        + " implementations must be CDI beans, or declare a public no-args constructor: "
                                        + clazz)));
                    } else {
                        // Also register the component for reflection
                        reflectiveClasses
                                .produce(ReflectiveClassBuildItem.builder(clazzName.toString())
                                        .constructors().build());
                    }
                }
            }
        }
    }

    @BuildStep
    void addMetricsSupport(BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            Optional<MetricsCapabilityBuildItem> metricsCapability) {
        if (metricsCapability.map(m -> m.metricsSupported(MetricsFactory.MICROMETER)).orElse(false)) {
            additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(MicrometerMcpMetrics.class));
        }
    }

    @BuildStep
    void addTracingSupport(BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            Optional<OpenTelemetrySdkBuildItem> openTelemetrySdk) {
        if (openTelemetrySdk.filter(OpenTelemetrySdkBuildItem::isTracingBuildTimeEnabled).isPresent()) {
            additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(McpTracingInstrumenter.class));
        }
    }

    private void validateGuardrail(IndexView index, FeatureMethodBuildItem featureMethod, DotName guardrailClazzName,
            ValidationContext validationContext, BuildProducer<ValidationErrorBuildItem> errors,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClasses) {
        validateBeanOrPublicNoArgsConstructor("Guardrail", guardrailClazzName, declaredOn(featureMethod), index,
                validationContext, errors, reflectiveClasses);

        ClassInfo clazz = index.getClassByName(guardrailClazzName);
        if (clazz != null) {
            AnnotationInstance supportedExecutionModels = clazz.declaredAnnotation(DotNames.SUPPORTED_EXEC_MODELS);
            if (supportedExecutionModels != null) {
                for (String supportedModel : supportedExecutionModels.value().asEnumArray()) {
                    if (supportedModel.equals(featureMethod.getExecutionModel().toString())) {
                        return;
                    }
                }
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                        "Guardrail %s does not support the execution model %s of %s#%s()".formatted(guardrailClazzName,
                                featureMethod.getExecutionModel(), featureMethod.getMethod().declaringClass(),
                                featureMethod.getMethod().name()))));
            }
        }
    }

    private void addMetaField(Map<String, String> metadata, AnnotationInstance metaEntry) {
        AnnotationValue prefixValue = metaEntry.value("prefix");
        String name = metaEntry.value("name").asString();
        MetaKey key = new MetaKey(prefixValue != null ? prefixValue.asString() : null, name);
        metadata.put(key.toString(), coerceJsonValue(metaEntry));
    }

    /**
     * Coerces the {@code value}/{@code type} pair of a {@code @MetaField} or {@code @McpExtensionSetting} annotation into a
     * JSON-encoded value (a string that can be reconstructed at runtime with {@code Json.decodeValue(...)}).
     */
    private static String coerceJsonValue(AnnotationInstance entry) {
        String value = entry.value("value").asString();
        AnnotationValue typeValue = entry.value("type");
        MetaField.Type type = typeValue != null ? MetaField.Type.valueOf(typeValue.asEnum()) : MetaField.Type.STRING;
        return switch (type) {
            case STRING -> Json.encode(value);
            case BOOLEAN, INT -> value;
            case JSON -> {
                // Try to parse the JSON first
                try {
                    Json.decodeValue(value);
                } catch (DecodeException e) {
                    throw new IllegalArgumentException("Invalid JSON value: " + value);
                }
                yield value;
            }
            default -> throw new IllegalArgumentException("Unexpected value: " + type);
        };
    }

    /**
     * Scans for {@link io.quarkiverse.mcp.server.McpExtension} classes and collects their id, server bindings and settings
     * object (declared with {@link io.quarkiverse.mcp.server.McpExtensionSetting}).
     */
    @BuildStep
    void collectExtensions(McpServersBuildTimeConfig config,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            List<ServerNameBuildItem> serverNames,
            BuildProducer<ExtensionBuildItem> extensions,
            BuildProducer<ValidationErrorBuildItem> errors) {
        IndexView index = beanArchiveIndex.getIndex();
        Set<String> knownServerNames = serverNames.stream().map(ServerNameBuildItem::getName)
                .collect(Collectors.toUnmodifiableSet());
        List<ExtensionBuildItem> found = new ArrayList<>();
        for (AnnotationInstance annotation : index.getAnnotations(DotNames.MCP_EXTENSION)) {
            if (annotation.target().kind() != AnnotationTarget.Kind.CLASS) {
                continue;
            }
            ClassInfo clazz = annotation.target().asClass();
            String id = annotation.value("id").asString();
            if (id == null || id.isBlank()) {
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                        "@McpExtension declared on " + clazz.name() + " must define a non-blank id")));
                continue;
            }
            // Per the spec, the extension id follows the _meta key naming rules and the prefix is mandatory,
            // e.g. "io.modelcontextprotocol/skills"
            try {
                if (MetaKey.from(id).prefix() == null) {
                    errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                            "@McpExtension id [" + id + "] declared on " + clazz.name()
                                    + " must include a mandatory prefix, e.g. \"io.modelcontextprotocol/skills\"")));
                    continue;
                }
            } catch (IllegalArgumentException e) {
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                        "@McpExtension id [" + id + "] declared on " + clazz.name()
                                + " is not a valid _meta key: " + e.getMessage())));
                continue;
            }
            Set<String> servers;
            try {
                servers = FeatureMethods.initServerBindings(config, index, clazz, knownServerNames);
            } catch (IllegalStateException e) {
                errors.produce(new ValidationErrorBuildItem(e));
                continue;
            }
            // Collect the settings annotations (single or repeatable)
            List<AnnotationInstance> settingAnnotations = new ArrayList<>();
            AnnotationInstance setting = clazz.declaredAnnotation(DotNames.MCP_EXTENSION_SETTING);
            if (setting != null) {
                settingAnnotations.add(setting);
            } else {
                AnnotationInstance repeatable = clazz.declaredAnnotation(DotNames.MCP_EXTENSION_SETTINGS);
                if (repeatable != null) {
                    Collections.addAll(settingAnnotations, repeatable.value().asNestedArray());
                }
            }
            // A setting name is an ordinary JSON object key (extension-defined schema); it only has to be non-blank
            // and unique within the extension
            Map<String, String> settings = new HashMap<>();
            boolean settingsValid = true;
            for (AnnotationInstance entry : settingAnnotations) {
                AnnotationValue nameValue = entry.value("name");
                String name = nameValue != null ? nameValue.asString() : null;
                if (name == null || name.isBlank()) {
                    errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                            "@McpExtensionSetting declared on " + clazz.name() + " must define a non-blank name")));
                    settingsValid = false;
                    continue;
                }
                if (settings.containsKey(name)) {
                    errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                            "Duplicate @McpExtensionSetting name [" + name + "] declared on " + clazz.name())));
                    settingsValid = false;
                    continue;
                }
                settings.put(name, coerceJsonValue(entry));
            }
            if (!settingsValid) {
                continue;
            }
            found.add(new ExtensionBuildItem(id, servers, settings, clazz));
        }

        // Fail if two extensions share the same id and overlapping server bindings
        Map<String, List<ExtensionBuildItem>> byId = found.stream()
                .collect(Collectors.groupingBy(ExtensionBuildItem::getId));
        for (Entry<String, List<ExtensionBuildItem>> e : byId.entrySet()) {
            List<ExtensionBuildItem> group = e.getValue();
            for (int i = 0; i < group.size(); i++) {
                for (int j = i + 1; j < group.size(); j++) {
                    if (!Collections.disjoint(group.get(i).getServers(), group.get(j).getServers())) {
                        errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                                "Duplicate MCP extension id [" + e.getKey() + "] found for:\n\t"
                                        + group.stream().map(Object::toString).collect(Collectors.joining("\n\t")))));
                    }
                }
            }
        }

        found.forEach(extensions::produce);
    }

    private Type outputSchemaFromReturnType(Type returnType) {
        if (DotNames.isAsyncType(returnType.name())) {
            return returnType.asParameterizedType().arguments().get(0);
        }
        return returnType;
    }

    private Content.Annotations parseResourceAnnotations(AnnotationInstance featureAnnotation) {
        AnnotationValue annotationsValue = featureAnnotation.value("annotations");
        if (annotationsValue != null) {
            AnnotationInstance annotationsAnnotation = annotationsValue.asNested();
            AnnotationValue audienceValue = annotationsAnnotation.value("audience");
            List<Role> audience = List.of();
            if (audienceValue != null) {
                audience = new ArrayList<>();
                for (String r : audienceValue.asEnumArray()) {
                    audience.add(Role.valueOf(r));
                }
            }
            AnnotationValue lastModifiedValue = annotationsAnnotation.value("lastModified");
            AnnotationValue priorityValue = annotationsAnnotation.value("priority");
            return new Content.Annotations(audience, lastModifiedValue != null ? lastModifiedValue.asString() : null,
                    priorityValue != null ? priorityValue.asDouble() : null);
        }
        return null;
    }

    private CacheControl parseCacheControl(AnnotationInstance featureAnnotation) {
        AnnotationValue cacheControlValue = featureAnnotation.value("cacheControl");
        if (cacheControlValue != null) {
            AnnotationInstance cc = cacheControlValue.asNested();
            AnnotationValue ttlMsValue = cc.value("ttlMs");
            long ttlMs = ttlMsValue != null ? ttlMsValue.asLong() : -1;
            if (ttlMs < 0) {
                return null;
            }
            AnnotationValue cacheScopeValue = cc.value("cacheScope");
            CacheScope scope = cacheScopeValue != null ? CacheScope.valueOf(cacheScopeValue.asEnum()) : CacheScope.PUBLIC;
            return new CacheControl(ttlMs, scope);
        }
        return null;
    }

    private String getDuplicateValidationName(FeatureMethodBuildItem featureMethod,
            Map<DotName, FeatureArgumentProviderBuildItem> customArgumentProviders) {
        if (featureMethod.getFeature() == PROMPT_COMPLETE || featureMethod.getFeature() == RESOURCE_TEMPLATE_COMPLETE) {
            MethodParameterInfo argument = featureMethod.getMethod().parameters().stream()
                    .filter(p -> FeatureArguments.providerFrom(p.type(), customArgumentProviders) == Provider.PARAMS)
                    .findFirst().orElseThrow();
            String argumentName = argument.name();
            AnnotationInstance completeArg = argument.declaredAnnotation(DotNames.COMPLETE_ARG);
            if (completeArg != null) {
                AnnotationValue value = completeArg.value();
                if (value != null) {
                    argumentName = value.asString();
                }
            }
            return featureMethod.getName() + argumentName;
        }
        return featureMethod.getName();
    }

    private void checkOverlappingServers(String key, List<FeatureMethodBuildItem> features, String errorPrefix,
            BuildProducer<ValidationErrorBuildItem> errors) {
        for (int i = 0; i < features.size(); i++) {
            for (int j = i + 1; j < features.size(); j++) {
                if (!Collections.disjoint(features.get(i).getServers(), features.get(j).getServers())) {
                    String message = "%s found for %s:\n\t%s"
                            .formatted(errorPrefix, key,
                                    features.stream().map(Object::toString).collect(Collectors.joining("\n\t")));
                    errors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
                    return;
                }
            }
        }
    }

    @Record(RUNTIME_INIT)
    @BuildStep
    void generateMetadata(McpServerRecorder recorder,
            RecorderContext recorderContext,
            BeanDiscoveryFinishedBuildItem beanDiscovery,
            List<FeatureMethodBuildItem> featureMethods,
            List<DefaultValueConverterBuildItem> defaultValueConverters,
            List<FeatureArgumentProviderBuildItem> customArguments,
            List<ServerNameBuildItem> serverNames,
            List<ExtensionBuildItem> extensions,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            BuildProducer<GeneratedClassBuildItem> generatedClasses,
            BuildProducer<GeneratedResourceBuildItem> generatedResources,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClasses) {

        Map<DotName, FeatureArgumentProviderBuildItem> customArgumentProviders = customArgumentProviders(customArguments);

        // Note that the generated McpMetadata impl must be considered an application
        // class
        // so that it can see the generated invokers
        ClassOutput classOutput = new GeneratedClassGizmo2Adaptor(generatedClasses, generatedResources, true);
        Gizmo gizmo = Gizmo.create(classOutput)
                .withDebugInfo(false)
                .withParameters(false);

        ManagerUsage managerUsage = analyzeManagerUsage(beanDiscovery);

        String metadataClassName = "io.quarkiverse.mcp.server.runtime.McpMetadata_Impl";
        gizmo.class_(metadataClassName, cc -> {
            cc.implements_(McpMetadata.class);
            cc.defaultConstructor();

            // McpMetadata.isResourceManagerUsed()
            cc.method("isResourceManagerUsed", mc -> {
                mc.returning(boolean.class);
                mc.body(bc -> bc.return_(managerUsage.resources()));
            });

            // McpMetadata.isResourceTemplateManagerUsed()
            cc.method("isResourceTemplateManagerUsed", mc -> {
                mc.returning(boolean.class);
                mc.body(bc -> bc.return_(managerUsage.resourceTemplates()));
            });

            // McpMetadata.isPromptManagerUsed()
            cc.method("isPromptManagerUsed", mc -> {
                mc.returning(boolean.class);
                mc.body(bc -> bc.return_(managerUsage.prompts()));
            });

            // McpMetadata.isToolManagerUsed()
            cc.method("isToolManagerUsed", mc -> {
                mc.returning(boolean.class);
                mc.body(bc -> bc.return_(managerUsage.tools()));
            });

            AtomicInteger counter = new AtomicInteger();

            // McpMetadata.prompts()
            cc.method("prompts", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem prompt : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isPrompt)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(
                                        processFeatureMethod(counter, cc, prompt,
                                                prompt.getMethod().hasDeclaredAnnotation(DotNames.MCPJAVA_PROMPT)
                                                        ? DotNames.MCPJAVA_PROMPT_ARG
                                                        : DotNames.PROMPT_ARG,
                                                PromptArg.ELEMENT_NAME, beanArchiveIndex.getIndex(), customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.promptCompletions()
            cc.method("promptCompletions", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem promptCompletion : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isPromptComplete)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(
                                        processFeatureMethod(counter, cc, promptCompletion,
                                                promptCompletion.getMethod()
                                                        .hasDeclaredAnnotation(DotNames.MCPJAVA_COMPLETE_PROMPT)
                                                                ? DotNames.MCPJAVA_COMPLETE_ARG
                                                                : DotNames.COMPLETE_ARG,
                                                CompleteArg.ELEMENT_NAME, beanArchiveIndex.getIndex(), customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.tools()
            cc.method("tools", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem tool : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isTool)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(processFeatureMethod(counter, cc, tool,
                                        tool.getMethod().hasDeclaredAnnotation(DotNames.LANGCHAIN4J_TOOL)
                                                ? DotNames.LANGCHAIN4J_P
                                                : tool.getMethod().hasDeclaredAnnotation(DotNames.MCPJAVA_TOOL)
                                                        ? DotNames.MCPJAVA_TOOL_ARG
                                                        : DotNames.TOOL_ARG,
                                        ToolArg.ELEMENT_NAME, beanArchiveIndex.getIndex(), customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.resources()
            cc.method("resources", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem resource : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isResource)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(
                                        processFeatureMethod(counter, cc, resource, null, null, beanArchiveIndex.getIndex(),
                                                customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.resourceTemplates()
            cc.method("resourceTemplates", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem resourceTemplate : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isResourceTemplate)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(
                                        processFeatureMethod(counter, cc, resourceTemplate,
                                                resourceTemplate.getMethod()
                                                        .hasDeclaredAnnotation(DotNames.MCPJAVA_RESOURCE_TEMPLATE)
                                                                ? DotNames.MCPJAVA_RESOURCE_TEMPLATE_ARG
                                                                : DotNames.RESOURCE_TEMPLATE_ARG,
                                                ResourceTemplateArg.ELEMENT_NAME, beanArchiveIndex.getIndex(),
                                                customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.resourceTemplateCompletions()
            cc.method("resourceTemplateCompletions", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem resourceTemplateCompletion : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isResourceTemplateComplete)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(
                                        processFeatureMethod(counter, cc, resourceTemplateCompletion,
                                                resourceTemplateCompletion.getMethod()
                                                        .hasDeclaredAnnotation(
                                                                DotNames.MCPJAVA_COMPLETE_RESOURCE_TEMPLATE)
                                                                        ? DotNames.MCPJAVA_COMPLETE_ARG
                                                                        : DotNames.COMPLETE_ARG,
                                                CompleteArg.ELEMENT_NAME, beanArchiveIndex.getIndex(), customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.notifications()
            cc.method("notifications", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem notification : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isNotification)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(
                                        processFeatureMethod(counter, cc, notification, null, null,
                                                beanArchiveIndex.getIndex(), customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.extensionMethods()
            cc.method("extensionMethods", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (FeatureMethodBuildItem extensionMethod : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isExtensionMethod)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        // ret.add(meta$123());
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.invokeVirtual(
                                        processFeatureMethod(counter, cc, extensionMethod,
                                                DotNames.MCP_EXTENSION_METHOD_ARG, McpExtensionMethodArg.ELEMENT_NAME,
                                                beanArchiveIndex.getIndex(), customArgumentProviders),
                                        cc.this_()));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.extensions()
            cc.method("extensions", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (ExtensionBuildItem extension : extensions.stream()
                            .sorted(Comparator.comparing(ExtensionBuildItem::getId))
                            .toList()) {
                        Expr servers = bc.setOf(extension.getServers().stream()
                                .sorted()
                                .map(Const::of)
                                .toList());
                        Map<String, String> extSettings = extension.getSettings();
                        Expr settings;
                        if (extSettings.isEmpty()) {
                            settings = bc.mapOf();
                        } else {
                            settings = bc.invokeStatic(MD_Map.ofEntries, bc.newArray(Entry.class, extSettings.entrySet()
                                    .stream()
                                    .sorted(Comparator.comparing(Entry::getKey))
                                    .map(e -> bc.mapEntry(Const.of(e.getKey()), Const.of(e.getValue())))
                                    .toList()));
                        }
                        // ret.add(new ExtensionMetadata(id, servers, settings));
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.new_(ExtensionMetadata.class, Const.of(extension.getId()), servers, settings));
                    }
                    bc.return_(ret);
                });
            });

            // McpMetadata.defaultValueConverters()
            cc.method("defaultValueConverters", mc -> {
                mc.returning(Map.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(HashMap.class));
                    List<DefaultValueConverterBuildItem> sortedConverters = defaultValueConverters.stream()
                            .sorted(Comparator.comparing(DefaultValueConverterBuildItem::getClassName))
                            .toList();
                    for (DefaultValueConverterBuildItem converter : sortedConverters) {
                        LocalVar converterType = RuntimeTypeCreator.of(bc)
                                .withIndex(beanArchiveIndex.getIndex())
                                .create(converter.getArgumentType());
                        bc.withMap(ret).put(converterType, bc.new_(ClassDesc.of(converter.getClassName())));
                    }
                    bc.return_(ret);
                });

            });

            // McpMetadata.serverNames()
            cc.method("serverNames", mc -> {
                mc.returning(Set.class);
                mc.body(bc -> {
                    bc.return_(bc.setOf(serverNames.stream()
                            .map(ServerNameBuildItem::getName)
                            .distinct()
                            .sorted()
                            .map(Const::of)
                            .toList()));
                });
            });

            // McpMetadata.toolArgumentHolders()
            // Generated tool argument holders are used to workaround a limitation of
            // com.github.victools.jsonschema.generator.SchemaGenerator
            // that can only consume java.lang.reflect.Type
            cc.method("toolArgumentHolders", mc -> {
                mc.returning(Map.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(HashMap.class));
                    for (FeatureMethodBuildItem tool : featureMethods.stream()
                            .filter(FeatureMethodBuildItem::isTool)
                            .sorted(FeatureMethodBuildItem.NAME_COMPARATOR)
                            .toList()) {
                        String generatedClassName = generateToolArgsHolder(gizmo, tool, classOutput, reflectiveClasses,
                                beanArchiveIndex.getIndex(), customArgumentProviders);
                        if (generatedClassName != null) {
                            for (String server : tool.getServers()) {
                                bc.withMap(ret).put(
                                        bc.new_(FeatureKey.class, Const.of(tool.getName()), Const.of(server)),
                                        Const.of(ClassDesc.of(generatedClassName)));
                            }
                        }
                    }
                    bc.return_(ret);
                });
            });

        });

        syntheticBeans.produce(SyntheticBeanBuildItem.configure(McpMetadata.class)
                .scope(Singleton.class)
                .setRuntimeInit()
                .runtimeValue(recorderContext.newInstance(metadataClassName))
                .done());
    }

    private ManagerUsage analyzeManagerUsage(BeanDiscoveryFinishedBuildItem beanDiscovery) {
        boolean isResourceManagerUsed = false;
        boolean isResourceTemplateManagerUsed = false;
        boolean isPromptManagerUsed = false;
        boolean isToolManagerUsed = false;
        for (InjectionPointInfo ip : beanDiscovery.getInjectionPoints()) {
            DotName requiredType = ip.getRequiredType().name();
            if (requiredType.equals(DotNames.RESOURCE_MANAGER)) {
                isResourceManagerUsed = true;
            } else if (requiredType.equals(DotNames.RESOURCE_TEMPLATE_MANAGER)) {
                isResourceTemplateManagerUsed = true;
            } else if (requiredType.equals(DotNames.PROMPT_MANAGER)) {
                isPromptManagerUsed = true;
            } else if (requiredType.equals(DotNames.TOOL_MANAGER)) {
                isToolManagerUsed = true;
            }
        }
        return new ManagerUsage(isResourceManagerUsed, isResourceTemplateManagerUsed, isPromptManagerUsed,
                isToolManagerUsed);
    }

    private record ManagerUsage(boolean resources, boolean resourceTemplates, boolean prompts, boolean tools) {
    }

    private static final char[] INVALID_JVM_FIELD_NAME_CHARS = { '.', ';', '[', '/' };

    private static boolean isSimpleType(Type type, IndexView index) {
        if (type.kind() == Kind.PRIMITIVE) {
            return true;
        }
        if (PrimitiveType.isBox(type)) {
            return true;
        }
        DotName name = type.name();
        if (DotNames.STRING.equals(name)) {
            return true;
        }
        if (FeatureArguments.isOptionalType(name)) {
            if (DotNames.OPTIONAL.equals(name)) {
                return isSimpleType(type.asParameterizedType().arguments().get(0), index);
            }
            // OptionalInt, OptionalLong, OptionalDouble
            return true;
        }
        ClassInfo classInfo = index.getClassByName(name);
        return classInfo != null && classInfo.isEnum();
    }

    private String generateToolArgsHolder(Gizmo gizmo, FeatureMethodBuildItem tool,
            ClassOutput classOutput, BuildProducer<ReflectiveClassBuildItem> reflectiveClasses, IndexView index,
            Map<DotName, FeatureArgumentProviderBuildItem> customArgumentProviders) {
        // Generate a holder for each tool with at least one serialized argument that either:
        // - is annotated with any other annotation than @ToolArg, @P, @McpJavaToolArg
        // - has a non-simple type (i.e. not a primitive, wrapper, String, enum, or Optional of those)
        boolean generateHolder = false;
        List<MethodParameterInfo> serializedArguments = new ArrayList<>();
        for (MethodParameterInfo param : tool.getMethod().parameters()) {
            if (FeatureArguments.providerFrom(param.type(), customArgumentProviders) == Provider.PARAMS) {
                serializedArguments.add(param);
                if (!generateHolder) {
                    List<AnnotationInstance> annotations = param.declaredAnnotations();
                    if (!annotations.isEmpty()
                            && annotations.stream().anyMatch(a -> !a.name().equals(DotNames.TOOL_ARG)
                                    && !a.name().equals(DotNames.LANGCHAIN4J_P)
                                    && !a.name().equals(DotNames.MCPJAVA_TOOL_ARG))) {
                        generateHolder = true;
                    } else if (!isSimpleType(param.type(), index)) {
                        generateHolder = true;
                    }
                }
            }
        }
        if (!generateHolder) {
            return null;
        }

        DotName argAnnotationName = tool.getMethod().hasDeclaredAnnotation(DotNames.LANGCHAIN4J_TOOL)
                ? DotNames.LANGCHAIN4J_P
                : tool.getMethod().hasDeclaredAnnotation(DotNames.MCPJAVA_TOOL)
                        ? DotNames.MCPJAVA_TOOL_ARG
                        : DotNames.TOOL_ARG;

        // org.example.MyTool_foo
        String className = tool.getMethod().declaringClass().name().toString() + "_" + tool.getName();
        LOG.debugf("Generate tool arguments holder: %s", className);
        reflectiveClasses.produce(ReflectiveClassBuildItem.builder(className).fields().build());
        gizmo.class_(className, cc -> {
            cc.defaultConstructor();
            for (MethodParameterInfo param : serializedArguments) {
                String fieldName = resolveEffectiveArgName(param, argAnnotationName);
                validateFieldName(fieldName, param, tool);
                cc.field(fieldName, fc -> {
                    fc.public_();
                    // Unwrap Optional<T> to T so that victools does not generate a nullable type
                    Type paramType = param.type();
                    if (DotNames.OPTIONAL.equals(paramType.name())) {
                        paramType = paramType.asParameterizedType().arguments().get(0);
                    }
                    fc.setType(Jandex2Gizmo.genericTypeOf(paramType));
                    for (AnnotationInstance annotation : param.declaredAnnotations()) {
                        Jandex2Gizmo.addAnnotation(fc, annotation, index);
                    }
                });
            }
        });
        return className;
    }

    private String resolveEffectiveArgName(MethodParameterInfo param, DotName argAnnotationName) {
        AnnotationInstance argAnnotation = param.declaredAnnotation(argAnnotationName);
        if (argAnnotation != null) {
            // For LangChain4j @P, "value" is an alias of "description"; the name comes from "name"
            AnnotationValue nameValue = argAnnotation.value("name");
            if (nameValue != null && !ToolArg.ELEMENT_NAME.equals(nameValue.asString())) {
                return nameValue.asString();
            }
        }
        return param.name();
    }

    private void validateFieldName(String name, MethodParameterInfo param, FeatureMethodBuildItem tool) {
        if (name == null || name.isEmpty()) {
            return;
        }
        for (char invalid : INVALID_JVM_FIELD_NAME_CHARS) {
            if (name.indexOf(invalid) >= 0) {
                throw new IllegalStateException(
                        "Invalid argument name '%s' for parameter '%s' of method %s#%s() - the name must not contain '%c'"
                                .formatted(name, param.name(),
                                        tool.getMethod().declaringClass().name(),
                                        tool.getMethod().name(),
                                        invalid));
            }
        }
    }

    @BuildStep
    void registerForReflection(List<FeatureMethodBuildItem> featureMethods,
            List<DefaultValueConverterBuildItem> defaultValueConverters,
            List<FeatureArgumentProviderBuildItem> customArguments,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClasses,
            BuildProducer<ReflectiveHierarchyBuildItem> reflectiveHierarchies,
            BuildProducer<ReflectiveMethodBuildItem> reflectiveMethods) {
        Map<DotName, FeatureArgumentProviderBuildItem> customArgumentProviders = customArgumentProviders(customArguments);
        // JsonObject.encode() may use Jackson under the hood which requires reflection
        for (FeatureMethodBuildItem m : featureMethods) {
            org.jboss.jandex.Type returnType = m.getMethod().returnType();
            if (DotNames.isAsyncType(returnType.name()) && returnType.kind() == Kind.PARAMETERIZED_TYPE) {
                returnType = returnType.asParameterizedType().arguments().get(0);
            }
            if (DotNames.LIST.equals(returnType.name()) && returnType.kind() == Kind.PARAMETERIZED_TYPE) {
                returnType = returnType.asParameterizedType().arguments().get(0);
            }
            if (FeatureMethods.isReturnTypeReflectionNeeded(returnType.name())) {
                reflectiveHierarchies.produce(ReflectiveHierarchyBuildItem.builder(m.getMethod().returnType()).build());
            }
            for (org.jboss.jandex.Type paramType : m.getMethod().parameterTypes()) {
                if (FeatureMethods.isParamTypeReflectionNeeded(paramType, customArgumentProviders)) {
                    reflectiveHierarchies.produce(ReflectiveHierarchyBuildItem.builder(paramType).build());
                }
            }
            reflectiveMethods.produce(new ReflectiveMethodBuildItem(m.getMethod()));
        }

        // Register all default value converters
        reflectiveClasses.produce(ReflectiveClassBuildItem.builder(defaultValueConverters.stream()
                .map(DefaultValueConverterBuildItem::getClassName).toArray(String[]::new))
                .constructors()
                .build());

        // Various classes serialized by Jackson
        reflectiveClasses.produce(ReflectiveClassBuildItem.builder(
                Content.class,
                Content.Annotations.class,
                TextContent.class,
                ResourceLink.class,
                ImageContent.class,
                EmbeddedResource.class,
                AudioContent.class,
                PromptResponse.class,
                PromptMessage.class,
                ToolResponse.class,
                FeatureMethodInfo.class,
                FeatureArgument.class,
                ResourceResponse.class,
                ResourceContents.class,
                TextResourceContents.class,
                BlobResourceContents.class,
                Role.class,
                SamplingMessage.class,
                ModelPreferences.class,
                ModelHint.class,
                IncludeContext.class,
                SamplingRequestImpl.class,
                Icon.class,
                McpObjectMapperCustomizer.ResourceResponseMixin.class)
                .methods().build());
        reflectiveHierarchies.produce(ReflectiveHierarchyBuildItem.builder(List.class).build());
        reflectiveHierarchies.produce(ReflectiveHierarchyBuildItem.builder(Map.class).build());
    }

    @BuildStep
    AdditionalIndexedClassesBuildItem indexBuiltinDefaultValueConverters() {
        return new AdditionalIndexedClassesBuildItem(BuiltinDefaultValueConverters.class.getName(),
                BuiltinDefaultValueConverters.BooleanConverter.class.getName(),
                BuiltinDefaultValueConverters.ByteConverter.class.getName(),
                BuiltinDefaultValueConverters.ShortConverter.class.getName(),
                BuiltinDefaultValueConverters.IntegerConverter.class.getName(),
                BuiltinDefaultValueConverters.LongConverter.class.getName(),
                BuiltinDefaultValueConverters.FloatConverter.class.getName(),
                BuiltinDefaultValueConverters.DoubleConverter.class.getName(),
                BuiltinDefaultValueConverters.CharacterConverter.class.getName());
    }

    @BuildStep
    public void collectDefaultValueConverters(CombinedIndexBuildItem combinedIndex,
            BuildProducer<DefaultValueConverterBuildItem> converters) {

        Map<org.jboss.jandex.Type, List<DefaultValueConverterBuildItem>> found = new HashMap<>();
        for (ClassInfo converter : combinedIndex.getIndex().getAllKnownImplementations(DefaultValueConverter.class)) {
            if (converter.isAbstract()) {
                continue;
            }
            if (!Modifier.isPublic(converter.flags())) {
                LOG.warnf("Non-public default value converter ignored: %s", converter);
                continue;
            }
            if (!converter.hasNoArgsConstructor()) {
                LOG.warnf("Default value converter that does not declare a no-args constructor ignored: %s", converter);
                continue;
            }
            int priority;
            AnnotationInstance priorityAnnotation = converter.annotation(Priority.class);
            if (priorityAnnotation != null) {
                priority = priorityAnnotation.value().asInt();
            } else {
                priority = 0;
            }
            List<org.jboss.jandex.Type> typeParams = JandexUtil.resolveTypeParameters(converter.name(),
                    DotNames.DEFAULT_VALUE_CONVERTER, combinedIndex.getComputingIndex());
            org.jboss.jandex.Type argumentType = typeParams.get(0);
            found.compute(argumentType, (k, v) -> {
                if (v == null) {
                    v = new ArrayList<>();
                }
                v.add(new DefaultValueConverterBuildItem(priority, converter.name().toString(), argumentType));
                return v;
            });
        }

        for (List<DefaultValueConverterBuildItem> list : found.values()) {
            list.sort(Comparator.comparingInt(DefaultValueConverterBuildItem::getPriority).reversed());
            // Only the converter with highest priority is used
            converters.produce(list.get(0));
        }
    }

    @BuildStep
    void registerMcpJavaSpi(BuildProducer<ServiceProviderBuildItem> services) {
        services.produce(ServiceProviderBuildItem.allProvidersFromClassPath(McpServerSPI.class.getName()));
    }

    @BuildStep
    void registerCustomArgumentProviders(List<FeatureArgumentProviderBuildItem> customArguments,
            BuildProducer<UnremovableBeanBuildItem> unremovableBeans) {
        if (customArguments.isEmpty()) {
            return;
        }
        DotName[] providerTypes = customArguments.stream()
                .map(FeatureArgumentProviderBuildItem::getProviderClassName)
                .map(DotName::createSimple)
                .distinct()
                .toArray(DotName[]::new);
        // The providers are looked up programmatically, so the beans must not be removed
        unremovableBeans.produce(UnremovableBeanBuildItem.beanTypes(providerTypes));
    }

    @BuildStep
    void validateCustomArgumentProviders(List<FeatureArgumentProviderBuildItem> providers,
            ValidationPhaseBuildItem validationPhase,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            BuildProducer<ValidationErrorBuildItem> errors,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClasses) {
        // A parameter type must be registered by exactly one provider
        Map<DotName, List<FeatureArgumentProviderBuildItem>> byType = providers.stream()
                .collect(Collectors.groupingBy(FeatureArgumentProviderBuildItem::getParameterType));
        for (Map.Entry<DotName, List<FeatureArgumentProviderBuildItem>> e : byType.entrySet()) {
            if (e.getValue().size() > 1) {
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                        "Multiple custom argument providers registered for the parameter type %s: %s".formatted(
                                e.getKey(),
                                e.getValue().stream().map(FeatureArgumentProviderBuildItem::getProviderClassName).toList()))));
            }
        }
        Set<DotName> providerImplementations = beanArchiveIndex.getIndex()
                .getAllKnownImplementations(DotName.createSimple(FeatureArgumentProvider.class)).stream()
                .map(ClassInfo::name)
                .collect(Collectors.toSet());
        for (FeatureArgumentProviderBuildItem provider : providers) {
            DotName providerClass = DotName.createSimple(provider.getProviderClassName());
            if (!providerImplementations.contains(providerClass)) {
                errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                        "Custom argument provider %s for argument type %s must implement FeatureArgumentProvider".formatted(
                                providerClass, provider.getParameterType()))));
                continue;
            }
            validateBeanOrPublicNoArgsConstructor("FeatureArgumentProvider",
                    providerClass,
                    "argument type " + provider.getParameterType(),
                    beanArchiveIndex.getIndex(), validationPhase.getContext(), errors, reflectiveClasses);
        }
    }

    private static Map<DotName, FeatureArgumentProviderBuildItem> customArgumentProviders(
            List<FeatureArgumentProviderBuildItem> customArguments) {
        if (customArguments.isEmpty()) {
            return Map.of();
        }
        Map<DotName, FeatureArgumentProviderBuildItem> ret = new HashMap<>();
        for (FeatureArgumentProviderBuildItem item : customArguments) {
            ret.put(item.getParameterType(), item);
        }
        return ret;
    }

    private boolean useEncoder(org.jboss.jandex.Type type, Set<org.jboss.jandex.Type> types) {
        if (DotNames.isAsyncType(type.name()) && type.kind() == Kind.PARAMETERIZED_TYPE) {
            type = type.asParameterizedType().arguments().get(0);
        }
        if (DotNames.LIST.equals(type.name()) && type.kind() == Kind.PARAMETERIZED_TYPE) {
            type = type.asParameterizedType().arguments().get(0);
        }
        return !types.contains(type);
    }

    private MethodDesc processFeatureMethod(AtomicInteger counter, ClassCreator cc,
            FeatureMethodBuildItem featureMethod, DotName argAnnotationName, String argNameSentinel, IndexView index,
            Map<DotName, FeatureArgumentProviderBuildItem> customArgumentProviders) {
        return cc.method("meta$" + counter.incrementAndGet(), mc -> {
            mc.returning(FeatureMetadata.class);

            mc.body(bc -> {
                LocalVar args = bc.localVar("args", List.class, bc.new_(ArrayList.class));
                Set<String> argNames = new HashSet<>();

                for (MethodParameterInfo param : featureMethod.getMethod().parameters()) {
                    String name = param.name();
                    String title = null;
                    String description = "";
                    // Argument is required by default
                    boolean required = true;
                    String defaultValue = null;
                    if (argAnnotationName != null) {
                        AnnotationInstance argAnnotation = param.declaredAnnotation(argAnnotationName);
                        if (argAnnotation != null) {
                            // For LangChain4j @P, "value" is an alias of "description"; the name comes from "name"
                            AnnotationValue nameValue = argAnnotation.value("name");
                            if (nameValue != null
                                    && (argNameSentinel == null || !argNameSentinel.equals(nameValue.asString()))) {
                                name = nameValue.asString();
                            }
                            AnnotationValue titleValue = argAnnotation.value("title");
                            if (titleValue != null) {
                                title = titleValue.asString();
                            }
                            AnnotationValue descriptionValue = argAnnotation.value("description");
                            if (descriptionValue == null && DotNames.LANGCHAIN4J_P.equals(argAnnotationName)) {
                                descriptionValue = argAnnotation.value();
                            }
                            if (descriptionValue != null) {
                                description = descriptionValue.asString();
                            }
                            AnnotationValue requiredValue = argAnnotation.value("required");
                            if (requiredValue != null) {
                                // Annotation value always takes precedence
                                required = requiredValue.asBoolean();
                            } else if (FeatureArguments.isOptionalType(param.type().name())
                                    || FeatureArguments.hasDefaultValue(param)) {
                                // No annotation value is defined and Optional type is used or default value set
                                required = false;
                            }
                            AnnotationValue defaultValueValue = argAnnotation.value(FeatureMethods.DEFAULT_VALUE);
                            if (defaultValueValue != null) {
                                defaultValue = defaultValueValue.asString();
                            }
                        } else if (FeatureArguments.isOptionalType(param.type().name())) {
                            // No annotation is defined and Optional type is used
                            required = false;
                        }
                    }

                    // Fail the build if argument name is not available
                    if (name == null) {
                        String explicitAnnotation = argAnnotationName != null
                                ? " or define the name explicitly with @" + argAnnotationName.withoutPackagePrefix()
                                : "";
                        throw new IllegalStateException(
                                "Missing argument name - compile the class %s with -parameters%s"
                                        .formatted(featureMethod.getMethod().declaringClass().name(),
                                                explicitAnnotation));
                    }

                    FeatureArgument.Provider provider = FeatureArguments.providerFrom(param.type(), customArgumentProviders);
                    if (provider == FeatureArgument.Provider.PARAMS
                            && !argNames.add(name)) {
                        throw new IllegalStateException(
                                "Duplicate argument name '%s' in method %s#%s()"
                                        .formatted(name,
                                                featureMethod.getMethod().declaringClass().name(),
                                                featureMethod.getMethod().name()));
                    }

                    LocalVar type = RuntimeTypeCreator.of(bc).withIndex(index).create(param.type());
                    Const providerClass = provider == FeatureArgument.Provider.CUSTOM
                            ? Const.of(ClassDesc.of(customArgumentProviders.get(param.type().name()).getProviderClassName()))
                            : Const.ofNull(Class.class);
                    // new FeatureArgument(String name, String title, String description, boolean
                    // required, Type type, String defaultValue, Provider provider, Class<?> providerClass)
                    LocalVar arg = bc.localVar("arg", bc.new_(FeatureArgument.class,
                            Const.of(name),
                            title != null ? Const.of(title) : Const.ofNull(String.class),
                            Const.of(description),
                            Const.of(required),
                            type,
                            defaultValue != null ? Const.of(defaultValue) : Const.ofNull(String.class),
                            Const.of(provider),
                            providerClass));
                    bc.withList(args).add(arg);
                }

                LocalVar toolAnnotations;
                if (featureMethod.isTool() && featureMethod.getToolAnnotations() != null) {
                    ToolAnnotations annotations = featureMethod.getToolAnnotations();
                    // new ToolAnnotations(String title, boolean readOnlyHint, boolean
                    // destructiveHint, boolean idempotentHint, boolean openWorldHint)
                    toolAnnotations = bc.localVar("toolAnnotations", bc.new_(ToolManager.ToolAnnotations.class,
                            annotations.title() != null ? Const.of(annotations.title()) : Const.ofNull(String.class),
                            Const.of(annotations.readOnlyHint()),
                            Const.of(annotations.destructiveHint()),
                            Const.of(annotations.idempotentHint()),
                            Const.of(annotations.openWorldHint())));
                } else {
                    toolAnnotations = bc.localVar("toolAnnotations", Const.ofNull(ToolManager.ToolAnnotations.class));
                }

                LocalVar resourceAnnotations;
                if ((featureMethod.isResource() || featureMethod.isResourceTemplate())
                        && featureMethod.getResourceAnnotations() != null) {
                    // new Annotations(List<Role> audience, String lastModified, Double priority)
                    Content.Annotations annotations = featureMethod.getResourceAnnotations();
                    resourceAnnotations = bc.localVar("resourceAnnotations", bc.new_(
                            ConstructorDesc.of(Content.Annotations.class, List.class, String.class, Double.class),
                            annotations.audience() == null ? Const.ofNull(List.class)
                                    : bc.listOf(annotations.audience(), Const::of),
                            annotations.lastModified() == null ? Const.ofNull(String.class)
                                    : Const.of(annotations.lastModified()),
                            annotations.priority() == null ? Const.ofNull(Double.class)
                                    : Const.of(annotations.priority())));
                } else {
                    resourceAnnotations = bc.localVar("resourceAnnotations", Const.ofNull(Content.Annotations.class));
                }

                LocalVar cacheControl;
                if ((featureMethod.isResource() || featureMethod.isResourceTemplate())
                        && featureMethod.getCacheControl() != null) {
                    CacheControl cacheControlVal = featureMethod.getCacheControl();
                    cacheControl = bc.localVar("cacheControl", bc.new_(
                            ConstructorDesc.of(CacheControl.class, long.class, CacheScope.class),
                            Const.of(cacheControlVal.ttlMs()),
                            Const.of(cacheControlVal.cacheScope())));
                } else {
                    cacheControl = bc.localVar("cacheControl", Const.ofNull(CacheControl.class));
                }

                LocalVar meta;
                Map<String, String> metaEntries = featureMethod.getMetadata();
                if (metaEntries.isEmpty()) {
                    meta = bc.localVar("meta", bc.mapOf());
                } else {
                    meta = bc.localVar("meta",
                            bc.invokeStatic(MD_Map.ofEntries, bc.newArray(Entry.class, metaEntries.entrySet()
                                    .stream()
                                    .sorted(Comparator.comparing(Entry::getKey))
                                    .map(e -> bc.mapEntry(Const.of(e.getKey()), Const.of(e.getValue())))
                                    .toList())));
                }

                LocalVar inputGuardrails;
                if (featureMethod.getInputGuardrails().isEmpty()) {
                    inputGuardrails = bc.localVar("inputGuardrails", bc.listOf());
                } else {
                    inputGuardrails = bc.localVar("inputGuardrails", bc.listOf(
                            featureMethod.getInputGuardrails().stream()
                                    .map(name -> Const.of(Jandex2Gizmo.classDescOf(name)))
                                    .toList()));
                }
                LocalVar outputGuardrails;
                if (featureMethod.getOutputGuardrails().isEmpty()) {
                    outputGuardrails = bc.localVar("outputGuardrails", bc.listOf());
                } else {
                    outputGuardrails = bc.localVar("outputGuardrails", bc.listOf(
                            featureMethod.getOutputGuardrails().stream()
                                    .map(name -> Const.of(Jandex2Gizmo.classDescOf(name)))
                                    .toList()));
                }

                LocalVar iconsProvider;
                if (featureMethod.getIconsProvider() != null) {
                    iconsProvider = bc.localVar("iconsProvider",
                            Const.of(ClassDesc.of(featureMethod.getIconsProvider().toString())));
                } else {
                    iconsProvider = bc.localVar("iconsProvider", Const.ofNull(Class.class));
                }

                LocalVar serverNames = bc.localVar("serverNames", bc.setOf(featureMethod.getServers()
                        .stream()
                        .sorted()
                        .map(Const::of).toList()));

                // new FeatureMethodInfo(...)
                LocalVar info = bc.localVar("info", bc.new_(FeatureMethodInfo.class,
                        Const.of(featureMethod.getName()),
                        featureMethod.getTitle() != null ? Const.of(featureMethod.getTitle())
                                : Const.ofNull(String.class),
                        Const.of(featureMethod.getDescription()),
                        featureMethod.getUri() == null ? Const.ofNull(String.class) : Const.of(featureMethod.getUri()),
                        featureMethod.getMimeType() == null ? Const.ofNull(String.class)
                                : Const.of(featureMethod.getMimeType()),
                        Const.of(featureMethod.getSize()),
                        args,
                        Const.of(featureMethod.getMethod().declaringClass().name().toString()),
                        Const.of(featureMethod.getMethod().name()),
                        toolAnnotations,
                        resourceAnnotations,
                        cacheControl,
                        serverNames,
                        featureMethod.getOutputSchemaFrom() == null
                                ? Const.ofNull(java.lang.reflect.Type.class)
                                : RuntimeTypeCreator.of(bc).withIndex(index).create(featureMethod.getOutputSchemaFrom()),
                        featureMethod.getOutputSchemaGenerator() == null ? Const.ofNull(Class.class)
                                : Const.of(Jandex2Gizmo.classDescOf(featureMethod.getOutputSchemaGenerator().name())),
                        featureMethod.getInputSchemaGenerator() == null ? Const.ofNull(Class.class)
                                : Const.of(Jandex2Gizmo.classDescOf(featureMethod.getInputSchemaGenerator().name())),
                        meta,
                        inputGuardrails,
                        outputGuardrails,
                        iconsProvider));

                LocalVar invoker = bc.localVar("invoker", Invoker.class,
                        bc.new_(featureMethod.getInvoker().getClassDesc()));
                LocalVar executionModel = bc.localVar("executionModel", Const.of(featureMethod.getExecutionModel()));
                Var resultMapper = getMapper(bc, featureMethod);

                // new FeatureMetadata<>(Feature feature, FeatureMethodInfo info,
                // Invoker<Object, Object> invoker, ExecutionModel executionModel,
                // Function<Result<Object>, Uni<M>> resultMapper)
                bc.return_(bc.new_(FeatureMetadata.class,
                        Const.of(featureMethod.getFeature()),
                        info,
                        invoker,
                        executionModel,
                        bc.cast(resultMapper, Function.class)));
            });

        });
    }

    private Var getMapper(BlockCreator bc, FeatureMethodBuildItem featureMethod) {
        // Returns a function that converts the returned object to Uni<RESPONSE>
        // where the RESPONSE is one of ToolResponse, PromptResponse, ResourceResponse,
        // CompleteResponse
        // IMPL NOTE: at this point the method return type is already validated
        org.jboss.jandex.Type returnType = featureMethod.getMethod().returnType();
        return switch (featureMethod.getFeature()) {
            case PROMPT -> promptResultMapper(featureMethod, bc, returnType);
            case PROMPT_COMPLETE -> completionResultMapper(bc, returnType);
            case TOOL -> toolResultMapper(featureMethod, bc, returnType);
            case RESOURCE, RESOURCE_TEMPLATE -> resourceResultMapper(featureMethod, bc, returnType);
            case RESOURCE_TEMPLATE_COMPLETE -> completionResultMapper(bc, returnType);
            case NOTIFICATION -> readResultMapper(bc, returnType.kind() == Kind.VOID ? "ToUni" : "Identity");
            case EXTENSION_METHOD -> readResultMapper(bc, DotNames.isAsyncType(returnType.name()) ? "Identity" : "ToUni");
            default -> throw new IllegalArgumentException("Unsupported feature: " + featureMethod.getFeature());
        };
    }

    private Var completionResultMapper(BlockCreator bc, org.jboss.jandex.Type returnType) {
        DotName unwrapped = DotNames.isAsyncType(returnType.name())
                ? returnType.asParameterizedType().arguments().get(0).name()
                : returnType.name();
        if (unwrapped.equals(DotNames.MCPJAVA_COMPLETION_RESULT)) {
            return readResultMapper(bc,
                    DotNames.isAsyncType(returnType.name()) ? "CompleteUniOfMcpJavaResult"
                            : "CompleteOfMcpJavaResult");
        }
        return readResultMapper(bc,
                ResultMapperNames.createMapperClassSimpleName(PROMPT_COMPLETE, returnType, DotNames.COMPLETE_RESPONSE,
                        c -> "String"));
    }

    Var resourceResultMapper(FeatureMethodBuildItem featureMethod, BlockCreator bc,
            org.jboss.jandex.Type returnType) {
        DotName unwrapped = DotNames.isAsyncType(returnType.name())
                ? returnType.asParameterizedType().arguments().get(0).name()
                : returnType.name();
        if (unwrapped.equals(DotNames.MCPJAVA_RESOURCE_RESPONSE)) {
            return readResultMapper(bc,
                    DotNames.isAsyncType(returnType.name()) ? "ResourceUniOfMcpJavaResponse"
                            : "ResourceOfMcpJavaResponse");
        }
        if (useEncoder(returnType, FeatureMethods.RESOURCE_TYPES)) {
            return encoderResultMapper(featureMethod, bc, returnType, ResourceContentsEncoderResultMapper.class);
        } else {
            return readResultMapper(bc,
                    ResultMapperNames.createMapperClassSimpleName(RESOURCE, returnType, DotNames.RESOURCE_RESPONSE,
                            c -> "Content"));
        }
    }

    Var encoderResultMapper(FeatureMethodBuildItem featureMethod, BlockCreator bc,
            org.jboss.jandex.Type returnType,
            Class<?> mapperClazz) {
        // Arc.container().instance(mapperClazz).get();
        Expr container = bc.invokeStatic(MethodDesc.of(Arc.class, "container", ArcContainer.class));
        Expr instance = bc.invokeInterface(MethodDesc.of(ArcContainer.class, "instance",
                InstanceHandle.class, Class.class, Annotation[].class), container,
                Const.of(mapperClazz), bc.newArray(Annotation.class));
        LocalVar mapper = bc.localVar("mapper", bc.invokeInterface(
                MethodDesc.of(InstanceHandle.class, "get", Object.class),
                instance));
        if (DotNames.isAsyncType(returnType.name())) {
            if (useUniList(featureMethod, returnType.asParameterizedType().arguments().get(0))) {
                bc.set(mapper, bc.invokeVirtual(
                        MethodDesc.of(mapperClazz, "uniList", Function.class), mapper));
            } else {
                bc.set(mapper, bc.invokeVirtual(
                        MethodDesc.of(mapperClazz, "uni", Function.class), mapper));
            }
        } else if (useUniList(featureMethod, returnType)) {
            bc.set(mapper, bc.invokeVirtual(
                    MethodDesc.of(mapperClazz, "list", Function.class), mapper));
        }
        return mapper;
    }

    private boolean useUniList(FeatureMethodBuildItem featureMethod, org.jboss.jandex.Type type) {
        return featureMethod.getFeature() != PROMPT
                && !featureMethod.isStructuredContent()
                && DotNames.LIST.equals(type.name());
    }

    Var toolResultMapper(FeatureMethodBuildItem featureMethod, BlockCreator bc,
            org.jboss.jandex.Type returnType) {
        if (useEncoder(returnType, FeatureMethods.TOOL_TYPES)) {
            if (featureMethod.isStructuredContent()) {
                return encoderResultMapper(featureMethod, bc, returnType, ToolStructuredContentResultMapper.class);
            } else {
                return encoderResultMapper(featureMethod, bc, returnType, ToolEncoderResultMapper.class);
            }
        } else {
            return readResultMapper(bc, ResultMapperNames.createMapperClassSimpleName(TOOL, returnType,
                    DotNames.TOOL_RESPONSE, c -> {
                        return ResultMapperNames.isContent(c) ? "Content" : "String";
                    }));
        }
    }

    Var promptResultMapper(FeatureMethodBuildItem featureMethod, BlockCreator bc,
            org.jboss.jandex.Type returnType) {
        if (useEncoder(returnType, FeatureMethods.PROMPT_TYPES)) {
            return encoderResultMapper(featureMethod, bc, returnType, PromptEncoderResultMapper.class);
        } else {
            return readResultMapper(bc,
                    ResultMapperNames.createMapperClassSimpleName(PROMPT, returnType, DotNames.PROMPT_RESPONSE, c -> {
                        return DotNames.STRING.equals(c) ? "String" : "OfMessage";
                    }));
        }
    }

    private Var readResultMapper(BlockCreator bc, String mapperClassSimpleName) {
        ClassDesc mapperClassDesc = ClassDesc.of(ResultMappers.class.getName() + "$" + mapperClassSimpleName);
        return Expr.staticField(FieldDesc.of(mapperClassDesc, "INSTANCE", mapperClassDesc));
    }

}
