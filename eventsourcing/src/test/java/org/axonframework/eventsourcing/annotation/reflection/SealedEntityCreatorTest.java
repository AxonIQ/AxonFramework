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

package org.axonframework.eventsourcing.annotation.reflection;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.eventsourcing.EntityMissingAfterFirstEventException;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.annotation.AnnotationMessageTypeResolver;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.Event;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.repository.ManagedEntity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating that an {@link EntityCreator @EntityCreator} with a sealed payload parameter creates the entity
 * from every concrete subtype.
 *
 * @author Mateusz Nowak
 */
class SealedEntityCreatorTest {

    private static final String ID = "portal-of-glory";
    private static final AnnotationMessageTypeResolver TYPE_RESOLVER = new AnnotationMessageTypeResolver();

    @Nested
    class GivenACreatorWithASealedParameter {

        @Test
        void createsAPolymorphicEntityFromTheFirstStoredEventAndEvolvesIt() {
            // when
            var built = publishThenLoad(new DwellingBuilt(ID, "angel"), new CreaturesGrown(ID, 5));
            var captured = publishThenLoad(new DwellingCaptured(ID, "roland"), new CreaturesGrown(ID, 5));

            // then
            assertThat(built).isEqualTo(new NeutralDwelling("angel", 5));
            assertThat(captured).isEqualTo(new OwnedDwelling("roland", 5));
        }

        @Test
        void createsTheEntityFromAJsonPayloadConvertedToTheSubtype() {
            // given
            var event = json(DwellingBuilt.class, Map.of("dwellingId", ID, "creatureId", "angel"));

            // when
            var dwelling = create(factoryOf(Dwelling.class, NeutralDwelling.class, OwnedDwelling.class), event);

            // then
            assertThat(dwelling).isEqualTo(new NeutralDwelling("angel", 0));
        }

        @Test
        void createsTheEntityFromAnEventUnderTheNameOfTheSealedType() {
            // given
            var event = asEventMessage(new GenericMessage(
                    TYPE_RESOLVER.resolveOrThrow(DwellingEvent.class), new DwellingBuilt(ID, "angel")
            ));

            // when
            var dwelling = create(factoryOf(Dwelling.class, NeutralDwelling.class, OwnedDwelling.class), event);

            // then
            assertThat(dwelling).isEqualTo(new NeutralDwelling("angel", 0));
        }

        @Test
        void failsWhenTheCreatorReturnsNullForASubtype() {
            // given
            var testSubject = factoryOf(Dwelling.class, NeutralDwelling.class, OwnedDwelling.class);

            // when / then
            assertThatThrownBy(() -> create(testSubject, event(new CreaturesGrown(ID, 5))))
                    .isInstanceOf(EntityMissingAfterFirstEventException.class);
        }

        private static Dwelling publishThenLoad(Object... events) {
            var configuration = EventSourcingConfigurer
                    .create()
                    .registerEntity(EventSourcedEntityModule.autodetected(String.class, Dwelling.class))
                    .start();
            try {
                configuration.getComponent(EventGateway.class).publish(null, events)
                             .orTimeout(10, TimeUnit.SECONDS).join();
                return configuration.getComponent(UnitOfWorkFactory.class).create().executeWithResult(
                        context -> configuration.getComponent(StateManager.class)
                                                .repository(Dwelling.class, String.class)
                                                .load(ID, context)
                                                .thenApply(ManagedEntity::entity)
                ).orTimeout(10, TimeUnit.SECONDS).join();
            } finally {
                configuration.shutdown();
            }
        }
    }

    @Nested
    class GivenOtherCreatorsNextToTheSealedOne {

        @Test
        void prefersTheCreatorOfTheSubtypeItself() {
            // given
            var testSubject = factoryOf(CreatedByRecordOrFamily.class);

            // when / then
            assertThat(create(testSubject, event(new DwellingBuilt(ID, "angel"))).creator).isEqualTo("record");
            assertThat(create(testSubject, event(new DwellingCaptured(ID, "roland"))).creator).isEqualTo("family");
        }

        @Test
        void prefersTheCreatorOfTheNarrowestSealedType() {
            // given
            var testSubject = factoryOf(CreatedByNestedFamily.class);

            // when / then
            assertThat(create(testSubject, event(new DwellingRazed(ID))).creator).isEqualTo("lost");
            assertThat(create(testSubject, event(new DwellingBuilt(ID, "angel"))).creator).isEqualTo("family");
        }

        @Test
        void prefersTheCreatorDeclaringTheNameOfTheSubtype() {
            // given
            var testSubject = factoryOf(CreatedByDeclaredName.class);

            // when / then
            assertThat(create(testSubject, event(new DwellingBuilt(ID, "angel"))).creator).isEqualTo("name");
        }

        @Test
        void prefersTheCreatorOfAnyEventMessage() {
            // given
            var testSubject = factoryOf(CreatedByAnyMessage.class);

            // when / then
            assertThat(create(testSubject, event(new DwellingBuilt(ID, "angel"))).creator).isEqualTo("message");
        }

