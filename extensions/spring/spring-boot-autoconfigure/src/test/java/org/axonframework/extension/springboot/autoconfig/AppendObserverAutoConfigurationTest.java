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

import org.axonframework.eventsourcing.eventstore.AppendObserver;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.eventsourcing.eventstore.MultiAppendObserver;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probes what a Spring Boot user has to declare to observe appends, with zero, one and two observer beans.
 */
class AppendObserverAutoConfigurationTest {

    private static final List<String> OBSERVATIONS = new CopyOnWriteArrayList<>();

    private final ApplicationContextRunner testContext = new ApplicationContextRunner()
            .withPropertyValues("axon.axonserver.enabled=false", "axon.eventstorage.jpa.polling-interval=0");

    @Test
    void withoutAnAppendObserverBeanTheEngineIsNotDecorated() {
        testContext.withUserConfiguration(NoObserverContext.class).run(context -> assertThat(
                context.getBean(EventStorageEngine.class).getClass().getSimpleName()
        ).isNotEqualTo("AppendObservingEventStorageEngine"));
    }

    @Test
    void oneAppendObserverBeanObservesTheAppend() {
        OBSERVATIONS.clear();
        testContext.withUserConfiguration(OneObserverContext.class).run(context -> {
            // when
            publish(context);

            // then
            assertThat(OBSERVATIONS).containsExactly("metrics:Committed");
        });
    }

    @Test
    void twoAppendObserverBeansFailTheStartup() {
        testContext.withUserConfiguration(TwoObserversContext.class).run(context -> assertThat(
                context.getStartupFailure()
        ).hasRootCauseInstanceOf(NoUniqueBeanDefinitionException.class));
    }

    @Test
    void twoAppendObserverBeansCombinedInAPrimaryMultiAppendObserverAreEachCalledOnce() {
        OBSERVATIONS.clear();
        testContext.withUserConfiguration(TwoObserversContext.class, PrimaryMultiObserverContext.class)
                   .run(context -> {
                       // when
                       publish(context);

                       // then
                       assertThat(OBSERVATIONS).containsExactly("metrics:Committed", "audit:Committed");
                   });
    }

    private static void publish(ApplicationContext context) {
        context.getBean(EventStore.class)
               .publish(null, EventTestUtils.createEvent(0))
               .orTimeout(5, TimeUnit.SECONDS)
               .join();
    }

    private static AppendObserver recording(String name) {
        return observation -> OBSERVATIONS.add(name + ":" + observation.outcome().getClass().getSimpleName());
    }

    @Configuration
    @EnableAutoConfiguration
    static class NoObserverContext {

    }

    @Configuration
    @EnableAutoConfiguration
    static class OneObserverContext {

        @Bean
        AppendObserver metricsObserver() {
            return recording("metrics");
        }
    }

    @Configuration
    @EnableAutoConfiguration
    static class TwoObserversContext {

        @Bean
        AppendObserver metricsObserver() {
            return recording("metrics");
        }

        @Bean
        AppendObserver auditObserver() {
            return recording("audit");
        }
    }

    @Configuration
    static class PrimaryMultiObserverContext {

        @Bean
        @Primary
        AppendObserver appendObservers(AppendObserver metricsObserver, AppendObserver auditObserver) {
            return new MultiAppendObserver(metricsObserver, auditObserver);
        }
    }
}
