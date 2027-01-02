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

import org.axonframework.common.configuration.BaseModule;
import org.axonframework.common.configuration.ComponentRegistry;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.common.configuration.DecoratorDefinition;
import org.axonframework.common.configuration.DefaultComponentRegistry;
import org.axonframework.common.configuration.Module;
import org.axonframework.messaging.core.configuration.MessagingConfigurationDefaults;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.BeanCurrentlyInCreationException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Test class validating the initialization of the {@link SpringComponentRegistry}.
 *
 * @author Mateusz Nowak
 */
class SpringComponentRegistryInitializationTest {

    @Test
    void shouldDeferInitializationForInfrastructureBeans() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
        lifecycleRegistry.setBeanFactory(beanFactory);

        RootBeanDefinition infrastructureBean = new RootBeanDefinition(Object.class);
        infrastructureBean.setRole(RootBeanDefinition.ROLE_INFRASTRUCTURE);
        beanFactory.registerBeanDefinition("infrastructureBean", infrastructureBean);
        beanFactory.registerBeanDefinition("applicationBean", new RootBeanDefinition(Object.class));
        beanFactory.registerBeanDefinition(
                "testEnhancer",
                BeanDefinitionBuilder.rootBeanDefinition(TestEnhancer.class).getBeanDefinition()
        );

        SpringComponentRegistry testSubject = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
        testSubject.postProcessBeanFactory(beanFactory);

        testSubject.postProcessAfterInitialization(new Object(), "infrastructureBean");
        assertThat(beanFactory.containsSingleton("testEnhancer")).isFalse();