        @Test
        void prefersTheSealedCreatorOverOneWithoutAnEvent() {
            // given
            var testSubject = factoryOf(CreatedWithoutEvent.class);

            // when / then
            assertThat(create(testSubject, event(new DwellingBuilt(ID, "angel"))).creator).isEqualTo("family");
            assertThat(create(testSubject, event(new WeekStarted(ID))).creator).isEqualTo("no event");
        }

        @Test
        void failsForAnEventOfTwoUnrelatedSealedTypes() {
            // given
            var testSubject = factoryOf(CreatedByUnrelatedFamilies.class);

            // when / then
            assertThat(create(testSubject, event(new DwellingBuilt(ID, "angel"))).creator).isEqualTo("dwelling");
            assertThatThrownBy(() -> create(testSubject, event(new CreaturesGrown(ID, 5))))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining("[heroes.CreaturesGrown#0.0.1]")
                    .hasMessageContaining(DwellingEvent.class.getName())
                    .hasMessageContaining(GrowthEvent.class.getName());
        }

        @Test
        void prefersTheMostParametersBetweenTwoUnrelatedSealedTypes() {
            // given
            var testSubject = factoryOf(CreatedByUnrelatedFamiliesOneWithId.class);

            // when / then
            assertThat(create(testSubject, event(new CreaturesGrown(ID, 5))).creator).isEqualTo("dwelling with id");
        }
    }

    @Nested
    class GivenACreatorThatDeclaresItsNames {

        @Test
        void isNotCalledForTheNamesOfTheSubtypes() {
            // given
            var testSubject = factoryOf(CreatedByOneDeclaredName.class);

            // when / then
            assertThat(create(testSubject, event(new DwellingBuilt(ID, "angel"))).creator).isEqualTo("family");
            assertThatThrownBy(() -> create(testSubject, event(new DwellingCaptured(ID, "roland"))))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining("No suitable @EntityCreator found");
        }
    }

    @Nested
    class GivenASealedParameterThatCannotCoverEverySubtype {

        @Test
        void rejectsAnOpenBranchNamingTheCreatorAndTheType() {
            // when / then
            assertThatThrownBy(() -> factoryOf(CreatedByOpenFamily.class))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining(CreatedByOpenFamily.class.getName())
                    .hasMessageContaining(CustomEvent.class.getName())
                    .hasMessageContaining("neither sealed nor final");
        }

        @Test
        void rejectsTwoSubtypesWithTheSameName() {
            // when / then
            assertThatThrownBy(() -> factoryOf(CreatedByTwins.class))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining(CreatedByTwins.class.getName())
                    .hasMessageContaining("[heroes.Twin]");
        }

        @Test
        void rejectsATypeArgumentThatMayNarrowTheFamily() {
            // when / then
            assertThatThrownBy(() -> factoryOf(CreatedByTypeArgument.class))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining(CreatedByTypeArgument.class.getName())
                    .hasMessageContaining("type argument");
        }
    }

    @SafeVarargs
    private static <E> AnnotationBasedEventSourcedEntityFactory<E, String> factoryOf(Class<E> entityType,
                                                                                     Class<? extends E>... subTypes) {
        return new AnnotationBasedEventSourcedEntityFactory<>(
                entityType,
                String.class,
                Set.of(subTypes),
                ClasspathParameterResolverFactory.forClass(entityType),
                TYPE_RESOLVER,
                new DelegatingEventConverter(new JacksonConverter())
        );
    }

    private static <E> E create(AnnotationBasedEventSourcedEntityFactory<E, String> factory, EventMessage event) {
        return factory.create(ID, event, StubProcessingContext.forMessage(event));
    }

    private static EventMessage event(Object payload) {
        return asEventMessage(new GenericMessage(TYPE_RESOLVER.resolveOrThrow(payload.getClass()), payload));
    }

    private static EventMessage json(Class<?> eventType, Map<String, Object> payload) {
        return asEventMessage(new GenericMessage(TYPE_RESOLVER.resolveOrThrow(eventType), payload));
    }

    sealed interface DwellingEvent permits DwellingBuilt, CreaturesGrown, DwellingLost {

    }

    @Event(namespace = "heroes")
    record DwellingBuilt(@EventTag String dwellingId, String creatureId) implements DwellingEvent {

    }

    @Event(namespace = "heroes")
    record CreaturesGrown(@EventTag String dwellingId, int amount) implements DwellingEvent, GrowthEvent {

    }

    sealed interface GrowthEvent permits CreaturesGrown {

    }

    sealed interface DwellingLost extends DwellingEvent permits DwellingCaptured, DwellingRazed {

    }

    @Event(namespace = "heroes")
    record DwellingCaptured(@EventTag String dwellingId, String heroId) implements DwellingLost {

    }

    @Event(namespace = "heroes")
    record DwellingRazed(@EventTag String dwellingId) implements DwellingLost {

    }

    @Event(namespace = "heroes")
    record WeekStarted(String calendarId) {

    }

