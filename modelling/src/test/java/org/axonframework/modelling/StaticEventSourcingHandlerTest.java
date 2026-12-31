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

package org.axonframework.modelling;

import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.MetadataValue;
import org.axonframework.messaging.core.annotation.UnsupportedHandlerException;
import org.axonframework.messaging.core.interception.annotation.MessageHandlerInterceptor;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.axonframework.modelling.annotation.AnnotationBasedEntityEvolvingComponent;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.messaging.core.annotation.AnnotatedHandlerInspector.inspectType;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating {@code static} {@code @EventHandler} support in the
 * {@link AnnotationBasedEntityEvolvingComponent}, where the event is the first parameter and the current entity state
 * is injected as an additional parameter that may be {@code null}. This expresses a functional evolve step of the form
 * {@code (Event, @Nullable State) -> State}, covering create-from-{@code null}, ordinary evolution, declining creation,
 * and rejecting removal of an existing entity.
 *
 * @author Mateusz Nowak
 */
class StaticEventSourcingHandlerTest {

    private static final EventConverter converter = new DelegatingEventConverter(new JacksonConverter());
    private static final ClassBasedMessageTypeResolver messageTypeResolver = new ClassBasedMessageTypeResolver();

    private static final EntityEvolver<Counter> COUNTER_EVOLVER = new AnnotationBasedEntityEvolvingComponent<>(
            Counter.class, converter, messageTypeResolver,
            ClasspathParameterResolverFactory.forClass(Counter.class),
            ClasspathHandlerDefinition.forClass(Counter.class)
    );

    private record Created() {

    }

    private record Incremented(int by) {

    }

    private record Deleted() {

    }

    @SuppressWarnings("unused")
    private static final class Counter {

        private final int value;

        private Counter(int value) {
            this.value = value;
        }

        @EventHandler
        static Counter onCreated(Created event, @Nullable Counter state) {
            return new Counter(0);
        }

        @EventHandler
        static Counter onIncremented(Incremented event, @Nullable Counter state) {
            // A functional evolve: only meaningful once the counter exists.
            return state == null ? null : new Counter(state.value + event.by());
        }

        @EventHandler
        static Counter onDeleted(Deleted event, @Nullable Counter state) {
            // Removal: the entity no longer exists after this event.
            return null;
        }
    }

    @Nested
    class CreationFromNull {

        @Test
        void staticHandlerCreatesEntityFromNullOnFirstEvent() {
            // given
            EventMessage event = asEventMessage(new Created());
            var context = StubProcessingContext.forMessage(event);

            // when
            Counter result = COUNTER_EVOLVER.evolve(null, event, context);

            // then
            assertThat(result).isNotNull();
            assertThat(result.value).isZero();
        }

        @Test
        void staticHandlerReturningNullDeclinesCreation() {
            // given / when
            EventMessage event = asEventMessage(new Incremented(5));
            var context = StubProcessingContext.forMessage(event);

            // when - the counter does not exist yet and the handler declines to create it
            Counter result = COUNTER_EVOLVER.evolve(null, event, context);

            // then
            assertThat(result).isNull();
        }
    }

    @Nested
    class Evolution {

        @Test
        void staticHandlerEvolvesExistingStateOnSubsequentEvents() {
            // given
            Counter created = COUNTER_EVOLVER.evolve(null,
                                                     asEventMessage(new Created()),
                                                     StubProcessingContext.forMessage(asEventMessage(new Created())));

            // when
            EventMessage increment = asEventMessage(new Incremented(3));
            Counter result = COUNTER_EVOLVER.evolve(created, increment, StubProcessingContext.forMessage(increment));

            // then
            assertThat(result).isNotNull();
            assertThat(result.value).isEqualTo(3);
        }

