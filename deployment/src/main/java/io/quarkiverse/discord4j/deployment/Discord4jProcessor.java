package io.quarkiverse.discord4j.deployment;

import static io.quarkiverse.discord4j.deployment.Discord4jDotNames.EVENT;
import static io.quarkiverse.discord4j.deployment.Discord4jDotNames.FLUX;
import static io.quarkiverse.discord4j.deployment.Discord4jDotNames.GATEWAY_EVENT;
import static io.quarkiverse.discord4j.deployment.Discord4jDotNames.JSON_DESERIALIZE;
import static io.quarkiverse.discord4j.deployment.Discord4jDotNames.MONO;
import static io.quarkiverse.discord4j.deployment.Discord4jDotNames.MULTI;
import static io.quarkiverse.discord4j.deployment.Discord4jDotNames.UNI;
import static io.quarkiverse.discord4j.deployment.Discord4jMethodDescriptors.EVENT_DISPATCHER_ON;
import static io.quarkiverse.discord4j.deployment.Discord4jMethodDescriptors.FLUX_FLAT_MAP;
import static io.quarkiverse.discord4j.deployment.Discord4jMethodDescriptors.FLUX_THEN;
import static io.quarkiverse.discord4j.deployment.Discord4jMethodDescriptors.FUNCTION_APPLY;
import static io.quarkiverse.discord4j.deployment.Discord4jMethodDescriptors.MONO_SUBSCRIBE;
import static io.quarkiverse.discord4j.deployment.Discord4jMethodDescriptors.MONO_WHEN;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Default;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.MethodParameterInfo;
import org.jboss.jandex.Type;
import org.reactivestreams.Publisher;

import discord4j.core.DiscordClient;
import discord4j.core.GatewayDiscordClient;
import discord4j.core.event.EventDispatcher;
import io.netty.channel.EventLoopGroup;
import io.quarkiverse.discord4j.deployment.spi.GatewayEventSubscriberFlatMapOperatorBuildItem;
import io.quarkiverse.discord4j.runtime.Discord4jRecorder;
import io.quarkiverse.discord4j.runtime.Discord4jStarter;
import io.quarkus.arc.Unremovable;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.AutoAddScopeBuildItem;
import io.quarkus.arc.deployment.BeanContainerBuildItem;
import io.quarkus.arc.deployment.GeneratedBeanBuildItem;
import io.quarkus.arc.deployment.GeneratedBeanGizmoAdaptor;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.processor.BuiltinScope;
import io.quarkus.arc.processor.DotNames;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.ExecutorBuildItem;
import io.quarkus.deployment.builditem.ExtensionSslNativeSupportBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.IndexDependencyBuildItem;
import io.quarkus.deployment.builditem.SslNativeConfigBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveHierarchyBuildItem;
import io.quarkus.deployment.builditem.nativeimage.RuntimeInitializedPackageBuildItem;
import io.quarkus.deployment.metrics.MetricsCapabilityBuildItem;
import io.quarkus.deployment.pkg.steps.NativeOrNativeSourcesBuild;
import io.quarkus.gizmo.ClassCreator;
import io.quarkus.gizmo.ClassOutput;
import io.quarkus.gizmo.FieldCreator;
import io.quarkus.gizmo.MethodCreator;
import io.quarkus.gizmo.MethodDescriptor;
import io.quarkus.gizmo.ResultHandle;
import io.quarkus.netty.deployment.EventLoopSupplierBuildItem;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.smallrye.health.deployment.spi.HealthBuildItem;

public class Discord4jProcessor {
    private static final String FEATURE = "discord4j";
    private static final String PACKAGE = "io.quarkiverse.discord4j.runtime.";
    private static final String DISCORD4J_PACKAGE = "discord4j.";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    @BuildStep
    AdditionalBeanBuildItem starter() {
        return AdditionalBeanBuildItem.builder().setUnremovable().addBeanClass(Discord4jStarter.class).build();
    }

    @BuildStep
    ExtensionSslNativeSupportBuildItem nativeSsl() {
        return new ExtensionSslNativeSupportBuildItem(FEATURE);
    }

    @BuildStep
    IndexDependencyBuildItem indexDep() {
        return new IndexDependencyBuildItem("com.discord4j", "discord4j-core");
    }

    @BuildStep(onlyIf = NativeOrNativeSourcesBuild.class)
    List<IndexDependencyBuildItem> indexDeps() {
        // index deps so the discord4j jackson classes can be discovered and registered for reflection
        return List.of(
                new IndexDependencyBuildItem("com.discord4j", "discord4j-gateway"),
                new IndexDependencyBuildItem("com.discord4j", "discord4j-voice"),
                new IndexDependencyBuildItem("com.discord4j", "discord-json"),
                new IndexDependencyBuildItem("com.discord4j", "discord-json-api"));
    }