        testSubject.postProcessAfterInitialization(new Object(), "applicationBean");
        assertThat(beanFactory.containsSingleton("testEnhancer")).isTrue();
    }

    @Test
    void shouldDeferInitializationForConfigurationPropertiesBindingQualifiedBeans() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
        lifecycleRegistry.setBeanFactory(beanFactory);

        // A ROLE_APPLICATION bean qualified like Spring Boot's ConfigurationPropertiesBinding converters
        // (e.g. Flyway's stringOrNumberMigrationVersionConverter) must be deferred.
        beanFactory.registerBeanDefinition(
                "qualifiedBean",
                BeanDefinitionBuilder.rootBeanDefinition(QualifiedConverterBean.class).getBeanDefinition()
        );
        beanFactory.registerBeanDefinition("applicationBean", new RootBeanDefinition(Object.class));
        beanFactory.registerBeanDefinition(
                "testEnhancer",
                BeanDefinitionBuilder.rootBeanDefinition(TestEnhancer.class).getBeanDefinition()
        );

        SpringComponentRegistry testSubject = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
        testSubject.postProcessBeanFactory(beanFactory);

        testSubject.postProcessAfterInitialization(new QualifiedConverterBean(), "qualifiedBean");
        assertThat(beanFactory.containsSingleton("testEnhancer")).isFalse();

        testSubject.postProcessAfterInitialization(new Object(), "applicationBean");
        assertThat(beanFactory.containsSingleton("testEnhancer")).isTrue();
    }

    @Test
    void enhancerBeanNamedAfterItsClassReplacesServiceLoadedEnhancer() {
        // given
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
        lifecycleRegistry.setBeanFactory(beanFactory);
        // MessagingConfigurationDefaults is also registered through the ServiceLoader
        beanFactory.registerBeanDefinition(
                MessagingConfigurationDefaults.class.getName(),
                BeanDefinitionBuilder.rootBeanDefinition(MessagingConfigurationDefaults.class).getBeanDefinition()
        );
        beanFactory.registerBeanDefinition("applicationBean", new RootBeanDefinition(Object.class));

        SpringComponentRegistry testSubject = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
        testSubject.postProcessBeanFactory(beanFactory);

        // when
        testSubject.postProcessAfterInitialization(new Object(), "applicationBean");

        // then
        assertThatCode(testSubject::copyWithDecoratorsAndEnhancers).doesNotThrowAnyException();
    }

    @Test
    void enhancerBeanWithCustomNameOfServiceLoadedTypeSurvivesCopy() {
        // given
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
        lifecycleRegistry.setBeanFactory(beanFactory);
        // MessagingConfigurationDefaults is also registered through the ServiceLoader
        beanFactory.registerBeanDefinition(
                "customNamedEnhancer",
                BeanDefinitionBuilder.rootBeanDefinition(MessagingConfigurationDefaults.class).getBeanDefinition()
        );
        beanFactory.registerBeanDefinition("applicationBean", new RootBeanDefinition(Object.class));

        SpringComponentRegistry testSubject = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
        testSubject.postProcessBeanFactory(beanFactory);

        // when
        testSubject.postProcessAfterInitialization(new Object(), "applicationBean");

        // then
        assertThatCode(testSubject::copyWithDecoratorsAndEnhancers).doesNotThrowAnyException();
    }

    @Test
    void programmaticEnhancerWithServiceLoadedClassNameReplacesServiceLoaderAndSurvivesCopy() {
        // given
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
        lifecycleRegistry.setBeanFactory(beanFactory);
        beanFactory.registerBeanDefinition("applicationBean", new RootBeanDefinition(Object.class));

        AtomicBoolean replacementInvoked = new AtomicBoolean(false);
        SpringComponentRegistry testSubject = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
        testSubject.postProcessBeanFactory(beanFactory);
        testSubject.registerEnhancer(MessagingConfigurationDefaults.class.getName(),
                                     registry -> replacementInvoked.set(true));

        // when
        testSubject.postProcessAfterInitialization(new Object(), "applicationBean");

        // then
        assertThat(replacementInvoked).isTrue();
        assertThatCode(testSubject::copyWithDecoratorsAndEnhancers).doesNotThrowAnyException();
    }

    @Test
    void multipleProgrammaticEnhancersOfSameTypeWithDifferentNamesAreInvokedAndSurviveCopy() {
        // given
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
        lifecycleRegistry.setBeanFactory(beanFactory);
        beanFactory.registerBeanDefinition("applicationBean", new RootBeanDefinition(Object.class));

        AtomicBoolean firstInvoked = new AtomicBoolean(false);
        AtomicBoolean secondInvoked = new AtomicBoolean(false);
        SpringComponentRegistry testSubject = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
        testSubject.postProcessBeanFactory(beanFactory);
        testSubject.disableEnhancerScanning();
        testSubject.registerEnhancer("first", new RecordingEnhancer(firstInvoked))
                   .registerEnhancer("second", new RecordingEnhancer(secondInvoked));

        // when
        testSubject.postProcessAfterInitialization(new Object(), "applicationBean");

        // then
        assertThat(firstInvoked).isTrue();
        assertThat(secondInvoked).isTrue();

        firstInvoked.set(false);
        secondInvoked.set(false);
        DefaultComponentRegistry copy = testSubject.copyWithDecoratorsAndEnhancers();
        copy.build(lifecycleRegistry);
        assertThat(firstInvoked).isTrue();
        assertThat(secondInvoked).isTrue();
    }

    @Nested
    class FactoryBeanInitialization {

        @ParameterizedTest
        @ValueSource(strings = {"decorator", "module"})
        void reportsFactoryBeanCurrentlyInCreation(String factoryMethod) {
            // given
            DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
            SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
            lifecycleRegistry.setBeanFactory(beanFactory);
            SpringComponentRegistry registry = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
            beanFactory.registerBeanDefinition("applicationBean", new RootBeanDefinition(Object.class));
            beanFactory.registerBeanDefinition("factory", new RootBeanDefinition(DefinitionFactory.class, () -> {
                registry.postProcessAfterInitialization(new Object(), "applicationBean");
                return new DefinitionFactory();
            }));
            RootBeanDefinition product = new RootBeanDefinition();
            product.setFactoryBeanName("factory");
            product.setFactoryMethodName(factoryMethod);
            beanFactory.registerBeanDefinition(factoryMethod, product);
            registry.postProcessBeanFactory(beanFactory);

            // when
            Throwable failure = catchThrowable(() -> beanFactory.getBean("factory"));

            // then
            assertThat(failure).isInstanceOf(BeanCreationException.class);
            assertThat(((BeanCreationException) failure).getMostSpecificCause())
                    .isInstanceOfSatisfying(BeanCurrentlyInCreationException.class,
                                            cause -> assertThat(cause.getBeanName()).isEqualTo("factory"));
        }
    }

    @Nested
    class NullBeanDefinitions {

        @Test
        void skipsNullValuedDecoratorAndModuleBeansDuringInitialization() {
            // given
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                SpringComponentRegistry registry = registerRegistry(context);
                context.register(NullBeansConfiguration.class);

                // when
                assertThatCode(context::refresh).doesNotThrowAnyException();

                // then
                NullBeansConfiguration configuration = context.getBean(NullBeansConfiguration.class);
                assertThat(configuration.decoratorFactoryInvoked).isTrue();
                assertThat(configuration.moduleFactoryInvoked).isTrue();
                assertThat(registry.configuration().getModuleConfigurations()).isEmpty();
                assertThat(context.getBean("greeting", String.class)).isEqualTo("hello");
            }
        }
    }

    @Nested
    class ConfigurationClassBeanRegistration {

        @Test
        void appliesDecoratorDeclaredOnConfigurationClass() {
            // given
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                registerRegistry(context);
                context.register(DecoratorConfiguration.class);

                // when
                assertThatCode(context::refresh).doesNotThrowAnyException();

                // then
                assertThat(context.getBean("greeting", String.class)).isEqualTo("hello!");
            }
        }

        @Test
        void appliesModuleDeclaredOnConfigurationClass() {
            // given
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                SpringComponentRegistry registry = registerRegistry(context);
                context.register(ModuleConfiguration.class);

                // when
                assertThatCode(context::refresh).doesNotThrowAnyException();

                // then
                var moduleConfiguration = registry.configuration().getModuleConfiguration("test-module");
                assertThat(moduleConfiguration).isPresent();
                assertThat(moduleConfiguration.get().getComponent(String.class, "moduleValue"))
                        .isEqualTo("from-module");
            }
        }
    }

    private static SpringComponentRegistry registerRegistry(AnnotationConfigApplicationContext context) {
        DefaultListableBeanFactory beanFactory = context.getDefaultListableBeanFactory();
        SpringLifecycleRegistry lifecycleRegistry = new SpringLifecycleRegistry();
        lifecycleRegistry.setBeanFactory(beanFactory);
        SpringComponentRegistry componentRegistry = new SpringComponentRegistry(beanFactory, lifecycleRegistry);
        componentRegistry.disableEnhancerScanning();

        // Infrastructure beans, so they don't themselves trigger initialize().
        context.registerBean(
                "springLifecycleRegistry",
                SpringLifecycleRegistry.class,
                () -> lifecycleRegistry,
                beanDefinition -> beanDefinition.setRole(BeanDefinition.ROLE_INFRASTRUCTURE)
        );
        context.registerBean(
                "springComponentRegistry",
                SpringComponentRegistry.class,
                () -> componentRegistry,
                beanDefinition -> beanDefinition.setRole(BeanDefinition.ROLE_INFRASTRUCTURE)
        );
        return componentRegistry;
    }

    static class TestModule extends BaseModule<TestModule> {

        private TestModule(String name) {
            super(name);
        }
    }

    @Configuration
    static class NullBeansConfiguration {

        final AtomicBoolean decoratorFactoryInvoked = new AtomicBoolean(false);
        final AtomicBoolean moduleFactoryInvoked = new AtomicBoolean(false);

        @Bean
        @Nullable
        DecoratorDefinition<?, ?> nullDecorator() {
            decoratorFactoryInvoked.set(true);
            return null;
        }

        @Bean
        @Nullable
        Module nullModule() {
            moduleFactoryInvoked.set(true);
            return null;
        }

        @Bean
        String greeting() {
            return "hello";
        }
    }

    @Configuration
    static class DecoratorConfiguration {

        @Bean
        String greeting() {
            return "hello";
        }

        @Bean
        DecoratorDefinition<String, String> greetingDecorator() {
            return DecoratorDefinition.forTypeAndName(String.class, "greeting")
                                      .with((config, name, delegate) -> delegate + "!");
        }
    }

    @Configuration
    static class ModuleConfiguration {

        @Bean
        Module testModule() {
            return new TestModule("test-module")
                    .componentRegistry(registry -> registry.registerComponent(
                            String.class, "moduleValue", config -> "from-module"
                    ));
        }
    }

    private static class DefinitionFactory {

        public DecoratorDefinition<?, ?> decorator() {
            throw new AssertionError("Factory method invoked before factory initialization completed");
        }

        public Module module() {
            throw new AssertionError("Factory method invoked before factory initialization completed");
        }
    }

    @SuppressWarnings("unused")
    private static class TestEnhancer implements ConfigurationEnhancer {

        @Override
        public void enhance(ComponentRegistry registry) {
            // No-op
        }
    }

    private record RecordingEnhancer(AtomicBoolean invoked) implements ConfigurationEnhancer {

        @Override
        public void enhance(ComponentRegistry registry) {
            invoked.set(true);
        }
    }

    @Qualifier("org.springframework.boot.context.properties.ConfigurationPropertiesBinding")
    private static class QualifiedConverterBean {

    }
}