        @Test
        void foldsSequenceOfEventsFromNull() {
            // given
            EventMessage created = asEventMessage(new Created());
            EventMessage inc2 = asEventMessage(new Incremented(2));
            EventMessage inc5 = asEventMessage(new Incremented(5));

            // when
            Counter state = COUNTER_EVOLVER.evolve(null, created, StubProcessingContext.forMessage(created));
            state = COUNTER_EVOLVER.evolve(state, inc2, StubProcessingContext.forMessage(inc2));
            state = COUNTER_EVOLVER.evolve(state, inc5, StubProcessingContext.forMessage(inc5));

            // then
            assertThat(state).isNotNull();
            assertThat(state.value).isEqualTo(7);
        }
    }

    @Nested
    class NoStateParameter {

        @SuppressWarnings("unused")
        private static final class FromEvent {

            private final int value;

            private FromEvent(int value) {
                this.value = value;
            }

            // Static handler with NO state parameter: creates from the event, ignoring any prior state.
            @EventHandler
            static FromEvent onCreated(Created event) {
                return new FromEvent(0);
            }
        }

        private final EntityEvolver<FromEvent> evolver = new AnnotationBasedEntityEvolvingComponent<>(
                FromEvent.class, converter, messageTypeResolver,
                ClasspathParameterResolverFactory.forClass(FromEvent.class),
                ClasspathHandlerDefinition.forClass(FromEvent.class)
        );

        @Test
        void staticHandlerWithoutStateParameterCreatesFromEvent() {
            // given
            var event = asEventMessage(new Created());
            var context = StubProcessingContext.forMessage(event);

            // when the entity does not exist yet
            FromEvent result = evolver.evolve(null, event, context);

            // then the static handler still creates it from the event, without declaring a state parameter
            assertThat(result).isNotNull();
            assertThat(result.value).isZero();
        }
    }

    @Nested
    class Removal {

        @Test
        void staticHandlerReturningNullForExistingEntityIsRejected() {
            // given a created counter
            EventMessage created = asEventMessage(new Created());
            Counter state = COUNTER_EVOLVER.evolve(null, created, StubProcessingContext.forMessage(created));

            // when a static handler returns null for the now-existing entity, then it is rejected: an entity that
            // exists cannot be removed by returning null (model end-of-life as a terminal state instead).
            EventMessage deleted = asEventMessage(new Deleted());
            var context = StubProcessingContext.forMessage(deleted);
            assertThatThrownBy(() -> COUNTER_EVOLVER.evolve(state, deleted, context))
                    .isInstanceOf(StateEvolvingException.class)
                    .hasMessageContaining("cannot be removed by returning null");
        }
    }

    @Nested
    class InstanceHandlerInteraction {

        @SuppressWarnings("unused")
        private static final class MixedCounter {

            private int value;
            private boolean instanceHandlerInvoked;

            @EventHandler
            static MixedCounter onCreated(Created event, @Nullable MixedCounter state) {
                return new MixedCounter();
            }

            @EventHandler
            void onIncremented(Incremented event) {
                // Instance handler: can only run once the entity exists.
                this.value += event.by();
                this.instanceHandlerInvoked = true;
            }
        }

        private static final EntityEvolver<MixedCounter> MIXED_EVOLVER = new AnnotationBasedEntityEvolvingComponent<>(
                MixedCounter.class, converter, messageTypeResolver,
                ClasspathParameterResolverFactory.forClass(MixedCounter.class),
                ClasspathHandlerDefinition.forClass(MixedCounter.class)
        );

        @Test
        void instanceHandlerIsSkippedWhileStateIsNull() {
            // given / when - no static handler for Incremented, entity absent
            EventMessage increment = asEventMessage(new Incremented(4));
            MixedCounter result = MIXED_EVOLVER.evolve(null, increment, StubProcessingContext.forMessage(increment));

            // then
            assertThat(result).isNull();
        }

        @Test
        void instanceHandlerRunsAfterStaticCreation() {
            // given
            EventMessage created = asEventMessage(new Created());
            MixedCounter state = MIXED_EVOLVER.evolve(null, created, StubProcessingContext.forMessage(created));

            // when
            EventMessage increment = asEventMessage(new Incremented(4));
            state = MIXED_EVOLVER.evolve(state, increment, StubProcessingContext.forMessage(increment));

            // then
            assertThat(state).isNotNull();
            assertThat(state.value).isEqualTo(4);
            assertThat(state.instanceHandlerInvoked).isTrue();
        }
    }

