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

package org.axonframework.extension.springboot.autoconfig;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.configuration.Module;
import org.axonframework.messaging.core.SubscribableEventSource;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorModule;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventstreaming.StreamableEventSource;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating that an {@link EventProcessorModule} declared as a {@link Module} bean results in an event
 * processor when the bean method does not invoke {@code build()} on it.
 */
class EventProcessorModuleBeanTest {

    private ApplicationContextRunner testContext;

    @BeforeEach
    void setUp() {
        testContext = new ApplicationContextRunner()
                .withUserConfiguration(DefaultContext.class)
                .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");
    }

    @Nested
    class PooledStreaming {

        @Test
        void customizedModuleBeanHandlesEvents() {
            testContext.withUserConfiguration(CustomizedPooledContext.class)
                       .run(context -> {
                           // given
                           assertThat(context).hasNotFailed();
                           assertThat(context.getBean(AxonConfiguration.class)).isNotNull();

                           // when
                           context.getBean(EventGateway.class).publish(null, "event")
                                  .orTimeout(5, TimeUnit.SECONDS).join();

                           // then
                           assertThat(context.getBean(CountDownLatch.class).await(5, TimeUnit.SECONDS)).isTrue();
                       });
        }

        @Test
        void moduleBeanWithoutEventSourceFailsStartupNamingTheProcessor() {
            testContext.withUserConfiguration(NotCustomizedPooledContext.class)
                       .run(context -> assertThat(context)
                               .getFailure()
                               .hasRootCauseInstanceOf(AxonConfigurationException.class)
                               .rootCause()
                               .hasMessageContaining("StreamableEventSource")
                               .hasMessageContaining("probe"));
        }
    }

    @Nested
    class Subscribing {

        @Test
        void customizedModuleBeanHandlesEvents() {
            testContext.withUserConfiguration(CustomizedSubscribingContext.class)
                       .run(context -> {
                           // given
                           assertThat(context).hasNotFailed();
                           assertThat(context.getBean(AxonConfiguration.class)).isNotNull();

                           // when
                           context.getBean(EventGateway.class).publish(null, "event")
                                  .orTimeout(5, TimeUnit.SECONDS).join();

                           // then
                           assertThat(context.getBean(CountDownLatch.class).await(5, TimeUnit.SECONDS)).isTrue();
                       });
        }
    }

    @Configuration
    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class DefaultContext {

        @Bean
        public TokenStore tokenStore() {
            return new InMemoryTokenStore();
        }

        @Bean
        public CountDownLatch handled() {
            return new CountDownLatch(1);
        }
    }

    static class CustomizedPooledContext {

        @Bean
        public Module probeProcessor(CountDownLatch handled) {
            return EventProcessorModule
                    .pooledStreaming("probe")
                    .eventHandlingComponents(components -> components.autodetected(
                            "probeHandler", cfg -> new ProbeHandler(handled)
                    ))
                    .customized((cfg, c) -> c.eventSource(cfg.getComponent(StreamableEventSource.class))
                                             .tokenStore(cfg.getComponent(TokenStore.class)));
        }
    }

    static class NotCustomizedPooledContext {

        @Bean
        public Module probeProcessor(CountDownLatch handled) {
            return EventProcessorModule
                    .pooledStreaming("probe")
                    .eventHandlingComponents(components -> components.autodetected(
                            "probeHandler", cfg -> new ProbeHandler(handled)
                    ))
                    .notCustomized();
        }
    }

    static class CustomizedSubscribingContext {

        @Bean
        public Module probeProcessor(CountDownLatch handled) {
            return EventProcessorModule
                    .subscribing("probe")
                    .eventHandlingComponents(components -> components.autodetected(
                            "probeHandler", cfg -> new ProbeHandler(handled)
                    ))
                    .customized((cfg, c) -> c.eventSource(cfg.getComponent(SubscribableEventSource.class)));
        }
    }

    static class ProbeHandler {

        private final CountDownLatch handled;

        ProbeHandler(CountDownLatch handled) {
            this.handled = handled;
        }

        @SuppressWarnings("unused")
        @EventHandler
        public void on(String event) {
            handled.countDown();
        }
    }
}