    @BuildStep
    void reflection(BuildProducer<ReflectiveClassBuildItem> reflection) {
        // jackson classes that are not discovered through @JsonDeserialize
        reflection.produce(ReflectiveClassBuildItem.builder(
                "com.fasterxml.jackson.databind.ser.std.ClassSerializer",
                "discord4j.discordjson.json.gateway.HeartbeatConverter",
                "discord4j.discordjson.json.gateway.OpcodeConverter",
                "discord4j.discordjson.possible.PossibleFilter",
                "discord4j.rest.json.response.ErrorResponse").constructors().methods().build());

        // caffeine deps not covered by the caffeine extension
        reflection.produce(ReflectiveClassBuildItem.builder(
                "com.github.benmanes.caffeine.cache.PW",
                "com.github.benmanes.caffeine.cache.SI").constructors().methods().fields().build());
    }

    /**
     * Registers the Discord4J types annotated with the Jackson 2 {@code @JsonDeserialize}, as the Quarkus Jackson extension
     * only handles the Jackson 3 annotations.
     */
    @BuildStep(onlyIf = NativeOrNativeSourcesBuild.class)
    void jacksonReflection(CombinedIndexBuildItem combinedIndex,
            BuildProducer<ReflectiveHierarchyBuildItem> reflectiveHierarchy,
            BuildProducer<ReflectiveClassBuildItem> reflection) {
        for (AnnotationInstance annotation : combinedIndex.getIndex().getAnnotations(JSON_DESERIALIZE)) {
            if (annotation.target().kind() != AnnotationTarget.Kind.CLASS) {
                continue;
            }

            DotName className = annotation.target().asClass().name();
            if (!className.toString().startsWith(DISCORD4J_PACKAGE)) {
                continue;
            }

            reflectiveHierarchy.produce(ReflectiveHierarchyBuildItem
                    .builder(className)
                    .source(getClass().getSimpleName() + " > " + className)
                    .build());

            AnnotationValue deserializer = annotation.value("using");
            if (deserializer != null) {
                reflection.produce(ReflectiveClassBuildItem.builder(deserializer.asClass().name().toString())
                        .constructors().build());
            }
        }
    }

    @BuildStep
    void runtimeInitializedPackages(BuildProducer<RuntimeInitializedPackageBuildItem> runtimeInitialized) {
        runtimeInitialized.produce(new RuntimeInitializedPackageBuildItem("reactor.netty"));
        runtimeInitialized.produce(new RuntimeInitializedPackageBuildItem("io.netty.handler.codec.http3"));
        runtimeInitialized.produce(new RuntimeInitializedPackageBuildItem("io.netty.handler.codec.quic"));
    }

    @BuildStep
    @Record(ExecutionTime.STATIC_INIT)
    void metrics(Discord4jBuildTimeConfig config, Optional<MetricsCapabilityBuildItem> metrics,
            Discord4jRecorder recorder) {
        if (config.metricsEnabled() && metrics.isPresent()) {
            recorder.setupMetrics();
        }
    }

    @BuildStep
    HealthBuildItem health(Discord4jBuildTimeConfig config) {
        return new HealthBuildItem(PACKAGE + "health.Discord4jHealthCheck", config.healthEnabled());
    }

    @BuildStep
    AutoAddScopeBuildItem autoAddScope() {
        return AutoAddScopeBuildItem.builder()
                .containsAnnotations(GATEWAY_EVENT)
                .defaultScope(BuiltinScope.APPLICATION)
                .build();
    }