    @Nested
    class ParameterResolution {

        @SuppressWarnings("unused")
        private record MetadataAware(String lastMetadata) {

            @EventHandler
            static MetadataAware onCreated(Created event,
                                           @Nullable MetadataAware state,
                                           @MetadataValue("sampleKey") String metadata) {
                return new MetadataAware(metadata);
            }
        }

        @Test
        void resolvesEventPayloadAndAdditionalParametersAlongsideNullableState() {
            // given
            EntityEvolver<MetadataAware> evolver = new AnnotationBasedEntityEvolvingComponent<>(
                    MetadataAware.class, converter, messageTypeResolver,
                    ClasspathParameterResolverFactory.forClass(MetadataAware.class),
                    ClasspathHandlerDefinition.forClass(MetadataAware.class)
            );
            EventMessage event = new org.axonframework.messaging.eventhandling.GenericEventMessage(
                    messageTypeResolver.resolveOrThrow(Created.class),
                    new Created(),
                    org.axonframework.messaging.core.Metadata.with("sampleKey", "sampleValue")
            );
            var context = StubProcessingContext.forMessage(event);

            // when
            MetadataAware result = evolver.evolve(null, event, context);

            // then
            assertThat(result).isNotNull();
            assertThat(result.lastMetadata()).isEqualTo("sampleValue");
        }
    }

    @Nested
    class ReturnTypeValidation {

        @SuppressWarnings("unused")
        private static final class VoidReturning {

            @EventHandler
            static void onCreated(Created event, @Nullable VoidReturning state) {
            }
        }

        @SuppressWarnings("unused")
        private static final class UnrelatedTypeReturning {

            @EventHandler
            static String onCreated(Created event, @Nullable UnrelatedTypeReturning state) {
                return "not the next state";
            }
        }

        @SuppressWarnings("unused")
        private static final class ObjectReturning {

            @EventHandler
            static Object onCreated(Created event, @Nullable ObjectReturning state) {
                return "not the next state";
            }
        }

        sealed interface Vehicle permits Car, Bike {

            @EventHandler
            static Car onCreated(Created event, @Nullable Vehicle state) {
                return new Car();
            }
        }

        record Car() implements Vehicle {

        }

        record Bike() implements Vehicle {

        }

        private static <E> AnnotationBasedEntityEvolvingComponent<E> evolverFor(Class<E> type) {
            return new AnnotationBasedEntityEvolvingComponent<>(
                    type, converter, messageTypeResolver,
                    ClasspathParameterResolverFactory.forClass(type),
                    ClasspathHandlerDefinition.forClass(type)
            );
        }

        @Test
        void staticHandlerReturningVoidIsRejectedAtConstruction() {
            // when / then a static handler that cannot return the next state is a configuration mistake
            assertThatThrownBy(() -> evolverFor(VoidReturning.class))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("onCreated")
                    .hasMessageContaining("declares [void]")
                    .hasMessageContaining("use an instance handler to mutate the current entity");
        }

        @Test
        void staticHandlerReturningUnrelatedTypeIsRejectedAtConstruction() {
            assertThatThrownBy(() -> evolverFor(UnrelatedTypeReturning.class))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("Return the next entity state");
        }

        @Test
        void staticHandlerDeclaringObjectAndReturningAnUnrelatedValueIsRejectedWhenEvolving() {
            // given a static handler whose declared return type cannot be checked at construction
            var evolver = evolverFor(ObjectReturning.class);
            EventMessage created = asEventMessage(new Created());

            // when / then the unrelated value it returns is not silently ignored
            assertThatThrownBy(() -> evolver.evolve(null, created, StubProcessingContext.forMessage(created)))
                    .isInstanceOf(StateEvolvingException.class)
                    .hasMessageContaining("returned [java.lang.String]");
        }

