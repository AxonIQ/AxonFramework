/*
 * Copyright (c) 2010-2026. Axon Framework
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.axonframework.extension.spring.config;

import org.axonframework.common.Assert;
import org.axonframework.common.TypeReference;
import org.axonframework.common.annotation.Internal;
import org.axonframework.common.configuration.AmbiguousComponentMatchException;
import org.axonframework.common.configuration.Component;
import org.axonframework.common.configuration.ComponentDefinition;
import org.axonframework.common.configuration.ComponentFactory;
import org.axonframework.common.configuration.ComponentNotFoundException;
import org.axonframework.common.configuration.ComponentOverrideException;
import org.axonframework.common.configuration.ComponentRegistry;
import org.axonframework.common.configuration.Components;
import org.axonframework.common.configuration.Configuration;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.common.configuration.DecoratorDefinition;
import org.axonframework.common.configuration.DefaultComponentRegistry;
import org.axonframework.common.configuration.DuplicateModuleRegistrationException;
import org.axonframework.common.configuration.HierarchicalLifecycleRegistry;
import org.axonframework.common.configuration.LifecycleRegistry;
import org.axonframework.common.configuration.Module;
import org.axonframework.common.configuration.OverridePolicy;
import org.axonframework.common.configuration.SearchScope;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.extension.spring.SpringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryInitializer;
import org.springframework.beans.factory.BeanNotOfRequiredTypeException;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.annotation.BeanFactoryAnnotationUtils;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.core.ResolvableType;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.axonframework.common.configuration.DefaultComponentRegistry.create;

/**
 * A {@link ComponentRegistry} implementation that connects into Spring's ecosystem by means of being a
 * {@link BeanPostProcessor}, {@link BeanFactoryPostProcessor}, and {@link BeanFactoryInitializer}.
 * <p>
 * By being a {@code BeanPostProcessor}, this {@code ComponentRegistry} can decorate any Spring bean that matches with
 * decorators set in this {@code ComponentRegistry} or any {@link ConfigurationEnhancer}.
 * <p>
 * By being a {@code BeanFactoryPostProcessor}, this {@code ComponentRegistry} can return any component, regardless of
 * whether it was registered with this {@code ComponentRegistry}, through a {@code ConfigurationEnhancer}, or comes from
 * Spring's Application Context directly. The latter integration ensures that <b>any</b> Axon Framework component using
 * the {@link Configuration} resulting from this {@code ComponentRegistry} can retrieve <b>any</b> bean that's
 * available. The {@link BeanFactory} that's set through
 * {@link BeanFactoryPostProcessor#postProcessBeanFactory(ConfigurableListableBeanFactory)} is also used to
 * {@link #hasComponent(Class, String) validate if this registery has a certain component}.
 * <p>
 * By being a {@code BeanFactoryInitializer}, this {@code ComponentRegistry} initializes right before Spring
 * instantiates regular singletons, when no application bean is currently in creation. For beans created earlier in the
 * container lifecycle, {@link #postProcessBeforeInstantiation(Class, String)} and
 * {@link #postProcessAfterInitialization(Object, String)} still ensure initialization happens before decoration.
 *
 * @author Allard Buijze
 * @author Steven van Beelen
 * @since 4.6.0
 */
