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

import org.axonframework.common.configuration.DecoratorDefinition;
import org.axonframework.eventsourcing.eventstore.AppendObservation;
import org.axonframework.eventsourcing.eventstore.AppendObserver;
import org.axonframework.eventsourcing.eventstore.AppendObservingEventStorageEngine;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probes what a Spring Boot user has to declare to observe appends.
 */
class AppendObserverAutoConfigurationTest {

    private static final List<AppendObservation> OBSERVATIONS = new CopyOnWriteArrayList<>();

    private final ApplicationContextRunner testContext = new ApplicationContextRunner()
            .withPropertyValues("axon.axonserver.enabled=false", "axon.eventstorage.jpa.polling-interval=0");

    @Test
    void anAppendObserverBeanAloneObservesNothing() {
        OBSERVATIONS.clear();
        testContext.withUserConfiguration(ObserverOnlyContext.class).run(context -> {
            // when
            context.getBean(EventStore.class)
                   .publish(null, EventTestUtils.createEvent(0))
                   .orTimeout(5, TimeUnit.SECONDS)
                   .join();

            // then
            assertThat(context.getBean(EventStorageEngine.class))
                    .isNotInstanceOf(AppendObservingEventStorageEngine.class);
            assertThat(OBSERVATIONS).isEmpty();
        });
    }

    @Test
    void theReferenceGuideBeansObserveTheAppend() {
        OBSERVATIONS.clear();
        testContext.withUserConfiguration(ReferenceGuideContext.class).run(context -> {
            // when
            context.getBean(EventStore.class)
                   .publish(null, EventTestUtils.createEvent(0))
                   .orTimeout(5, TimeUnit.SECONDS)
                   .join();

            // then
            assertThat(context.getBean(EventStorageEngine.class))
                    .isInstanceOf(AppendObservingEventStorageEngine.class);
            assertThat(OBSERVATIONS).singleElement()
                                    .extracting(AppendObservation::outcome)
                                    .isInstanceOf(AppendObservation.Outcome.Committed.class);
        });
    }

    @Test
    void twoAppendObserverBeansFailTheStartup() {
        testContext.withUserConfiguration(TwoObserversContext.class).run(context -> assertThat(
                context.getStartupFailure()
        ).hasRootCauseInstanceOf(NoUniqueBeanDefinitionException.class));
    }

    @Configuration
    @EnableAutoConfiguration
    static class TwoObserversContext {

        @Bean
        DecoratorDefinition<EventStorageEngine, AppendObservingEventStorageEngine> appendObservation() {
            return AppendObservingEventStorageEngine.decoratorDefinition();
        }

        @Bean
        AppendObserver metricsObserver() {
            return OBSERVATIONS::add;
        }

        @Bean
        AppendObserver loggingObserver() {
            return OBSERVATIONS::add;
        }
    }

    @Configuration
    @EnableAutoConfiguration
    static class ObserverOnlyContext {

        @Bean
        AppendObserver recordingObserver() {
            return OBSERVATIONS::add;
        }
    }

    @Configuration
    @EnableAutoConfiguration
    static class ReferenceGuideContext {

        @Bean
        DecoratorDefinition<EventStorageEngine, AppendObservingEventStorageEngine> appendObservation() {
            return AppendObservingEventStorageEngine.decoratorDefinition();
        }

        @Bean
        AppendObserver recordingObserver() {
            return OBSERVATIONS::add;
        }
    }
}