    @BuildStep
    void observers(CombinedIndexBuildItem combinedIndex, BuildProducer<GatewayEventObserverBuildItem> observers) {
        IndexView indexView = combinedIndex.getIndex();
        Set<DotName> eventClassNames = eventClassNames(indexView);

        for (AnnotationInstance annotation : indexView.getAnnotations(GATEWAY_EVENT)) {
            MethodParameterInfo param = annotation.target().asMethodParameter();
            MethodInfo method = param.method();
            DotName className = method.declaringClass().name();
            Type returnType = method.returnType();
            DotName paramName = param.method().parameterTypes().get(param.position()).name();

            // the observed type must be a gateway event class
            if (!eventClassNames.contains(paramName)) {
                throw new IllegalStateException(String.format(
                        "Parameter %s annotated with %s at %s:%s must observe a Gateway event class", paramName,
                        GATEWAY_EVENT, className, method.name()));
            }

            // the first parameter must be the observed type
            if (param.position() != 0) {
                throw new IllegalStateException(String.format(
                        "The first parameter of the Gateway event observer method at %s:%s must be the observed Gateway event",
                        className, method.name()));
            }

            // return type must be void, Uni, Mono, Flux, or Multi
            if (!Discord4jUtils.isValidReturnType(returnType)) {
                throw new IllegalStateException(String.format(
                        "Gateway event observer method at %s:%s must return %s, %s, %s, or %s",
                        className, method.name(), MONO, UNI, FLUX, MULTI));
            }

            List<Type> params = new ArrayList<>(method.parameterTypes());
            params.remove(0);

            observers.produce(new GatewayEventObserverBuildItem(
                    className, returnType.name().toString(), method.name(), paramName.toString(), params));
        }
    }

    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    void syntheticBeans(Discord4jRecorder recorder, SslNativeConfigBuildItem nativeSslConfig,
            ExecutorBuildItem executor, Optional<EventLoopSupplierBuildItem> eventLoopSupplierBuildItem,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {
        Supplier<EventLoopGroup> eventLoopGroupSupplier;
        if (eventLoopSupplierBuildItem.isPresent()) {
            eventLoopGroupSupplier = eventLoopSupplierBuildItem.get().getMainSupplier();
        } else {
            eventLoopGroupSupplier = recorder.getEventLoopGroupBean();
        }

        Supplier<DiscordClient> discordClient = recorder.createDiscordClient(nativeSslConfig.isEnabled(),
                executor.getExecutorProxy(), eventLoopGroupSupplier);

        syntheticBeans.produce(SyntheticBeanBuildItem.configure(GatewayDiscordClient.class)
                .scope(ApplicationScoped.class)
                .addQualifier(Default.class)
                .setRuntimeInit()
                .supplier(recorder.createGatewayClient(discordClient))
                .destroyer(Discord4jRecorder.GatewayDiscordClientDestroyer.class)
                .done());

        syntheticBeans.produce(SyntheticBeanBuildItem.configure(EventDispatcher.class)
                .scope(ApplicationScoped.class)
                .addQualifier(Default.class)
                .setRuntimeInit()
                .supplier(recorder.createEventDispatcher())
                .done());
    }

    @BuildStep
    void subscriberOperators(List<GatewayEventObserverBuildItem> observers,
            BuildProducer<GeneratedBeanBuildItem> generatedBeans,
            BuildProducer<ReadyEventObserverBuildItem> readyEvents,
            BuildProducer<GatewayEventSubscriberFlatMapOperatorBuildItem> subscriberOperators) {
        ClassOutput output = new GeneratedBeanGizmoAdaptor(generatedBeans);
        Map<GatewayEventObserverBuildItem, String> proxyClasses = observerProxies(observers, output);

        List<GatewayEventObserverBuildItem> remaining = new ArrayList<>();
        for (GatewayEventObserverBuildItem observer : observers) {
            if (observer.observesReadyEvent()) {
                readyEvents.produce(new ReadyEventObserverBuildItem(proxyClasses.get(observer)));
            } else {
                remaining.add(observer);
            }
        }

        for (GatewayEventObserverBuildItem observer : remaining) {
            subscriberOperators.produce(new GatewayEventSubscriberFlatMapOperatorBuildItem(
                    observer.getEventClassName(),
                    mc -> Discord4jUtils.getBeanInstance(mc, proxyClasses.get(observer))));
        }
    }

    @BuildStep
    void eventSubscriber(List<GatewayEventSubscriberFlatMapOperatorBuildItem> subscriberOperators,
            BuildProducer<GeneratedBeanBuildItem> generatedBeans) {
        if (subscriberOperators.isEmpty()) {
            return;
        }

        ClassOutput output = new GeneratedBeanGizmoAdaptor(generatedBeans);
        ClassCreator cc = ClassCreator.builder().classOutput(output).className(PACKAGE + "GatewayEventSubscriber").build();
        cc.addAnnotation(ApplicationScoped.class);

        FieldCreator starterField = cc.getFieldCreator("starter", PACKAGE + "Discord4jStarter");
        starterField.setModifiers(Modifier.PROTECTED);
        starterField.addAnnotation(DotNames.INJECT.toString());

        FieldCreator eventDispatcherField = cc.getFieldCreator("eventDispatcher", EventDispatcher.class.getName());
        eventDispatcherField.setModifiers(Modifier.PROTECTED);
        eventDispatcherField.addAnnotation(DotNames.INJECT.toString());

        MethodCreator mc = cc.getMethodCreator("onStartup", void.class, StartupEvent.class);
        mc.getParameterAnnotations(0).addAnnotation(DotNames.OBSERVES.toString());

        ResultHandle starter = mc.readInstanceField(starterField.getFieldDescriptor(), mc.getThis());
        ResultHandle isInitialized = mc.invokeVirtualMethod(
                MethodDescriptor.ofMethod(PACKAGE + "Discord4jStarter", "isGatewayInitialized", boolean.class),
                starter);
        mc.ifFalse(isInitialized).trueBranch().returnValue(mc.loadNull());

        ResultHandle eventDispatcher = mc.readInstanceField(eventDispatcherField.getFieldDescriptor(), mc.getThis());

        ResultHandle publishers = mc.newArray(Publisher.class, subscriberOperators.size());
        for (int i = 0; i < subscriberOperators.size(); i++) {
            GatewayEventSubscriberFlatMapOperatorBuildItem operator = subscriberOperators.get(i);

            ResultHandle flux = mc.invokeInterfaceMethod(EVENT_DISPATCHER_ON, eventDispatcher,
                    mc.loadClass(operator.getEventClassName()));
            flux = mc.invokeVirtualMethod(FLUX_FLAT_MAP, flux, operator.getFlatMapArgCreator().apply(mc));
            mc.writeArrayValue(publishers, i, mc.invokeVirtualMethod(FLUX_THEN, flux));
        }

        mc.invokeVirtualMethod(MONO_SUBSCRIBE, mc.invokeStaticMethod(MONO_WHEN, publishers));

        mc.returnValue(mc.loadNull());
        cc.close();
    }

    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    void readyEvents(Discord4jRecorder recorder, BeanContainerBuildItem arc,
            List<ReadyEventObserverBuildItem> observers) {
        recorder.setReadyEventFunctions(observers.stream()
                .map(ReadyEventObserverBuildItem::getClassName)
                .collect(Collectors.toList()));
    }

    private static Set<DotName> eventClassNames(IndexView indexView) {
        return indexView.getAllKnownSubclasses(EVENT).stream()
                .filter(cl -> !Modifier.isAbstract(cl.flags()))
                .map(ClassInfo::name)
                .collect(Collectors.toSet());
    }

    private static Map<GatewayEventObserverBuildItem, String> observerProxies(List<GatewayEventObserverBuildItem> observers,
            ClassOutput output) {
        Map<GatewayEventObserverBuildItem, String> classNames = new HashMap<>();
        for (int i = 0; i < observers.size(); i++) {
            GatewayEventObserverBuildItem observer = observers.get(i);
            String className = observer.getClassName().packagePrefix() + ".GatewayEventObserverProxy" + (i + 1);
            classNames.put(observer, className);

            String observerClass = observer.getClassName().toString();
            String eventClass = observer.getEventClassName();
            List<String> params = observer.getInjectionPoints().stream()
                    .map(Type::name)
                    .map(DotName::toString)
                    .collect(Collectors.toList());

            ClassCreator cc = ClassCreator.builder()
                    .classOutput(output)
                    .className(className)
                    .interfaces(Function.class)
                    .build();

            cc.addAnnotation(ApplicationScoped.class);
            cc.addAnnotation(Unremovable.class);

            MethodCreator mc = cc.getMethodCreator(FUNCTION_APPLY);
            mc.setModifiers(Modifier.PUBLIC);

            FieldCreator instance = cc.getFieldCreator("observer", observerClass);
            instance.setModifiers(Modifier.PROTECTED);
            instance.addAnnotation(DotNames.INJECT.toString());

            List<ResultHandle> resultHandles = new ArrayList<>();
            resultHandles.add(mc.checkCast(mc.getMethodParam(0), eventClass));
            for (int j = 0; j < observer.getInjectionPoints().size(); j++) {
                Type injectionPoint = observer.getInjectionPoints().get(j);
                FieldCreator field = cc.getFieldCreator("$" + j, injectionPoint.name().toString());
                field.setModifiers(Modifier.PROTECTED);
                field.addAnnotation(DotNames.INJECT.toString());
                injectionPoint.annotations().forEach(field::addAnnotation);
                resultHandles.add(mc.readInstanceField(field.getFieldDescriptor(), mc.getThis()));
            }

            params.add(0, eventClass);
            ResultHandle publisher = mc.invokeVirtualMethod(
                    MethodDescriptor.ofMethod(
                            observerClass, observer.getMethod(), observer.getReturnType(), params.toArray(new String[0])),
                    mc.readInstanceField(instance.getFieldDescriptor(), mc.getThis()),
                    resultHandles.toArray(new ResultHandle[0]));

            mc.returnValue(Discord4jUtils.convertIfMutinyTypes(observer.getReturnType(), mc, publisher));
            cc.close();
        }

        return classNames;
    }
}