        @Test
        void staticHandlerOnSuperTypeReturningConcreteSubtypeIsAcceptedForEverySubtype() {
            // given a static creator on the super type that returns one concrete subtype

            // when / then each concrete type's evolver, which inherits the handler, still builds
            assertThat(evolverFor(Bike.class).supportedEvents())
                    .contains(messageTypeResolver.resolveOrThrow(Created.class).qualifiedName());
            assertThat(evolverFor(Car.class).supportedEvents())
                    .contains(messageTypeResolver.resolveOrThrow(Created.class).qualifiedName());
        }
    }

    @Nested
    class PolymorphicSuperTypeCreation {

        sealed interface Shape permits Circle, Square {

            @EventHandler
            static Shape onCreated(CreatedCircle event, @Nullable Shape state) {
                return new Circle(event.radius());
            }
        }

        record Circle(int radius) implements Shape {

        }

        record Square(int side) implements Shape {

        }

        private record CreatedCircle(int radius) {

        }

        @Test
        void staticSuperTypeHandlerCreatesConcreteSubtypeFromNull() {
            // given
            EntityEvolver<Shape> evolver = new AnnotationBasedEntityEvolvingComponent<>(
                    Shape.class,
                    inspectType(
                            Shape.class,
                            messageTypeResolver,
                            ClasspathParameterResolverFactory.forClass(Shape.class),
                            ClasspathHandlerDefinition.forClass(Shape.class),
                            Set.of(Circle.class, Square.class)
                    ),
                    converter,
                    messageTypeResolver,
                    Set.of(Shape.class, Circle.class, Square.class)
            );
            EventMessage event = asEventMessage(new CreatedCircle(7));
            var context = StubProcessingContext.forMessage(event);

            // when
            Shape result = evolver.evolve(null, event, context);

            // then
            assertThat(result).isInstanceOf(Circle.class);
            assertThat(((Circle) result).radius()).isEqualTo(7);
        }
    }

    @Nested
    class InstanceInterceptors {

        @SuppressWarnings("unused")
        private static final class Audited {

            private static final List<String> STATICALLY_INTERCEPTED = new CopyOnWriteArrayList<>();

            private final List<String> intercepted = new ArrayList<>();

            @MessageHandlerInterceptor(messageType = EventMessage.class)
            static void interceptStatically(EventMessage event) {
                STATICALLY_INTERCEPTED.add(event.type().name());
            }

            @MessageHandlerInterceptor(messageType = EventMessage.class)
            void intercept(EventMessage event) {
                intercepted.add(event.type().name());
            }

            @EventHandler
            static Audited onCreated(Created event, @Nullable Audited state) {
                return new Audited();
            }
        }

        private final EntityEvolver<Audited> evolver = new AnnotationBasedEntityEvolvingComponent<>(
                Audited.class, converter, messageTypeResolver,
                ClasspathParameterResolverFactory.forClass(Audited.class),
                ClasspathHandlerDefinition.forClass(Audited.class)
        );

        @Test
        void staticHandlerCreatesEntityWhileOnlyItsStaticInterceptorCanRun() {
            // given
            Audited.STATICALLY_INTERCEPTED.clear();
            EventMessage created = asEventMessage(new Created());

            // when
            Audited result = evolver.evolve(null, created, StubProcessingContext.forMessage(created));

            // then
            assertThat(result).isNotNull();
            assertThat(result.intercepted).isEmpty();
            assertThat(Audited.STATICALLY_INTERCEPTED).containsExactly(created.type().name());
        }

        @Test
        void instanceInterceptorRunsOnceTheEntityExists() {
            // given
            Audited existing = new Audited();
            EventMessage created = asEventMessage(new Created());

            // when
            evolver.evolve(existing, created, StubProcessingContext.forMessage(created));

            // then
            assertThat(existing.intercepted).containsExactly(created.type().name());
        }
    }