@Internal
public class SpringComponentRegistry implements
        InstantiationAwareBeanPostProcessor,
        BeanFactoryPostProcessor,
        BeanFactoryInitializer<ListableBeanFactory>,
        ComponentRegistry {

    private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    /**
     * The {@link org.springframework.beans.factory.annotation.Qualifier @Qualifier} value Spring Boot's
     * {@code ConfigurationPropertiesBinding} annotation carries. Used by {@link #shouldDeferInitialization(String)}
     * to detect beans matching that qualifier without a compile-time dependency on Spring Boot.
     */
    private static final String CONFIGURATION_PROPERTIES_BINDING_QUALIFIER =
            "org.springframework.boot.context.properties.ConfigurationPropertiesBinding";

    private final SpringLifecycleRegistry lifecycleRegistry;

    private final Components components = new Components();
    private final List<DecoratorDefinition.CompletedDecoratorDefinition<?, ?>> decorators = new CopyOnWriteArrayList<>();
    private final ListableBeanFactory listableBeanFactory;
    private final Map<String, ConfigurationEnhancer> enhancers = new ConcurrentHashMap<>();
    private final Map<String, Module> modules = new ConcurrentHashMap<>();
    private final List<ComponentFactory<?>> factories = new ArrayList<>();

    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private final Configuration configuration = new SpringConfiguration();
    private final Map<String, Configuration> moduleConfigurations = new ConcurrentHashMap<>();

    private boolean disableEnhancerScanning = false;
    private final List<Class<? extends ConfigurationEnhancer>> disabledEnhancers = new CopyOnWriteArrayList<>();
    private final List<Class<? extends ConfigurationEnhancer>> invokedEnhancers = new CopyOnWriteArrayList<>();

    private ConfigurableListableBeanFactory beanFactory;

    /**
     * Creates a new default registry. This will include the same enhancers, disabled enhancers and decorator
     * definitions as the original. The enhancerScanning flag is set to false.
     *
     * @return A new registry used for modules.
     */
    DefaultComponentRegistry copyWithDecoratorsAndEnhancers() {
        return create(this.decorators, this.enhancers, this.disabledEnhancers);
    }

    /**
     * Constructs a {@code SpringComponentRegistry} with the given {@code listableBeanFactory}. The
     * {@code listableBeanFactory} is used to discover all beans of type {@link ConfigurationEnhancer}.
     *
     * @param listableBeanFactory The bean factory used to discover all beans of type {@link ConfigurationEnhancer}.
     * @param lifecycleRegistry   The {@link LifecycleRegistry} used to initializes
     *                            {@link #registerModule(Module) registered modules}.
     */
    @Internal
    public SpringComponentRegistry(ListableBeanFactory listableBeanFactory,
                                   SpringLifecycleRegistry lifecycleRegistry) {
        this.listableBeanFactory =
                Objects.requireNonNull(listableBeanFactory, "The ListableBeanFactory may not be null.");
        this.lifecycleRegistry =
                Objects.requireNonNull(lifecycleRegistry, "The Lifecycle Registry may not be null.");
    }

    @Override
    public <C> ComponentRegistry registerComponent(ComponentDefinition<? extends C> definition) {
        if (!(definition instanceof ComponentDefinition.ComponentCreator<? extends C> creator)) {
            // The compiler should avoid this from happening.
            throw new IllegalArgumentException("Unsupported component definition type: " + definition);
        }

        // We need to buffer these components, because they may depend on components that aren't
        // registered yet. We will register these in the application context just-in-time.
        Component<? extends C> component = creator.createComponent();
        if (components.contains(component.identifier())) {
            throw new ComponentOverrideException(creator.rawType(), creator.name());
        }

        components.put(component);
        return this;
    }

    @Override
    public <C> ComponentRegistry registerDecorator(DecoratorDefinition<C, ? extends C> definition) {
        if (!(definition instanceof DecoratorDefinition.CompletedDecoratorDefinition<C, ? extends C> decoratorRegistration)) {
            // The compiler should avoid this from happening.
            throw new IllegalArgumentException("Unsupported decorator definition type: " + definition);
        }

        logger.debug("Registering decorator definition: [{}]", definition);
        this.decorators.add(decoratorRegistration);
        return this;
    }

    @Override
    public boolean hasComponent(Class<?> type,
                                @Nullable String name,
                                SearchScope searchScope) {
        // Checks both the local Components as the BeanFactory,
        //  since the ConfigurationEnhancers act before component registration with the Application Context.
        return switch (searchScope) {
            case ALL -> components.contains(new Component.Identifier<>(type, name)) || contextHasComponent(type, name);
            case CURRENT -> components.contains(new Component.Identifier<>(type, name));
            case ANCESTORS -> contextHasComponent(type, name);
        };
    }

    /**
     * If the given {@code name} is {@code null}, we check if there is <b>a</b> bean for the given {@code type}.
     * <p>
     * If the given {@code name} is <b>not</b> {@code null}, we validate if there is a bean of the given {@code type}
     * with that exact name.
     */
    private boolean contextHasComponent(Class<?> type, String name) {
        return name != null
                ? Arrays.stream(beanFactory.getBeanNamesForType(type)).toList().contains(name)
                : beanFactory.getBeanNamesForType(type).length > 0;
    }

    @Override
    public ComponentRegistry registerEnhancer(ConfigurationEnhancer enhancer) {
        Objects.requireNonNull(enhancer, "The ConfigurationEnhancer must not be null.");
        return registerEnhancer(enhancer.getClass().getName(), enhancer);
    }

    @Override
    public ComponentRegistry registerEnhancer(String name, ConfigurationEnhancer enhancer) {
        //noinspection ConstantValue
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("The enhancer name must not be null or empty.");
        }
        Objects.requireNonNull(enhancer, "The ConfigurationEnhancer must not be null.");
        logger.debug("Registering enhancer [{}] under name [{}].", enhancer.getClass().getSimpleName(), name);
        doRegisterEnhancer(name, enhancer);
        return this;
    }

    private void doRegisterEnhancer(String name, ConfigurationEnhancer enhancer) {
        ConfigurationEnhancer previous = this.enhancers.put(name, enhancer);
        if (previous != null) {
            logger.warn("Duplicate Configuration Enhancer registration detected. Replaced enhancer under name [{}].",
                        name);
        }
    }

    @Override
    public ComponentRegistry registerModule(Module module) {
        if (logger.isDebugEnabled()) {
            logger.debug("Registering module [{}].", module.name());
        }
        if (modules.containsKey(module.name())) {
            throw new DuplicateModuleRegistrationException(module);
        }
        this.modules.put(module.name(), module);
        return this;
    }

    @Override
    public <C> ComponentRegistry registerFactory(ComponentFactory<C> factory) {
        if (logger.isDebugEnabled()) {
            logger.debug("Registering component factory [{}].", factory.getClass().getSimpleName());
        }
        this.factories.add(factory);
        return this;
    }

    @Override
    public ComponentRegistry setOverridePolicy(OverridePolicy overridePolicy) {
        if (overridePolicy != OverridePolicy.REJECT) {
            logger.warn("Enabling Component overriding on a Spring-based ComponentRegistry is not supported. "
                                + "Please use Spring \"Bean Definition Overriding Property\" instead.");
        }
        return this;
    }

    @Override
    public ComponentRegistry disableEnhancerScanning() {
        this.disableEnhancerScanning = true;
        return this;
    }

    @Override
    public ComponentRegistry disableEnhancer(String fullyQualifiedClassName) {
        Objects.requireNonNull(fullyQualifiedClassName, "The fully qualified class name must not be null.");
        try {
            var enhancerClass = Class.forName(fullyQualifiedClassName);
            if (!ConfigurationEnhancer.class.isAssignableFrom(enhancerClass)) {
                throw new IllegalArgumentException(
                        String.format("Class %s is not a ConfigurationEnhancer", fullyQualifiedClassName)
                );
            }
            //noinspection unchecked
            return disableEnhancer((Class<? extends ConfigurationEnhancer>) enhancerClass);
        } catch (ClassNotFoundException e) {
            logger.warn(
                    "Disabling Configuration Enhancer [{}] won't take effect as the enhancer class could not be found.",
                    fullyQualifiedClassName
            );
        }
        return this;
    }

    @Override
    public ComponentRegistry disableEnhancer(Class<? extends ConfigurationEnhancer> enhancerClass) {
        if (invokedEnhancers.contains(enhancerClass)) {
            logger.warn("Disabling Configuration Enhancer [{}] won't take effect as it has already been invoked. "
                                + "We recommend to invoke disabling of this enhancer before it takes effect.",
                        enhancerClass.getSimpleName());
            return this;
        }
        disabledEnhancers.add(enhancerClass);
        return this;
    }

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeProperty("initialized", initialized.get());
        descriptor.describeProperty("components", components);
        descriptor.describeProperty("decorators", decorators);
        descriptor.describeProperty("configurerEnhancers", enhancers);
        descriptor.describeProperty("modules", modules.values());
        descriptor.describeProperty("factories", factories);
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        this.beanFactory = beanFactory;
    }

    /**
     * Calls {@link #initialize()} before Spring instantiates regular singletons. If an earlier bean already
     * triggered initialization, this callback has no effect.
     *
     * @param beanFactory the bean factory being initialized
     */
    @Override
    public void initialize(ListableBeanFactory beanFactory) {
        initialize();
    }

    /**
     * Initializes {@code this ComponentRegistry} just before the first top-level application bean is instantiated.
     * <p>
     * A top-level bean is one no other bean is waiting on: nothing else is in creation. Initializing at that moment
     * means that whatever the {@link ConfigurationEnhancer enhancers} create cannot re-enter a bean that is still being
     * created, which it could when initialization is triggered by a bean created as the dependency of another.
     * <p>
     * Should no such moment occur, {@link #postProcessAfterInitialization(Object, String)} initializes instead.
     */
    @Override
    public @Nullable Object postProcessBeforeInstantiation(Class<?> beanClass, String beanName) {
        if (!initialized.get() && isSafeToInitialize(beanClass, beanName)) {
            initialize();
        }
        return null;
    }

    private boolean isSafeToInitialize(Class<?> beanClass, String beanName) {
        if (!beanFactory.containsBeanDefinition(beanName)
                || beanFactory.getBeanDefinition(beanName).getRole() == BeanDefinition.ROLE_INFRASTRUCTURE
                || BeanPostProcessor.class.isAssignableFrom(beanClass)
                || BeanFactoryPostProcessor.class.isAssignableFrom(beanClass)) {
            return false;
        }
        for (String otherBean : beanFactory.getBeanDefinitionNames()) {
            if (!otherBean.equals(beanName) && beanFactory.isCurrentlyInCreation(otherBean)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Override from the {@link BeanPostProcessor} interface.
     * <p>
     * This ensures that {@link #registerDecorator(DecoratorDefinition) registered decorators} or decorators registered
     * through {@link ConfigurationEnhancer ConfigurationEnhancers} are invoked for Spring beans that match Axon's
     * type-and-name criteria for decoration.
     * <p>
     * Will retrieve a {@link ResolvableType} from the given {@code beanName} from the
     * {@link ConfigurableListableBeanFactory} set through
     * {@link #postProcessBeanFactory(ConfigurableListableBeanFactory)} (if contained in said bean factory). Doing so
     * ensures we match decorators with the bean's registered type instead of the bean's concrete type.
     * <p>
     * Generic type checks on the {@link DecoratorDefinition} and it's invocations are suppressed as we're dealing with
     * wildcards. Furthermore, the
     * {@link DecoratorDefinition.CompletedDecoratorDefinition#matches(Component.Identifier)} invocation ensures we
     * validate if the {@link DecoratorDefinition.CompletedDecoratorDefinition#decorate(Component)} invocations is
     * valid.
     */
    @Override
    public Object postProcessAfterInitialization(Object bean,
                                                 String beanName) throws BeansException {
        if (!initialized.get() && shouldDeferInitialization(beanName)) {
            logger.debug("Deferring initialization while post processing bean with name [{}].", beanName);
            return bean;
        }
        // Ensure this ComponentRegistry is fully initialized, as this may set additional components and decorators.
        initialize();
        if (!beanFactory.containsBeanDefinition(beanName)) {
            logger.debug("Will not post process bean with name [{}] since we cannot define a Component Identifier.",
                         beanName);
            return bean;
        }

        // The merged definition carries the type of a @Bean declared in a configuration class that Spring reads with
        // ASM (component-scanned or auto-configuration), whereas the registered definition does not.
        ResolvableType beanType = beanFactory.getMergedBeanDefinition(beanName).getResolvableType();
        if (beanType == ResolvableType.NONE) {
            logger.debug("Will not post process bean with name [{}] since we cannot define a Component Identifier.",
                         beanName);
            return bean;
        }

        Component.Identifier<Object> componentId = new Component.Identifier<>(beanType.getType(), beanName);
        if (isLocalComponent(componentId)) {
            logger.debug("Will not post process component [{}] since Axon registered it directly.", componentId);
            return bean;
        }

        Component<?> springComponent = new SpringComponent<>(componentId, bean);
        //noinspection rawtypes
        for (DecoratorDefinition.CompletedDecoratorDefinition decorator : decorators) {
            //noinspection unchecked
            if (decorator.matches(componentId)) {
                //noinspection unchecked
                springComponent = decorator.decorate(springComponent);
            }
        }
        // Initialize the components lifecycle handlers, by adapting them into SmartLifecycle beans through the SpringLifecycleRegistry.
        // This ensures start or shutdown handlers included through a DecoratorDefinition also become SmartLifecycle beans.
        springComponent.initLifecycle(configuration, lifecycleRegistry);
        return springComponent.resolve(configuration);
    }

    /**
     * Checks whether {@code this ComponentRegistry} should keep deferring {@link #initialize()} while post-processing
     * the given {@code beanName}, rather than letting it trigger Axon's configuration cascade mid-construction.
     * <p>
     * Two categories of beans are deferred: {@link BeanDefinition#ROLE_INFRASTRUCTURE} beans, and beans qualified with
     * Spring Boot's {@code @ConfigurationPropertiesBinding} (typically a {@code Converter} or {@code Formatter}
     * contributed by a third-party auto-configuration, e.g. Flyway). The latter matters because Spring Boot's
     * {@code ConversionServiceDeducer} eagerly resolves <b>every</b> bean carrying that qualifier whenever it builds a
     * {@code ConversionService} for {@code @ConfigurationProperties} binding.
     * <p>
     * When a {@link ConfigurationEnhancer} triggers such a binding while a qualified converter is still
     * mid-construction, Spring re-enters that still-in-creation bean and throws
     * {@code BeanCurrentlyInCreationException}. Deferring on this qualifier keeps such converters from ever being the
     * bean that triggers {@link #initialize()} mid-construction.
     * <p>
     * The qualifier is matched via {@link BeanFactoryAnnotationUtils#isQualifierMatch} against the literal qualifier
     * value rather than the annotation type, since this module has no compile-time dependency on Spring Boot.
     * <p>
     * {@link BeanDefinition#ROLE_SUPPORT} beans and otherwise-unqualified {@link BeanDefinition#ROLE_APPLICATION} beans
     * are intentionally not deferred here. They remain eligible for Axon decoration and lifecycle registration.
     *
     * @param beanName the bean name to inspect
     * @return {@code true} if {@link #initialize()} should stay deferred while processing this bean, {@code false}
     * otherwise
     */
    private boolean shouldDeferInitialization(String beanName) {
        if (!beanFactory.containsBeanDefinition(beanName)) {
            return false;
        }
        if (beanFactory.getBeanDefinition(beanName).getRole() == BeanDefinition.ROLE_INFRASTRUCTURE) {
            return true;
        }
        return BeanFactoryAnnotationUtils.isQualifierMatch(
                CONFIGURATION_PROPERTIES_BINDING_QUALIFIER::equals, beanName, beanFactory
        );
    }

    /**
     * Checks whether the given {@code beanComponentId} is a bean {@code this ComponentRegistry} registered as part of
     * the {@link #initialize()}.
     * <p>
     * If {@code true} we are dealing with a component "local" to {@code this ComponentRegistry}. Furthermore, that
     * means the registered {@link #registerDecorator(DecoratorDefinition) decorators} have already processed for this
     * component. As such, this check can ensure we do not accidentally decorate Axon Framework components multiple
     * times.
     *
     * @param beanComponentId The identifier based on the type and name of the bean given on
     *                        {@link #postProcessAfterInitialization(Object, String)}.
     * @return {@code true} if we are dealing with a component "local" to {@code this ComponentRegistry}, {@code false}
     * otherwise.
     */
    private boolean isLocalComponent(Component.Identifier<Object> beanComponentId) {
        if (components.contains(beanComponentId)) {
            return true;
        }
        if (beanComponentId.areTypeAndNameEqual()) {
            return components.contains(new Component.Identifier<>(beanComponentId.type(), null));
        }
        return false;
    }

    /**
     * Accessor method for the {@link SpringAxonApplication} to access this registry's {@link Configuration}.
     *
     * @return The {@code Configuration} constructed by this {@link ComponentRegistry}.
     */
    public Configuration configuration() {
        return configuration;
    }

    /**
     * This method does the following steps in order:
     * <ol>
     *     <li>Look for additional {@link ConfigurationEnhancer ConfigurationEnhancers} and {@link #registerEnhancer(ConfigurationEnhancer) registers} them.</li>
     *     <li>Invoke {@link ConfigurationEnhancer#enhance(ComponentRegistry)} on all registered enhancers.</li>
     *     <li>Looks for any {@link DecoratorDefinition DecoratorDefinitions} and {@link #registerDecorator(DecoratorDefinition) registers} them.</li>
     *     <li>Decorate all registered {@code Components} by invoking all {@link #registerDecorator(DecoratorDefinition) registered decorators}.</li>
     *     <li>Registers <b>all</b> {@link Component Components} with the Application Context.</li>
     *     <li>Looks for any {@link Module Modules} and {@link #registerModule(Module) registers} them.</li>
     *     <li>Builds all registered {@code Modules} so that they become available to {@link Configuration#getModuleConfigurations()}.</li>
     *     <li>Looks for any {@link ComponentFactory ComponentFactories} and {@link #registerFactory(ComponentFactory) registers} them.</li>
     *     <li>{@link ComponentFactory#registerShutdownHandlers(LifecycleRegistry) Registers} all {@code ComponentFactory} shutdown handlers.</li>
     * </ol>
     */
    void initialize() {
        if (initialized.getAndSet(true)) {
            return;
        }
        scanForConfigurationEnhancers();
        invokeEnhancers();
        scanForDecoratorDefinitions();
        decorateComponents();
        registerLocalComponentsWithApplicationContext();
        scanForModules();
        buildModules(this.configuration);
        scanForComponentFactories();
        registerFactoryShutdownHandlers();
    }

    /**
     * Scans for additional {@link ConfigurationEnhancer ConfigurationEnhancers} through means of a
     * {@link ServiceLoader}.
     * <p>
     * If {@link #disabledEnhancers disabled}, no {@code ServiceLoader} will be invoked.
     */
    private void scanForConfigurationEnhancers() {
        if (disableEnhancerScanning) {
            return;
        }
        ServiceLoader<ConfigurationEnhancer> enhancerLoader =
                ServiceLoader.load(ConfigurationEnhancer.class, getClass().getClassLoader());
        enhancerLoader.stream()
                      .map(ServiceLoader.Provider::get)
                      .filter(enhancer -> !disabledEnhancers.contains(enhancer.getClass()))
                      .filter(this::isNotYetRegistered)
                      .forEach(this::registerEnhancer);
    }

    private boolean isNotYetRegistered(ConfigurationEnhancer enhancer) {
        return !enhancers.containsKey(enhancer.getClass().getName());
    }

    /**
     * Invoke all the {@link #registerEnhancer(ConfigurationEnhancer) registered}
     * {@link ConfigurationEnhancer enhancers} on this {@code ComponentRegistry} implementation in their
     * {@link ConfigurationEnhancer#order()}.
     * <p>
     * This will ensure all sensible default components and decorators are in place from these enhancers.
     * <p>
     * The disabled enhancers filter is invoked in a for-loop instead of as a Stream operation, as a
     * {@code ConfigurationEnhancer} can add more enhancers that should be disabled. By making the filter part of the
     * stream operation, that update is lost.
     * <p>
     * This method supports dynamic enhancer registration - if an enhancer registers another enhancer during its
     * {@link ConfigurationEnhancer#enhance(ComponentRegistry)} call, the newly registered enhancer will be processed in
     * the correct order based on its {@link ConfigurationEnhancer#order()} value relative to all unprocessed enhancers.
     * Each enhancer is processed one at a time to ensure proper ordering when new enhancers are registered
     * dynamically.
     */
    private void invokeEnhancers() {
        // Each enhancer bean is retrieved by name: getBeansOfType silently skips a bean whose creation fails on a bean
        // that is currently in creation, which would leave that enhancer out without notice.
        for (String enhancerName : listableBeanFactory.getBeanNamesForType(ConfigurationEnhancer.class)) {
            doRegisterEnhancer(enhancerName, listableBeanFactory.getBean(enhancerName, ConfigurationEnhancer.class));
        }
        Set<String> processedEnhancerKeys = new HashSet<>();

        while (processedEnhancerKeys.size() < enhancers.size()) {
            // Find the next unprocessed enhancer with the lowest order value
            Optional<Map.Entry<String, ConfigurationEnhancer>> nextEnhancer =
                    enhancers.entrySet()
                             .stream()
                             .filter(entry -> !processedEnhancerKeys.contains(entry.getKey()))
                             .min(Comparator.comparingInt(entry -> entry.getValue().order()));

            if (nextEnhancer.isEmpty()) {
                break; // No more enhancers to process
            }

            Map.Entry<String, ConfigurationEnhancer> entry = nextEnhancer.get();
            String key = entry.getKey();
            ConfigurationEnhancer enhancer = entry.getValue();

            if (!disabledEnhancers.contains(enhancer.getClass())) {
                enhancer.enhance(this);
                invokedEnhancers.add(enhancer.getClass());
            }
            processedEnhancerKeys.add(key);
        }
    }

    /**
     * Look for all beans of type {@link DecoratorDefinition} in the {@link ConfigurableListableBeanFactory} set by the
     * {@link #postProcessBeanFactory(ConfigurableListableBeanFactory)} method and
     * {@link #registerDecorator(DecoratorDefinition) registers} them.
     */
    private void scanForDecoratorDefinitions() {
        for (String decoratorName : beanFactory.getBeanNamesForType(DecoratorDefinition.class)) {
            if (beanFactory.getBean(decoratorName) instanceof DecoratorDefinition<?, ?> decorator) {
                registerDecorator(decorator);
            }
        }
    }

    /**
     * Decorate all components that have been {@link #registerComponent(ComponentDefinition) registered directly} or
     * registered through a {@link ConfigurationEnhancer}.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void decorateComponents() {
        decorators.sort(Comparator.comparingInt(DecoratorDefinition.CompletedDecoratorDefinition::order));
        for (DecoratorDefinition.CompletedDecoratorDefinition decorator : decorators) {
            for (Component.Identifier id : components.identifiers()) {
                if (decorator.matches(id)) {
                    components.replace(id, decorator::decorate);
                }
            }
        }
    }

    /**
     * Registers all {@link Component Components} that are present in the {@link Components} collection with the Spring
     * Application Context.
     * <p>
     * Each {@code Component} becomes a
     * {@link BeanDefinitionBuilder#rootBeanDefinition(ResolvableType, Supplier) root bean definition}, as that allows
     * us to use the {@link ResolvableType}. This is mandatory as we can otherwise not invoke the
     * {@link Component#resolve(Configuration)} operations as the factory method for the bean (Spring otherwise assumes
     * the given {@link Class} has the factory method named {@code "resolve"}).
     * <p>
     * The registration of {@code Components} should occur <b>after</b> all
     * {@link ConfigurationEnhancer ConfigurationEnhancers} have enhanced the configuration. By doing so, we ensure that
     * any defaults or overrides are present in the Application Context too.
     * <p>
     * A {@code Component} registered under a name becomes a
     * {@link AbstractBeanDefinition#setFallback(boolean) fallback} bean. When a dependency of its type is autowired
     * without a {@link org.springframework.beans.factory.annotation.Qualifier @Qualifier}, Spring prefers the unique
     * non-fallback candidate, which is the type-level {@code Component}, over the named ones. That mirrors how the
     * {@link Configuration} resolves the type-level component when several components of a type exist. A named
     * {@code Component} remains injectable through a {@code @Qualifier} carrying its name, which Spring matches
     * against the bean name. Unlike a primary bean, a fallback bean never competes with a {@code @Primary} bean of the
     * same type, nor does it affect lookups of the component's supertypes.
     */
    private void registerLocalComponentsWithApplicationContext() {
        components.postProcessComponents(component -> {
            String componentName = component.identifier().name();
            String beanName = Objects.requireNonNullElseGet(componentName,
                                                        () -> component.identifier().typeAsClass().getName());
            if (beanFactory.containsBeanDefinition(beanName)) {
                logger.info("Component with name [{}] is already available. Skipping registration.", beanName);
                return;
            }

            AbstractBeanDefinition definition =
                    BeanDefinitionBuilder.rootBeanDefinition(
                                                 ResolvableType.forType(component.identifier().type().getType()),
                                                 () -> component.resolve(configuration)
                                         )
                                         .getBeanDefinition();
            if (componentName != null) {
                // Named components step aside for the type-level component when a dependency is autowired by type.
                definition.setFallback(true);
            }
            ((BeanDefinitionRegistry) beanFactory).registerBeanDefinition(beanName, definition);
            // Initialize the components lifecycle handlers, by adapting them into SmartLifecycle beans through the SpringLifecycleRegistry.
            component.initLifecycle(configuration, lifecycleRegistry);
        });
    }

    /**
     * Look for all beans of type {@link Module} in the {@link ConfigurableListableBeanFactory} set by the
     * {@link #postProcessBeanFactory(ConfigurableListableBeanFactory)} method and
     * {@link #registerModule(Module) registers} them.
     */
    private void scanForModules() {
        for (String moduleName : beanFactory.getBeanNamesForType(Module.class)) {
            if (beanFactory.getBean(moduleName) instanceof Module module) {
                registerModule(module);
            }
        }
    }

    /**
     * Ensure all registered {@link Module Modules} are built too. Store their {@link Configuration} results for
     * exposure on {@link Configuration#getModuleConfigurations()}.
     */
    private void buildModules(Configuration configuration) {
        for (Module module : modules.values()) {
            var moduleRegistry = this.copyWithDecoratorsAndEnhancers();
            var builtModuleConfiguration = HierarchicalLifecycleRegistry.build(
                    lifecycleRegistry,
                    childLifecycleRegistry -> {
                        var local = moduleRegistry.createLocalConfiguration(configuration);
                        var moduleConfiguration = module.build(local, childLifecycleRegistry);
                        return moduleRegistry.buildNested(moduleConfiguration, childLifecycleRegistry);
                    }
            );
            moduleConfigurations.put(module.name(), builtModuleConfiguration);
        }
    }

    /**
     * Look for all beans of type {@link ComponentFactory} in the {@link ConfigurableListableBeanFactory} set by the
     * {@link #postProcessBeanFactory(ConfigurableListableBeanFactory)} method and
     * {@link #registerFactory(ComponentFactory) registers} them.
     */
    private void scanForComponentFactories() {
        //noinspection unchecked
        beanFactory.getBeansOfType(ComponentFactory.class)
                   .forEach((beanName, factory) -> registerFactory(factory));
    }

    /**
     * Registers the shutdown handlers for all
     * {@link #registerFactory(ComponentFactory) registered ComponentFactories}.
     */
    private void registerFactoryShutdownHandlers() {
        factories.forEach(factory -> factory.registerShutdownHandlers(lifecycleRegistry));
    }

    private class SpringConfiguration implements Configuration {

        // The hasComponent variants answer from bean definitions, without instantiating any bean, following the same
        // resolution rules as the corresponding getOptionalComponent variants. Enhancers probe for components while
        // the application context is still creating beans, and instantiating one at that point can re-enter a bean
        // that is still in creation.
        // A lookup by type that matches several beans, none of which is primary or registered by Axon under the type's
        // name, is ambiguous. The getComponent and getOptionalComponent variants then throw an
        // AmbiguousComponentMatchException rather than reporting the component as absent, so a configured default never
        // silently replaces the beans. For the same reason, hasComponent returns true as soon as any bean matches.
        // A named lookup matches the bean with that name first. Without such a bean, it matches the single bean of the
        // requested type that carries the name as its qualifier. When several beans carry that qualifier, the
        // getComponent variants fail with an AmbiguousComponentMatchException. hasComponent still returns true, as a
        // component does exist, and returning false could make callers register a replacement component.

        @Override
        public boolean hasComponent(Class<?> type, @Nullable String name) {
            String[] candidates = beanFactory.getBeanNamesForType(type, true, false);
            List<String> candidateNames = Arrays.asList(candidates);
            if (name != null) {
                return candidateNames.contains(name)
                        || !qualifiedBeanNames(ResolvableType.forClass(type), name).isEmpty();
            }
            return candidates.length > 0;
        }

        @Override
        public boolean hasComponent(TypeReference<?> typeReference, @Nullable String name) {
            ResolvableType type = ResolvableType.forType(typeReference.getType());
            if (name == null) {
                return beanFactory.getBeanNamesForType(type, true, false).length > 0;
            }
            return isDefinedAs(name, type) || !qualifiedBeanNames(type, name).isEmpty();
        }

        private boolean isDefinedAs(String beanName, ResolvableType type) {
            return beanFactory.containsBeanDefinition(beanName)
                    && type.isAssignableFrom(beanFactory.getMergedBeanDefinition(beanName).getResolvableType());
        }

        /**
         * Finds the name of the single bean of the given {@code type} that carries the given {@code qualifier}, either
         * as a {@link org.springframework.beans.factory.annotation.Qualifier @Qualifier} or as an alias. Only bean
         * definitions are inspected, so no bean is instantiated.
         *
         * @throws AmbiguousComponentMatchException when several beans of the given {@code type} carry the
         *                                          {@code qualifier}
         */
        private Optional<String> qualifiedBeanName(ResolvableType type, String qualifier) {
            List<String> qualifiedBeanNames = qualifiedBeanNames(type, qualifier);
            if (qualifiedBeanNames.size() > 1) {
                throw new AmbiguousComponentMatchException(new Component.Identifier<>(type.getType(), qualifier));
            }
            return qualifiedBeanNames.stream().findFirst();
        }

        /**
         * Finds the names of all beans of the given {@code type} that carry the given {@code qualifier}, either as a
         * {@link org.springframework.beans.factory.annotation.Qualifier @Qualifier} or as an alias. As an alias
         * identifies a single bean, like a bean name does, a bean with the {@code qualifier} as alias takes precedence
         * over beans with the {@code qualifier} as {@code @Qualifier}. Only bean definitions are inspected, so no bean
         * is instantiated.
         */
        private List<String> qualifiedBeanNames(ResolvableType type, String qualifier) {
            String[] candidates = beanFactory.getBeanNamesForType(type, true, false);
            Optional<String> aliasedBeanName =
                    Arrays.stream(candidates)
                          .filter(beanName -> Arrays.asList(beanFactory.getAliases(beanName)).contains(qualifier))
                          .findFirst();
            if (aliasedBeanName.isPresent()) {
                return List.of(aliasedBeanName.get());
            }
            return Arrays.stream(candidates)
                         .filter(beanName -> SpringUtils.isQualifierMatch(beanName, beanFactory, qualifier, false))
                         .toList();
        }

        private boolean isPrimary(String beanName) {
            return beanFactory.containsBeanDefinition(beanName) && beanFactory.getBeanDefinition(beanName).isPrimary();
        }

        @Override
        public <C> C getComponent(Class<C> type) {
            try {
                return beanFactory.getBean(type);
            } catch (NoUniqueBeanDefinitionException e) {
                // Let's try to find a bean with the exact name instead.
                C bean = beanFactory.getBeansOfType(type)
                                    .get(type.getName());
                if (bean == null) {
                    throw ambiguousMatch(type, e);
                }
                return bean;
            } catch (NoSuchBeanDefinitionException e) {
                throw new ComponentNotFoundException(type, null, e);
            }
        }

        @Override
        public <C> C getComponent(Class<C> type,
                                  @Nullable String name) {
            Assert.notNull(name, () -> "Spring does not allow the use of null names for component retrieval.");
            //noinspection DataFlowIssue
            try {
                return beanFactory.getBean(name, type);
            } catch (NoSuchBeanDefinitionException | BeanNotOfRequiredTypeException e) {
                return qualifiedBeanName(ResolvableType.forClass(type), name)
                        .map(beanName -> beanFactory.getBean(beanName, type))
                        .orElseThrow(() -> new ComponentNotFoundException(type, name, e));
            }
        }

        @Override
        public <C> Optional<C> getOptionalComponent(Class<C> type) {
            try {
                return Optional.of(getComponent(type));
            } catch (ComponentNotFoundException e) {
                return Optional.empty();
            }
        }

        @Override
        public <C> Optional<C> getOptionalComponent(Class<C> type,
                                                    @Nullable String name) {
            Map<String, C> beansOfType = beanFactory.getBeansOfType(type);
            if (beansOfType.containsKey(name)) {
                return Optional.of(beansOfType.get(name));
            } else if (name == null && beansOfType.containsKey(type.getName())) {
                // When name is null and a bean name equals FQCN, it is a configured Axon component based on type only.
                return Optional.of(beansOfType.get(type.getName()));
            } else if (name == null) {
                // Spring requires a non-null name, so we divert to the name-less method if name equals null.
                return getOptionalComponent(type);
            } else {
                return qualifiedBeanName(ResolvableType.forClass(type), name)
                        .map(beanName -> beanFactory.getBean(beanName, type));
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <C> C getComponent(TypeReference<C> typeReference) {
            ResolvableType type = ResolvableType.forType(typeReference.getType());
            try {
                return beanFactory.<C>getBeanProvider(type).getObject();
            } catch (NoUniqueBeanDefinitionException e) {
                // Axon registers a component without a name under the name of its (raw) type.
                String typeName = type.toClass().getName();
                if (Arrays.asList(beanFactory.getBeanNamesForType(type)).contains(typeName)) {
                    return (C) beanFactory.getBean(typeName);
                }
                throw ambiguousMatch(typeReference.getType(), e);
            } catch (NoSuchBeanDefinitionException e) {
                throw new ComponentNotFoundException(typeReference, null, e);
            }
        }

        @Override
        public <C> C getComponent(TypeReference<C> typeReference, @Nullable String name) {
            Assert.notNull(name, () -> "Spring does not allow the use of null names for component retrieval.");
            Optional<C> component = getOptionalComponent(typeReference, name);
            if (component.isPresent()) {
                return component.get();
            }
            // Callers can tell a missing bean apart from a bean of another type by a NoSuchBeanDefinitionException
            // cause, like in getComponent(Class, String).
            //noinspection DataFlowIssue - getOptionalComponent asserts a non-null name
            Throwable cause = beanFactory.containsBeanDefinition(name) ? null : new NoSuchBeanDefinitionException(name);
            throw new ComponentNotFoundException(typeReference, name, cause);
        }

        @Override
        public <C> Optional<C> getOptionalComponent(TypeReference<C> typeReference) {
            try {
                return Optional.of(getComponent(typeReference));
            } catch (ComponentNotFoundException e) {
                return Optional.empty();
            }
        }

        @Override
        @SuppressWarnings("unchecked,DataFlowIssue")
        public <C> Optional<C> getOptionalComponent(TypeReference<C> typeReference, @Nullable String name) {
            Assert.notNull(name, () -> "Spring does not allow the use of null names for component retrieval.");
            ResolvableType type = ResolvableType.forType(typeReference.getType());
            if (isDefinedAs(name, type)) {
                return Optional.of((C) beanFactory.getBean(name));
            }
            return qualifiedBeanName(type, name).map(beanName -> (C) beanFactory.getBean(beanName));
        }

        @Override
        public <C> C getComponent(Class<C> type,
                                  @Nullable String name,
                                  Supplier<C> defaultImpl) {
            return getOptionalComponent(type, name).orElseGet(defaultImpl);
        }

        private static AmbiguousComponentMatchException ambiguousMatch(Type type,
                                                                       NoUniqueBeanDefinitionException cause) {
            AmbiguousComponentMatchException exception =
                    new AmbiguousComponentMatchException(new Component.Identifier<>(type, null));
            // The cause lists the names of the candidate beans.
            exception.initCause(cause);
            return exception;
        }

        @Override
        public List<Configuration> getModuleConfigurations() {
            return List.copyOf(moduleConfigurations.values());
        }

        @Override
        public Optional<Configuration> getModuleConfiguration(String name) {
            return Optional.ofNullable(moduleConfigurations.get(name));
        }

        @Nullable
        @Override
        public Configuration getParent() {
            BeanFactory parentBeanFactory = beanFactory.getParentBeanFactory();
            if (parentBeanFactory != null) {
                return parentBeanFactory.getBean(Configuration.class);
            }
            return null;
        }

        @Override
        public void describeTo(ComponentDescriptor descriptor) {
            descriptor.describeProperty("components", components);
            descriptor.describeProperty("modules", moduleConfigurations.values());
        }

        @Override
        public <C> Map<String, C> getComponents(Class<C> type) {
            Map<String, C> result = new LinkedHashMap<>();

            // 1. Get all beans of the specified type from Spring context
            Map<String, C> beansOfType = beanFactory.getBeansOfType(type);

            // 2. Process each bean - check if it's an "unnamed" Axon component
            //    When Axon registers a component without a name, Spring uses the component's actual class FQCN as bean name
            beansOfType.forEach((beanName, bean) -> {
                // Check if the bean name equals the bean's actual runtime class name
                // If yes, this is an unnamed Axon component -> use null as key
                // If no, this is a named component -> use the bean name as key
                if (beanName.equals(bean.getClass().getName())) {
                    result.put(null, bean);
                } else {
                    result.put(beanName, bean);
                }
            });

            // 3. Collect from all module configurations (recursively)
            for (Configuration moduleConfig : getModuleConfigurations()) {
                Map<String, C> moduleComponents = moduleConfig.getComponents(type);
                result.putAll(moduleComponents);
            }

            return Collections.unmodifiableMap(result);
        }
    }

    private static final class SpringComponent<T> implements Component<T> {

        private final Identifier<T> identifier;
        private final T bean;

        private SpringComponent(Identifier<T> identifier, T bean) {
            this.identifier = identifier;
            this.bean = bean;
        }

        @Override
        public Identifier<T> identifier() {
            return identifier;
        }

        @Override
        public T resolve(Configuration configuration) {
            return bean;
        }

        @Override
        public boolean isInstantiated() {
            return true;
        }

        @Override
        public void initLifecycle(Configuration configuration,
                                  LifecycleRegistry lifecycleRegistry) {
            // Unimplemented since Spring manages the lifecycle of all beans.
        }

        @Override
        public boolean isInitialized() {
            return true;
        }

        @Override
        public void describeTo(ComponentDescriptor descriptor) {
            descriptor.describeProperty("identifier", identifier);
            descriptor.describeProperty("bean", bean);
        }
    }
}
