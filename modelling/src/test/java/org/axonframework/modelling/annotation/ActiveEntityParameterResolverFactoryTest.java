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

package org.axonframework.modelling.annotation;

import org.axonframework.common.Priority;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.MultiParameterResolverFactory;
import org.axonframework.messaging.core.annotation.ParameterResolver;
import org.axonframework.messaging.core.annotation.ParameterResolverFactory;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.annotation.Timestamp;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.modelling.EntityEvolver;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating the {@link ActiveEntityParameterResolverFactory}: which parameters it resolves to the active
 * entity state, which it leaves to other resolvers, and that it is registered like any other resolver factory.
 *
 * @author Mateusz Nowak
 */
class ActiveEntityParameterResolverFactoryTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(1);

    private final ActiveEntityParameterResolverFactory testSubject = new ActiveEntityParameterResolverFactory();

    private record Happened() {

    }

    private interface Identifiable {

    }

    @SuppressWarnings("unused")
    private static final ParameterResolver<Object> FIXED_OTHER_RESOLVER = new ParameterResolver<>() {
        @Override
        public CompletableFuture<Object> resolveParameterValue(ProcessingContext context) {
            return CompletableFuture.completedFuture("other");
        }

        @Override
        public boolean matches(ProcessingContext context) {
            return true;
        }
    };

    private static class Shape implements Identifiable {

        @EventHandler
        static Shape onHappened(Happened event, @Nullable Shape state) {
            return state;
        }

        @EventHandler
        static Circle onHappenedWithSubtype(Happened event, @Nullable Circle state) {
            return state;
        }

        @EventHandler
        static Shape onHappenedWithSuperType(Happened event, @Nullable Identifiable state) {
            return (Shape) state;
        }

        @EventHandler
        static Shape onHappenedWithEventFirstOnly(Shape event) {
            return event;
        }

        @EventHandler
        static Shape onHappenedWithUnrelatedParameter(Happened event, String unrelated) {
            return null;
        }

        @EventHandler
        static Shape onHappenedWithObjectParameter(Happened event, Object anything) {
            return null;
        }

        @EventHandler
        static Shape onHappenedWithMessageParameter(Happened event, EventMessage message) {
            return null;
        }

        @EventHandler
        Shape onHappenedAsInstance(Happened event, Shape other) {
            return other;
        }

        static Shape notAHandler(Happened event, Shape state) {
            return state;
        }
    }

    private static class Circle extends Shape {

    }

    private static Method method(String name, Class<?>... parameterTypes) throws NoSuchMethodException {
        return Shape.class.getDeclaredMethod(name, parameterTypes);
    }

    private ParameterResolver<?> resolverFor(Method method, int parameterIndex) {
        return testSubject.createInstance(method, method.getParameters(), parameterIndex);
    }

    @Nested
    class ResolvedParameters {

        @Test
        void resolvesEntityTypedParameterAfterThePayloadOfStaticEventHandler() throws Exception {
            // given
            Method handler = method("onHappened", Happened.class, Shape.class);

            // when / then
            assertThat(resolverFor(handler, 1)).isNotNull();
        }

        @Test
        void resolvesParameterTypedAsSubtypeOfTheDeclaringEntity() throws Exception {
            // given
            Method handler = method("onHappenedWithSubtype", Happened.class, Circle.class);

            // when / then
            assertThat(resolverFor(handler, 1)).isNotNull();
        }

        @Test
        void resolvesParameterTypedAsSuperTypeOfTheDeclaringEntity() throws Exception {
            // given
            Shape active = new Shape();
            ProcessingContext context = ActiveEntity.addToContext(new StubProcessingContext(), active);
            ParameterResolver<?> resolver =
                    resolverFor(method("onHappenedWithSuperType", Happened.class, Identifiable.class), 1);

            // when / then
            assertThat(resolver.matches(context)).isTrue();
            assertThat(resolver.resolveParameterValue(context)).succeedsWithin(TIMEOUT).isEqualTo(active);
        }

        @Test
        void doesNotMatchAnActiveEntityThatIsNotOfTheParameterType() throws Exception {
            // given
            ProcessingContext context = ActiveEntity.addToContext(new StubProcessingContext(), new Shape());
            ParameterResolver<?> resolver =
                    resolverFor(method("onHappenedWithSubtype", Happened.class, Circle.class), 1);

            // when / then
            assertThat(resolver.matches(context)).isFalse();
        }

        @Test
        void resolvesTheActiveEntityWhileItIsBeingEvolved() throws Exception {
            // given
            Shape active = new Shape();
            ProcessingContext context = ActiveEntity.addToContext(new StubProcessingContext(), active);
            ParameterResolver<?> resolver = resolverFor(method("onHappened", Happened.class, Shape.class), 1);

            // when / then
            assertThat(resolver.matches(context)).isTrue();
            assertThat(resolver.resolveParameterValue(context)).succeedsWithin(TIMEOUT).isEqualTo(active);
        }

        @Test
        void resolvesNullWhileTheEntityDoesNotExistYet() throws Exception {
            // given
            ProcessingContext context = ActiveEntity.addToContext(new StubProcessingContext(), null);
            ParameterResolver<?> resolver = resolverFor(method("onHappened", Happened.class, Shape.class), 1);

            // when / then
            assertThat(resolver.matches(context)).isTrue();
            assertThat(resolver.resolveParameterValue(context)).succeedsWithin(TIMEOUT).isNull();
        }

        @Test
        void doesNotMatchOutsideOfEntityEvolution() throws Exception {
            // given
            ParameterResolver<?> resolver = resolverFor(method("onHappened", Happened.class, Shape.class), 1);

            // when / then
            assertThat(resolver.matches(new StubProcessingContext())).isFalse();
        }
    }

    @Nested
    class IgnoredParameters {

        @Test
        void ignoresThePayloadParameter() throws Exception {
            assertThat(resolverFor(method("onHappenedWithEventFirstOnly", Shape.class), 0)).isNull();
        }

        @Test
        void ignoresParameterOfUnrelatedType() throws Exception {
            assertThat(resolverFor(method("onHappenedWithUnrelatedParameter", Happened.class, String.class), 1))
                    .isNull();
        }

        @Test
        void ignoresObjectTypedParameter() throws Exception {
            assertThat(resolverFor(method("onHappenedWithObjectParameter", Happened.class, Object.class), 1))
                    .isNull();
        }

        @Test
        void ignoresMessageTypedParameter() throws Exception {
            assertThat(resolverFor(method("onHappenedWithMessageParameter", Happened.class, EventMessage.class), 1))
                    .isNull();
        }

        @Test
        void ignoresInstanceEventHandlers() throws Exception {
            assertThat(resolverFor(method("onHappenedAsInstance", Happened.class, Shape.class), 1)).isNull();
        }

        @Test
        void ignoresStaticMethodsThatAreNoEventHandlers() throws Exception {
            assertThat(resolverFor(method("notAHandler", Happened.class, Shape.class), 1)).isNull();
        }
    }

    @Nested
    class Registration {

        @Priority(Priority.LAST)
        private static class CatchAllFactory implements ParameterResolverFactory {

            private final ParameterResolver<Object> resolver;

            private CatchAllFactory(ParameterResolver<Object> resolver) {
                this.resolver = resolver;
            }

            @Override
            public ParameterResolver<?> createInstance(Executable executable, Parameter[] parameters, int index) {
                return resolver;
            }
        }

        @Test
        void precedesCatchAllFactoriesThatResolveEveryParameter() throws Exception {
            // given a catch-all factory with the last priority, such as the test fixture's resource resolver
            ParameterResolver<Object> catchAllResolver = new ParameterResolver<>() {
                @Override
                public CompletableFuture<Object> resolveParameterValue(ProcessingContext context) {
                    return CompletableFuture.completedFuture("catch-all");
                }

                @Override
                public boolean matches(ProcessingContext context) {
                    return false;
                }
            };
            Method handler = method("onHappened", Happened.class, Shape.class);

            // when
            ParameterResolver<?> resolver =
                    MultiParameterResolverFactory.ordered(new CatchAllFactory(catchAllResolver), testSubject)
                                                 .createInstance(handler, handler.getParameters(), 1);

            // then the entity state is still resolved by the active entity resolver
            assertThat(resolver).isNotSameAs(catchAllResolver).isNotNull();
        }

        @Test
        void precedesFactoriesWithTheDefaultPriorityThatResolveTheSameParameter() throws Exception {
            // given another factory resolving the same parameter with the default priority, like a Spring bean or a
            // configuration component of the entity's type
            ParameterResolverFactory otherFactory = (executable, parameters, index) -> FIXED_OTHER_RESOLVER;
            Method handler = method("onHappened", Happened.class, Shape.class);

            // when
            ParameterResolver<?> resolver = MultiParameterResolverFactory.ordered(otherFactory, testSubject)
                                                                         .createInstance(handler,
                                                                                         handler.getParameters(),
                                                                                         1);

            // then the state parameter receives the active entity
            Shape active = new Shape();
            ProcessingContext context = ActiveEntity.addToContext(new StubProcessingContext(), active);
            assertThat(resolver).isNotNull();
            assertThat(resolver.resolveParameterValue(context)).succeedsWithin(TIMEOUT).isEqualTo(active);
        }

        @Test
        void yieldsToHigherPriorityFactoriesThatResolveTheSameParameter() throws Exception {
            // given a factory with a higher priority, like the one resolving @InjectComponent parameters
            Method handler = method("onHappened", Happened.class, Shape.class);

            // when
            ParameterResolver<?> resolver = MultiParameterResolverFactory.ordered(testSubject,
                                                                                  new HigherPriorityFactory())
                                                                         .createInstance(handler,
                                                                                         handler.getParameters(),
                                                                                         1);

            // then
            assertThat(resolver).isSameAs(FIXED_OTHER_RESOLVER);
        }

        @Priority(Priority.HIGHER)
        private static class HigherPriorityFactory implements ParameterResolverFactory {

            @Override
            public ParameterResolver<?> createInstance(Executable executable, Parameter[] parameters, int index) {
                return FIXED_OTHER_RESOLVER;
            }
        }

        @Test
        void isRegisteredLikeAnyOtherParameterResolverFactory() throws Exception {
            // given the resolver factories discovered on the classpath
            var classpathFactories = ClasspathParameterResolverFactory.forClass(Shape.class);
            Method handler = method("onHappened", Happened.class, Shape.class);

            // when
            ParameterResolver<?> resolver = classpathFactories.createInstance(handler, handler.getParameters(), 1);

            // then the entity-typed parameter is resolved to the active entity
            Shape active = new Shape();
            ProcessingContext context = ActiveEntity.addToContext(new StubProcessingContext(), active);
            assertThat(resolver).isNotNull();
            assertThat(resolver.resolveParameterValue(context)).succeedsWithin(TIMEOUT).isEqualTo(active);
        }
    }

    @Nested
    class StateAmongOtherParameters {

        private record Opened() {

        }

        private record Deposited(int amount) {

        }

        @SuppressWarnings("unused")
        private record Ledger(@Nullable Ledger previous,
                              int balance,
                              String messageIdentifier,
                              Metadata metadata,
                              @Nullable String contextMessageIdentifier,
                              Instant timestamp) {

            @EventHandler
            static Ledger onOpened(Opened event,
                                   EventMessage message,
                                   Metadata metadata,
                                   @Nullable Ledger state,
                                   ProcessingContext context,
                                   @Timestamp Instant timestamp) {
                return new Ledger(state, 0, message.identifier(), metadata, contextMessageIdentifier(context),
                                  timestamp);
            }

            @EventHandler
            static Ledger onDeposited(Deposited event,
                                      EventMessage message,
                                      Metadata metadata,
                                      ProcessingContext context,
                                      @Timestamp Instant timestamp,
                                      @Nullable Ledger state) {
                int balance = state == null ? 0 : state.balance();
                return new Ledger(state, balance + event.amount(), message.identifier(), metadata,
                                  contextMessageIdentifier(context), timestamp);
            }

            private static @Nullable String contextMessageIdentifier(ProcessingContext context) {
                Message message = Message.fromContext(context);
                return message == null ? null : message.identifier();
            }
        }

        private final EntityEvolver<Ledger> evolver = new AnnotationBasedEntityEvolvingComponent<>(
                Ledger.class,
                new DelegatingEventConverter(new JacksonConverter()),
                new ClassBasedMessageTypeResolver(),
                ClasspathParameterResolverFactory.forClass(Ledger.class),
                ClasspathHandlerDefinition.forClass(Ledger.class)
        );

        @Test
        void resolvesNullStateBetweenOtherParametersWhileTheEntityDoesNotExistYet() {
            // given
            EventMessage opened = asEventMessage(new Opened()).withMetadata(Map.of("key", "opened"));

            // when
            Ledger result = evolver.evolve(null, opened, StubProcessingContext.forMessage(opened));

            // then
            assertThat(result).isNotNull();
            assertThat(result.previous()).isNull();
            assertThat(result.messageIdentifier()).isEqualTo(opened.identifier());
            assertThat(result.metadata()).isEqualTo(Metadata.with("key", "opened"));
            assertThat(result.contextMessageIdentifier()).isEqualTo(opened.identifier());
            assertThat(result.timestamp()).isEqualTo(opened.timestamp());
        }

        @Test
        void resolvesExistingStateAsTheLastParameterAfterOtherParameters() {
            // given
            EventMessage opened = asEventMessage(new Opened());
            Ledger existing = evolver.evolve(null, opened, StubProcessingContext.forMessage(opened));
            EventMessage deposited = asEventMessage(new Deposited(5)).withMetadata(Map.of("key", "deposited"));

            // when
            Ledger result = evolver.evolve(existing, deposited, StubProcessingContext.forMessage(deposited));

            // then
            assertThat(result).isNotNull();
            assertThat(result.previous()).isSameAs(existing);
            assertThat(result.balance()).isEqualTo(5);
            assertThat(result.messageIdentifier()).isEqualTo(deposited.identifier());
            assertThat(result.metadata()).isEqualTo(Metadata.with("key", "deposited"));
            assertThat(result.contextMessageIdentifier()).isEqualTo(deposited.identifier());
            assertThat(result.timestamp()).isEqualTo(deposited.timestamp());
        }
    }
}