    @Nested
    class StateParameterTypedAsOneSubtype {

        sealed interface Shape permits Circle, Square {

            @EventHandler
            static Shape onResized(Resized event, @Nullable Circle state) {
                return state == null ? null : new Circle(event.size());
            }
        }

        record Circle(int radius) implements Shape {

        }

        record Square(int side) implements Shape {

        }

        private record Resized(int size) {

        }

        private final EntityEvolver<Shape> evolver = new AnnotationBasedEntityEvolvingComponent<>(
                Shape.class,
                inspectType(
                        Shape.class,
                        messageTypeResolver,
                        ClasspathParameterResolverFactory.forClass(Shape.class),
                        ClasspathHandlerDefinition.forClass(Shape.class),
                        Set.of(Circle.class, Square.class)
                ),
                converter,
                messageTypeResolver,
                Set.of(Shape.class, Circle.class, Square.class)
        );

        @Test
        void handlerEvolvesTheSubtypeItsStateParameterDeclares() {
            // given
            EventMessage resized = asEventMessage(new Resized(5));

            // when
            Shape result = evolver.evolve(new Circle(2), resized, StubProcessingContext.forMessage(resized));

            // then
            assertThat(result).isEqualTo(new Circle(5));
        }

        @Test
        void handlerIsSkippedForAnotherSubtype() {
            // given
            EventMessage resized = asEventMessage(new Resized(5));

            // when
            Shape result = evolver.evolve(new Square(2), resized, StubProcessingContext.forMessage(resized));

            // then
            assertThat(result).isEqualTo(new Square(2));
        }
    }

    @Nested
    class HandlersWithoutStateParameter {

        private static final AtomicInteger CALLS = new AtomicInteger();

        @SuppressWarnings("unused")
        private static final class VoidReturning {

            @EventHandler
            static void onIncremented(Incremented event) {
                CALLS.incrementAndGet();
            }
        }

        @SuppressWarnings("unused")
        private static final class NullReturning {

            @EventHandler
            static NullReturning onIncremented(Incremented event) {
                CALLS.incrementAndGet();
                return null;
            }
        }

        @SuppressWarnings("unused")
        private static final class UnrelatedTypeReturning {

            @EventHandler
            static String onIncremented(Incremented event) {
                CALLS.incrementAndGet();
                return "not the next state";
            }
        }

        private static <E> E evolveExisting(Class<E> type, E existing) {
            EntityEvolver<E> evolver = new AnnotationBasedEntityEvolvingComponent<>(
                    type, converter, messageTypeResolver,
                    ClasspathParameterResolverFactory.forClass(type),
                    ClasspathHandlerDefinition.forClass(type)
            );
            EventMessage incremented = asEventMessage(new Incremented(1));
            return evolver.evolve(existing, incremented, StubProcessingContext.forMessage(incremented));
        }

        @Test
        void staticVoidHandlerRunsAndKeepsTheExistingEntity() {
            // given
            CALLS.set(0);
            VoidReturning existing = new VoidReturning();

            // when
            VoidReturning result = evolveExisting(VoidReturning.class, existing);

            // then
            assertThat(result).isSameAs(existing);
            assertThat(CALLS).hasValue(1);
        }

        @Test
        void staticHandlerReturningNullKeepsTheExistingEntity() {
            // given
            CALLS.set(0);
            NullReturning existing = new NullReturning();

            // when
            NullReturning result = evolveExisting(NullReturning.class, existing);

            // then
            assertThat(result).isSameAs(existing);
            assertThat(CALLS).hasValue(1);
        }

        @Test
        void staticHandlerReturningAnUnrelatedValueKeepsTheExistingEntity() {
            // given
            CALLS.set(0);
            UnrelatedTypeReturning existing = new UnrelatedTypeReturning();

            // when
            UnrelatedTypeReturning result = evolveExisting(UnrelatedTypeReturning.class, existing);

            // then
            assertThat(result).isSameAs(existing);
            assertThat(CALLS).hasValue(1);
        }
    }
}
