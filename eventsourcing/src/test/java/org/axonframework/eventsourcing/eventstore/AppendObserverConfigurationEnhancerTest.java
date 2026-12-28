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

package org.axonframework.eventsourcing.eventstore;

import org.axonframework.common.configuration.BaseModule;
import org.axonframework.common.configuration.Configuration;
import org.axonframework.conversion.GeneralConverter;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine;
import org.axonframework.eventsourcing.eventstore.tracing.TracingEventStorageEngine;
import org.axonframework.eventsourcing.snapshot.inmemory.InMemorySnapshotStore;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.axonframework.messaging.tracing.SpanFactory;
import org.axonframework.messaging.tracing.support.TestSpanFactory;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.common.FutureUtils.joinAndUnwrap;

/**
 * Test class validating the {@link AppendObserverConfigurationEnhancer}.
 *
 * @author Alexey Afanasyev
 */
class AppendObserverConfigurationEnhancerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final List<AppendObservation> observations = new CopyOnWriteArrayList<>();
    private final AppendObserver recordingObserver = observations::add;

    @Nested
    class Decoration {

        @Test
        void reportsAppendsToTheRegisteredAppendObserver() {
            // given
            EventSourcingConfigurer configurer = EventSourcingConfigurer.create().componentRegistry(
                    registry -> registry.registerComponent(AppendObserver.class, config -> recordingObserver)
            );
            EventStore eventStore = configurer.build().getComponent(EventStore.class);

            // when
            joinAndUnwrap(eventStore.publish(null, EventTestUtils.createEvent(0)), TIMEOUT);

            // then
            assertThat(observations).singleElement()
                                    .extracting(AppendObservation::outcome)
                                    .isInstanceOf(AppendObservation.Outcome.Committed.class);
        }

        @Test
        void leavesTheEventStorageEngineUndecoratedWhenNoAppendObserverIsRegistered() {
            // given
            InMemoryEventStorageEngine engine = new InMemoryEventStorageEngine();
            EventSourcingConfigurer configurer = EventSourcingConfigurer.create().componentRegistry(
                    registry -> registry.registerComponent(EventStorageEngine.class, config -> engine)
            );

            // when
            Configuration configuration = configurer.build();

            // then
            assertThat(configuration.getComponent(EventStorageEngine.class)).isSameAs(engine);
        }

        @Test
        void decoratesTheEventStorageEngineOfAModuleExactlyOnce() {
            // given
            InMemoryEventStorageEngine engine = new InMemoryEventStorageEngine();
            EventSourcingConfigurer configurer = EventSourcingConfigurer.create().componentRegistry(
                    registry -> registry.registerComponent(AppendObserver.class, config -> recordingObserver)
                                        .registerModule(new TestModule("module").componentRegistry(
                                                moduleRegistry -> moduleRegistry.registerComponent(
                                                        EventStorageEngine.class, config -> engine
                                                )
                                        ))
            );

            // when
            Configuration moduleConfiguration = configurer.build().getModuleConfiguration("module").orElseThrow();

            // then
            assertThat(moduleConfiguration.getComponent(EventStorageEngine.class)).isInstanceOfSatisfying(
                    AppendObservingEventStorageEngine.class,
                    observing -> assertThat(observing.decoratedDelegate()).isSameAs(engine)
            );
        }
    }

    @Nested
    class DecorationOrder {

        @Test
        void observesAppendsOutsideOfTheSnapshotSupportingDecorator() {
            // given
            EventSourcingConfigurer configurer = EventSourcingConfigurer.create().componentRegistry(
                    registry -> registry.registerComponent(AppendObserver.class, config -> recordingObserver)
                                        .registerComponent(SnapshotStore.class, config -> new InMemorySnapshotStore(
                                                config.getComponent(GeneralConverter.class)
                                        ))
            );

            // when
            EventStorageEngine engine = configurer.build().getComponent(EventStorageEngine.class);

            // then
            assertThat(engine).isInstanceOfSatisfying(
                    AppendObservingEventStorageEngine.class,
                    observing -> assertThat(observing.decoratedDelegate())
                            .isInstanceOf(SnapshotCapableEventStorageEngine.class)
            );
        }

        @Test
        void observesAppendsInsideOfTheTracingDecorator() {
            // given
            EventSourcingConfigurer configurer = EventSourcingConfigurer.create().componentRegistry(
                    registry -> registry.registerComponent(AppendObserver.class, config -> recordingObserver)
                                        .registerComponent(SpanFactory.class, config -> new TestSpanFactory())
            );

            // when
            EventStorageEngine engine = configurer.build().getComponent(EventStorageEngine.class);

            // then
            assertThat(engine).isInstanceOfSatisfying(
                    TracingEventStorageEngine.class,
                    tracing -> assertThat(tracing.decoratedDelegate())
                            .isInstanceOf(AppendObservingEventStorageEngine.class)
            );
        }
    }

    private static class TestModule extends BaseModule<TestModule> {

        private TestModule(String name) {
            super(name);
        }
    }
}