    @EventSourcedEntity(tagKey = "dwellingId")
    sealed interface Dwelling permits NeutralDwelling, OwnedDwelling {

        @Nullable
        @EntityCreator
        static Dwelling create(DwellingEvent firstEvent) {
            return switch (firstEvent) {
                case DwellingBuilt built -> new NeutralDwelling(built.creatureId(), 0);
                case DwellingCaptured captured -> new OwnedDwelling(captured.heroId(), 0);
                case DwellingRazed razed -> null;
                case CreaturesGrown grown -> null;
            };
        }
    }

    record NeutralDwelling(String creatureId, int creatures) implements Dwelling {

        @EventSourcingHandler
        NeutralDwelling on(CreaturesGrown event) {
            return new NeutralDwelling(creatureId, creatures + event.amount());
        }
    }

    record OwnedDwelling(String heroId, int creatures) implements Dwelling {

        @EventSourcingHandler
        OwnedDwelling on(CreaturesGrown event) {
            return new OwnedDwelling(heroId, creatures + event.amount());
        }
    }

    // The sealed creators below take the most parameters, so the number of parameters alone would pick them.

    static class CreatedByRecordOrFamily {

        private final String creator;

        @EntityCreator
        CreatedByRecordOrFamily(DwellingBuilt event) {
            this.creator = "record";
        }

        @EntityCreator
        CreatedByRecordOrFamily(DwellingEvent event, @InjectEntityId String id) {
            this.creator = "family";
        }
    }

    static class CreatedByNestedFamily {

        private final String creator;

        @EntityCreator
        CreatedByNestedFamily(DwellingLost event) {
            this.creator = "lost";
        }

        @EntityCreator
        CreatedByNestedFamily(DwellingEvent event, @InjectEntityId String id) {
            this.creator = "family";
        }
    }

    static class CreatedByDeclaredName {

        private final String creator;

        @EntityCreator(payloadQualifiedNames = "heroes.DwellingBuilt")
        CreatedByDeclaredName(Object event) {
            this.creator = "name";
        }

        @EntityCreator
        CreatedByDeclaredName(DwellingEvent event, @InjectEntityId String id) {
            this.creator = "family";
        }
    }

    static class CreatedByAnyMessage {

        private final String creator;

        @EntityCreator
        CreatedByAnyMessage(EventMessage event) {
            this.creator = "message";
        }

        @EntityCreator
        CreatedByAnyMessage(DwellingEvent event, @InjectEntityId String id) {
            this.creator = "family";
        }
    }

    static class CreatedWithoutEvent {

        private final String creator;

        @EntityCreator
        CreatedWithoutEvent() {
            this.creator = "no event";
        }

        @EntityCreator
        CreatedWithoutEvent(DwellingEvent event) {
            this.creator = "family";
        }
    }

    static class CreatedByUnrelatedFamilies {

        private final String creator;

        @EntityCreator
        CreatedByUnrelatedFamilies(DwellingEvent event) {
            this.creator = "dwelling";
        }

        @EntityCreator
        CreatedByUnrelatedFamilies(GrowthEvent event) {
            this.creator = "growth";
        }
    }

    static class CreatedByUnrelatedFamiliesOneWithId {

        private final String creator;

        @EntityCreator
        CreatedByUnrelatedFamiliesOneWithId(DwellingEvent event, @InjectEntityId String id) {
            this.creator = "dwelling with id";
        }

        @EntityCreator
        CreatedByUnrelatedFamiliesOneWithId(GrowthEvent event) {
            this.creator = "growth";
        }
    }

    static class CreatedByOneDeclaredName {

        private final String creator;

        @EntityCreator(payloadQualifiedNames = "heroes.DwellingBuilt")
        CreatedByOneDeclaredName(DwellingEvent event) {
            this.creator = "family";
        }
    }

    sealed interface OpenEvent permits KnownEvent, CustomEvent {

    }

    record KnownEvent() implements OpenEvent {

    }

    non-sealed interface CustomEvent extends OpenEvent {

    }

    static class CreatedByOpenFamily {

        @EntityCreator
        CreatedByOpenFamily(OpenEvent event) {
            // Unimportant
        }
    }

    sealed interface TwinEvent permits FirstTwin, SecondTwin {

    }

    @Event(namespace = "heroes", name = "Twin")
    record FirstTwin() implements TwinEvent {

    }

    @Event(namespace = "heroes", name = "Twin")
    record SecondTwin() implements TwinEvent {

    }

    static class CreatedByTwins {

        @EntityCreator
        CreatedByTwins(TwinEvent event) {
            // Unimportant
        }
    }

    sealed interface ValueEvent<T> permits TextEvent, NumberEvent {

    }

    record TextEvent(String value) implements ValueEvent<String> {

    }

    record NumberEvent(int value) implements ValueEvent<Integer> {

    }

    static class CreatedByTypeArgument {

        @EntityCreator
        CreatedByTypeArgument(ValueEvent<String> event) {
            // Unimportant
        }
    }
}
