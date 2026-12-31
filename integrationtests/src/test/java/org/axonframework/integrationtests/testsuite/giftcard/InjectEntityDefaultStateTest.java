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

package org.axonframework.integrationtests.testsuite.giftcard;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.eventsourcing.EventSourcedEntityFactory;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.Snapshotting;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.eventsourcing.annotation.reflection.ForcedEntityCreator;
import org.axonframework.eventsourcing.annotation.reflection.InjectEntityId;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.snapshot.inmemory.InMemorySnapshotStore;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.Tag;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.messaging.queryhandling.configuration.QueryHandlingModule;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.axonframework.messaging.tracing.LoggingSpanFactory;
import org.axonframework.messaging.tracing.SpanFactory;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.annotation.DefaultState;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.modelling.configuration.StateBasedEntityModule;
import org.axonframework.modelling.repository.EntityNotFoundException;
import org.axonframework.modelling.repository.ManagedEntity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Validates which default state handlers receive for an entity without events, depending on
 * {@link InjectEntity#defaultState()} and the {@link DefaultState} component, wired through the
 * {@link EventSourcingConfigurer}. What happens without either is validated by {@link MissingInjectedEntityTest}.
 *
 * @author Mateusz Nowak
 */
class InjectEntityDefaultStateTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String CARD_TAG = "defaultStateCard";

    private final List<String> handled = new CopyOnWriteArrayList<>();
    private AxonConfiguration configuration;

    @AfterEach
    void tearDown() {
        if (configuration != null) {
            configuration.shutdown();
        }
    }

    private static EventSourcingConfigurer withDefault(@Nullable DefaultState defaultState) {
        EventSourcingConfigurer configurer = EventSourcingConfigurer.create();
        return defaultState == null
                ? configurer
                : configurer.componentRegistry(cr -> cr.registerComponent(DefaultState.class, c -> defaultState));
    }

    private void start(EventSourcingConfigurer configurer) {
        configuration = configurer
                .componentRegistry(cr -> cr.registerComponent(SnapshotStore.class, c -> new InMemorySnapshotStore()))
                .registerCommandHandlingModule(
                        CommandHandlingModule.named("default-state-commands")
                                             .commandHandlers()
                                             .autodetectedCommandHandlingComponent(c -> new Commands())
                )
                .registerQueryHandlingModule(
                        QueryHandlingModule.named("default-state-queries")
                                           .queryHandlers()
                                           .autodetectedQueryHandlingComponent(c -> new Queries())
                )
                .messaging(m -> m.eventProcessing(ep -> ep.subscribing(subscribing -> subscribing.processor(
                        "default-state-events",
                        phase -> phase.eventHandlingComponents(c -> c.autodetected("events", cfg -> new Events()))
                                      .notCustomized()
                ))))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, Card.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, ImmutableCard.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, SnapshottingCard.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, StaticallyCreatedCard.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, EventCreatedCard.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, ForcedCard.class))
                .registerEntity(EventSourcedEntityModule
                                        .declarative(String.class, DeclaredCard.class)
                                        .messagingModel((c, builder) -> builder.build())
                                        .entityFactory(EventSourcedEntityFactory.fromIdentifier(DeclaredCard::new))
                                        .criteriaResolver((id, ctx) -> EventCriteria.havingTags(Tag.of(CARD_TAG, id)))
                                        .build())
                .registerEntity(StateBasedEntityModule
                                        .declarative(String.class, StoredCard.class)
                                        .loader(c -> (id, ctx) -> CompletableFuture.completedFuture(null))
                                        .persister(c -> (id, card, ctx) -> CompletableFuture.completedFuture(null))
                                        .build())
                .registerEntity(StateBasedEntityModule
                                        .declarative(String.class, DerivedCard.class)
                                        .loader(c -> (id, ctx) -> c.getComponent(StateManager.class)
                                                                   .loadEntity(Card.class, id, ctx)
                                                                   .thenApply(card -> card == null
                                                                           ? null
                                                                           : new DerivedCard(card)))
                                        .persister(c -> (id, card, ctx) -> CompletableFuture.completedFuture(null))
                                        .build())
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, PolymorphicCard.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, TwoCreatorsCard.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, CreatedAndHandledCard.class))
                .start();
    }

    private CompletableFuture<String> send(Object command) {
        return configuration.getComponent(CommandGateway.class).send(command, String.class);
    }

    private static void assertEntityNotFound(CompletableFuture<?> result) {
        assertThat(result).failsWithin(TIMEOUT)
                          .withThrowableOfType(ExecutionException.class)
                          .withRootCauseInstanceOf(EntityNotFoundException.class);
    }

    @Nested
    class OnTheParameter {

        static Stream<Object> commandsAskingForTheDefaultState() {
            return Stream.of(new EnabledMutable("card-1"),
                             new EnabledImmutable("card-1"),
                             new EnabledStaticCreator("card-1"),
                             new EnabledDeclared("card-1"),
                             new EnabledForced("card-1"),
                             new EnabledNullable("card-1"),
                             new EnabledOptional("card-1"),
                             new EnabledManaged("card-1"));
        }

        @ParameterizedTest
        @MethodSource("commandsAskingForTheDefaultState")
        void enabledInjectsTheDefaultState(Object command) {
            // given
            start(withDefault(null));

            // when
            var result = send(command);

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0]");
        }

        @ParameterizedTest
        @MethodSource("commandsAskingForTheDefaultState")
        void enabledWinsOverADisabledApplicationWideDefault(Object command) {
            // given
            start(withDefault(DefaultState.DISABLED));

            // when
            var result = send(command);

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0]");
        }

        @Test
        void enabledInjectsTheSourcedStateOnceTheEntityHasEvents() {
            // given
            start(withDefault(null));
            assertThat(configuration.getComponent(EventGateway.class).publish(null, new Redeemed("card-1", 5)))
                    .succeedsWithin(TIMEOUT);

            // when
            var result = send(new EnabledMutable("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [5]");
        }

        @Test
        void enabledFailsWhenTheEntityNeedsItsFirstEvent() {
            // given
            start(withDefault(null));

            // when
            var result = send(new EnabledEventCreated("card-1"));

            // then
            assertEntityNotFound(result);
        }

        @Test
        void enabledFailsWhenTheRepositoryOfAStateBasedEntityFindsNothing() {
            // given
            start(withDefault(null));

            // when
            var result = send(new EnabledStateBased("card-1"));

            // then
            assertEntityNotFound(result);
        }

        @Test
        void enabledDoesNotReachTheEntitiesAStateBasedEntityIsLoadedFrom() {
            // given
            start(withDefault(null));

            // when
            var result = send(new EnabledDerived("card-1"));

            // then
            assertEntityNotFound(result);
        }

        @Test
        void enabledFailsWhenTheDefaultStateIsOfAnotherSubtype() {
            // given
            start(withDefault(null));

            // when
            var defaultSubtype = send(new EnabledOpen("card-1"));
            var otherSubtype = send(new EnabledClosed("card-1"));

            // then
            assertThat(defaultSubtype).succeedsWithin(TIMEOUT).isEqualTo("open");
            assertEntityNotFound(otherSubtype);
        }

        @Test
        void disabledDoesNotUndoAForcedEntity() {
            // given
            start(withDefault(null));

            // when
            var result = send(new DisabledForced("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0]");
        }

        @Test
        void disabledWinsOverAnEnabledApplicationWideDefault() {
            // given
            start(withDefault(DefaultState.ENABLED));

            // when
            var result = send(new Disabled("card-1"));

            // then
            assertEntityNotFound(result);
        }
    }

    @Nested
    class ApplicationWide {

        @Test
        void disabledFailsForAMissingEntity() {
            // given
            start(withDefault(DefaultState.DISABLED));

            // when
            var result = send(new Plain("card-1"));

            // then
            assertEntityNotFound(result);
        }

        @Test
        void enabledInjectsTheDefaultStateInCommandHandlers() {
            // given
            start(withDefault(DefaultState.ENABLED));

            // when
            var result = send(new Plain("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0]");
        }

        @Test
        void enabledInjectsTheDefaultStateInQueryHandlers() {
            // given
            start(withDefault(DefaultState.ENABLED));

            // when
            var result = configuration.getComponent(QueryGateway.class)
                                      .query(new FindCard("card-1"), String.class, null);

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0]");
        }

        @Test
        void enabledInjectsTheDefaultStateInEventHandlers() {
            // given
            start(withDefault(DefaultState.ENABLED));

            // when
            var result = configuration.getComponent(EventGateway.class).publish(null, new Noticed("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT);
            assertThat(handled).containsExactly("card-1 [0]");
        }

        static Stream<Object> commandsThatExpressAMissingEntity() {
            return Stream.of(new PlainNullable("card-1"), new PlainOptional("card-1"), new PlainManaged("card-1"));
        }

        @ParameterizedTest
        @MethodSource("commandsThatExpressAMissingEntity")
        void enabledLeavesParametersThatExpressAMissingEntityAlone(Object command) {
            // given
            start(withDefault(DefaultState.ENABLED));

            // when
            var result = send(command);

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("missing");
        }

        @Test
        void enabledDoesNotReachInstanceCommandHandlersInsideTheEntity() {
            // given
            start(withDefault(DefaultState.ENABLED));

            // when
            var result = send(new HandledInsideTheEntity("card-1"));

            // then
            assertEntityNotFound(result);
        }

        @Test
        void enabledReachesParametersOfStaticCommandHandlersInsideTheEntity() {
            // given
            start(withDefault(DefaultState.ENABLED));

            // when
            var result = send(new HandledStaticallyInsideTheEntity("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0]");
        }

        @Test
        void inheritIsRejectedAtStartup() {
            assertThatThrownBy(() -> start(withDefault(DefaultState.INHERIT)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .hasStackTraceContaining("INHERIT");
        }
    }

    @Nested
    class SeveralLoadsOfTheSameEntity {

        @Test
        void onlyTheParameterOfTheMatchingSubtypeSeesTheDefaultStateWhateverTheOrder() {
            // given
            start(withDefault(null));

            // when
            var matchingFirst = send(new EnabledOpenThenClosed("card-1"));
            var matchingLast = send(new EnabledClosedThenOpen("card-1"));

            // then
            assertThat(matchingFirst).succeedsWithin(TIMEOUT).isEqualTo("open + missing");
            assertThat(matchingLast).succeedsWithin(TIMEOUT).isEqualTo("missing + open");
        }

        @Test
        void onlyTheParameterAskingForItSeesTheDefaultStateWhateverTheOrder() {
            // given
            start(withDefault(null));

            // when
            var enabledFirst = send(new EnabledThenNullable("card-1"));
            var enabledLast = send(new NullableThenEnabled("card-1"));

            // then
            assertThat(enabledFirst).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0] + missing");
            assertThat(enabledLast).succeedsWithin(TIMEOUT).isEqualTo("missing + card-1 [0]");
        }

        @Test
        void parametersAskingForTheDefaultStateShareOneEvolvingInstance() {
            // given
            start(withDefault(null));

            // when
            var result = send(new RedeemEnabledTwice("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("one instance: card-1 [3]");
        }

        @Test
        void aPlainParameterStillFailsNextToOneAskingForTheDefaultState() {
            // given
            start(withDefault(null));

            // when
            var result = send(new EnabledThenPlain("card-1"));

            // then
            assertEntityNotFound(result);
        }

        @Test
        void tracingKeepsTheDefaultStateToTheParameterAskingForIt() {
            // given
            start(withDefault(null).componentRegistry(
                    cr -> cr.registerComponent(SpanFactory.class, c -> LoggingSpanFactory.INSTANCE)
            ));

            // when
            var result = send(new EnabledThenNullable("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0] + missing");
        }

        @Test
        void aSubscribingEventHandlerInTheSameUnitOfWorkSeesTheEntityOnlyOnceItHasAnEvent() {
            // given
            start(withDefault(null));

            // when
            var result = send(new NoticeRedeemNotice("card-1"));

            // then the events are handled when the unit of work prepares its commit, after all of them were appended
            assertThat(result).succeedsWithin(TIMEOUT);
            assertThat(send(new NoticeOnly("card-2"))).succeedsWithin(TIMEOUT);
            assertThat(handled).containsExactly("card-1 [3]", "card-1 [3]", "missing");
        }

        @Test
        void anEventHandlerLoadingTheEntityItselfInTheSameUnitOfWorkDoesNotSeeTheDefaultState() {
            // given
            start(withDefault(null));

            // when
            var result = send(new NoticeForStateManager("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT);
            assertThat(handled).containsExactly("missing");
        }

        @Test
        void aForcedEntityIsSharedWithTheParameterAskingForTheDefaultState() {
            // given
            start(withDefault(null));

            // when
            var enabledFirst = send(new EnabledThenForced("card-1"));
            var enabledLast = send(new ForcedThenEnabled("card-2"));

            // then
            assertThat(enabledFirst).succeedsWithin(TIMEOUT).isEqualTo("one instance: card-1 [3]");
            assertThat(enabledLast).succeedsWithin(TIMEOUT).isEqualTo("one instance: card-2 [3]");
        }

        @Test
        void aForcedEntityStaysVisibleToALoadThatDoesNotCreateIt() {
            // given
            start(withDefault(null));

            // when
            var withoutTheOption = send(new ForcedThenLoad("card-1"));
            var enabled = send(new EnabledForcedThenLoad("card-2"));

            // then
            assertThat(withoutTheOption).succeedsWithin(TIMEOUT).isEqualTo("card-1 [0]");
            assertThat(enabled).succeedsWithin(TIMEOUT).isEqualTo("card-2 [0]");
        }

        @ParameterizedTest
        @MethodSource("commandsChangingAMissingEntityNextToItsDefaultState")
        void aStateChangeReceivesTheMissingStateItsManagedEntityShows(Object command) {
            // given
            start(withDefault(null));

            // when
            var result = send(command);

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("missing, then closed");
        }

        static Stream<Object> commandsChangingAMissingEntityNextToItsDefaultState() {
            return Stream.of(new CloseEnabledNextToOpen("card-1"), new ClosePlainNextToOpen("card-1"));
        }

        @Test
        void aStateChangeThatKeepsTheEntityMissingKeepsTheDefaultState() {
            // given
            start(withDefault(null));

            // when
            var result = send(new KeepMissingNextToEnabled("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("missing + card-1 [0]");
        }
    }

    @Nested
    class AppendingAnEvent {

        @Test
        void leadsToTheSourcedStateWhenTheEventSourcingHandlerMakesTheStateChange() {
            // given
            start(withDefault(null));

            // when
            var sameMessage = send(new RedeemCreatedAndHandled("card-1"));

            // then sourcing calls the creator of the first event, and the event sourcing handler after it
            assertThat(sameMessage).succeedsWithin(TIMEOUT).isEqualTo("redeemed 3");
            assertThat(send(new FindCreatedAndHandled("card-1"))).succeedsWithin(TIMEOUT).isEqualTo("redeemed 3");
        }

        @Test
        void evolvesTheInjectedMutableDefaultState() {
            // given
            start(withDefault(null));

            // when
            var result = send(new RedeemMutable("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [3]");
        }

        @Test
        void evolvesTheImmutableDefaultStateSeenThroughAManagedEntity() {
            // given
            start(withDefault(null));

            // when
            var result = send(new RedeemManagedImmutable("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [3, 4]");
        }

        @Test
        void evolvesTheDefaultStateOfASnapshottingEntity() {
            // given
            start(withDefault(null));

            // when
            var result = send(new RedeemSnapshotting("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [3]");
        }

        @Test
        void evolvesTheDefaultStateAlsoWhenThatEventHasItsOwnCreator() {
            // given
            start(withDefault(null));

            // when
            var sameMessage = send(new RedeemTwoCreators("card-1"));

            // then the event is applied to the default state, while sourcing starts from the creator of that event
            assertThat(sameMessage).succeedsWithin(TIMEOUT).isEqualTo("created without an event");
            assertThat(send(new FindTwoCreators("card-1"))).succeedsWithin(TIMEOUT).isEqualTo("created from an event");
        }

        @Test
        void usesTheCreatorOfThatEventWithoutTheDefaultState() {
            // given
            start(withDefault(null));

            // when
            var result = send(new RedeemTwoCreatorsWithoutDefault("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("missing, then created from an event");
        }

        @Test
        void usesTheCreatorOfThatEventWhenTheDefaultStateIsOfAnotherSubtype() {
            // given
            start(withDefault(null));

            // when
            var result = send(new RedeemEnabledClosed("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("missing, then closed");
        }

        @Test
        void isWhatTheNextMessageSourcesTheEntityFrom() {
            // given
            start(withDefault(null));
            assertThat(send(new RedeemMutable("card-1"))).succeedsWithin(TIMEOUT);

            // when
            var result = send(new RedeemMutable("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card-1 [6]");
        }
    }

    private static String describe(@Nullable Object card) {
        return card == null ? "missing" : card.toString();
    }

    private static String describeShared(Object first, Object second) {
        return (first == second ? "one instance: " : "two instances: ") + describe(first);
    }

    record Plain(@TargetEntityId String cardId) {

    }

    record PlainNullable(@TargetEntityId String cardId) {

    }

    record PlainOptional(@TargetEntityId String cardId) {

    }

    record PlainManaged(@TargetEntityId String cardId) {

    }

    record Disabled(@TargetEntityId String cardId) {

    }

    record HandledInsideTheEntity(@TargetEntityId String cardId) {

    }

    record HandledStaticallyInsideTheEntity(@TargetEntityId String cardId) {

    }

    record EnabledMutable(@TargetEntityId String cardId) {

    }

    record EnabledImmutable(@TargetEntityId String cardId) {

    }

    record EnabledStaticCreator(@TargetEntityId String cardId) {

    }

    record EnabledDeclared(@TargetEntityId String cardId) {

    }

    record DisabledForced(@TargetEntityId String cardId) {

    }

    record EnabledForced(@TargetEntityId String cardId) {

    }

    record EnabledNullable(@TargetEntityId String cardId) {

    }

    record EnabledOptional(@TargetEntityId String cardId) {

    }

    record EnabledManaged(@TargetEntityId String cardId) {

    }

    record EnabledEventCreated(@TargetEntityId String cardId) {

    }

    record EnabledStateBased(@TargetEntityId String cardId) {

    }

    record EnabledDerived(@TargetEntityId String cardId) {

    }

    record EnabledOpen(@TargetEntityId String cardId) {

    }

    record EnabledClosed(@TargetEntityId String cardId) {

    }

    record EnabledOpenThenClosed(@TargetEntityId String cardId) {

    }

    record EnabledClosedThenOpen(@TargetEntityId String cardId) {

    }

    record RedeemEnabledClosed(@TargetEntityId String cardId) {

    }

    record NoticeForStateManager(@TargetEntityId String cardId) {

    }

    record NoticedForStateManager(@TargetEntityId String cardId) {

    }

    record RedeemTwoCreators(@TargetEntityId String cardId) {

    }

    record RedeemTwoCreatorsWithoutDefault(@TargetEntityId String cardId) {

    }

    record FindTwoCreators(@TargetEntityId String cardId) {

    }

    record EnabledThenNullable(@TargetEntityId String cardId) {

    }

    record NullableThenEnabled(@TargetEntityId String cardId) {

    }

    record RedeemEnabledTwice(@TargetEntityId String cardId) {

    }

    record EnabledThenPlain(@TargetEntityId String cardId) {

    }

    record EnabledThenForced(@TargetEntityId String cardId) {

    }

    record ForcedThenEnabled(@TargetEntityId String cardId) {

    }

    record ForcedThenLoad(@TargetEntityId String cardId) {

    }

    record EnabledForcedThenLoad(@TargetEntityId String cardId) {

    }

    record CloseEnabledNextToOpen(@TargetEntityId String cardId) {

    }

    record ClosePlainNextToOpen(@TargetEntityId String cardId) {

    }

    record KeepMissingNextToEnabled(@TargetEntityId String cardId) {

    }

    record RedeemCreatedAndHandled(@TargetEntityId String cardId) {

    }

    record FindCreatedAndHandled(@TargetEntityId String cardId) {

    }

    record NoticeRedeemNotice(@TargetEntityId String cardId) {

    }

    record NoticeOnly(@TargetEntityId String cardId) {

    }

    record RedeemMutable(@TargetEntityId String cardId) {

    }

    record RedeemManagedImmutable(@TargetEntityId String cardId) {

    }

    record RedeemSnapshotting(@TargetEntityId String cardId) {

    }

    record FindCard(@TargetEntityId String cardId) {

    }

    record NoticedIfPresent(@TargetEntityId String cardId) {

    }

    record Redeemed(@EventTag(key = CARD_TAG) @TargetEntityId String cardId, int amount) {

    }

    record Noticed(@TargetEntityId String cardId) {

    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    static class Card {

        private final String cardId;
        private int redeemed;

        @EntityCreator
        Card(@InjectEntityId String cardId) {
            this.cardId = cardId;
        }

        @CommandHandler
        static String handle(HandledStaticallyInsideTheEntity command, @InjectEntity Card card) {
            return describe(card);
        }

        @CommandHandler
        String handle(HandledInsideTheEntity command) {
            return toString();
        }

        @EventSourcingHandler
        void on(Redeemed event) {
            redeemed += event.amount();
        }

        @Override
        public String toString() {
            return cardId + " [" + redeemed + "]";
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    record ImmutableCard(String cardId, List<Integer> redeemed) {

        @EntityCreator
        ImmutableCard(@InjectEntityId String cardId) {
            this(cardId, List.of());
        }

        @EventSourcingHandler
        ImmutableCard on(Redeemed event) {
            return new ImmutableCard(cardId, Stream.concat(redeemed.stream(), Stream.of(event.amount())).toList());
        }

        @Override
        public String toString() {
            return cardId + " " + (redeemed.isEmpty() ? "[0]" : redeemed);
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    @Snapshotting(afterEvents = 1)
    static class SnapshottingCard {

        private final String cardId;
        private int redeemed;

        @EntityCreator
        SnapshottingCard(@InjectEntityId String cardId) {
            this.cardId = cardId;
        }

        @EventSourcingHandler
        void on(Redeemed event) {
            redeemed += event.amount();
        }

        @Override
        public String toString() {
            return cardId + " [" + redeemed + "]";
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    record StaticallyCreatedCard(String cardId) {

        @EntityCreator
        static StaticallyCreatedCard create(@InjectEntityId String cardId) {
            return new StaticallyCreatedCard(cardId);
        }

        @Override
        public String toString() {
            return cardId + " [0]";
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    record EventCreatedCard(String cardId) {

        @EntityCreator
        EventCreatedCard(Redeemed event) {
            this(event.cardId());
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    static class ForcedCard {

        private final String cardId;
        private int redeemed;

        @ForcedEntityCreator
        ForcedCard(@InjectEntityId String cardId) {
            this.cardId = cardId;
        }

        @EventSourcingHandler
        void on(Redeemed event) {
            redeemed += event.amount();
        }

        @Override
        public String toString() {
            return cardId + " [" + redeemed + "]";
        }
    }

    record DeclaredCard(String cardId) {

        @Override
        public String toString() {
            return cardId + " [0]";
        }
    }

    record StoredCard(String cardId) {

    }

    record DerivedCard(Card card) {

    }

    @EventSourcedEntity(tagKey = CARD_TAG, concreteTypes = {OpenCard.class, ClosedCard.class})
    interface PolymorphicCard {

        @EntityCreator
        static PolymorphicCard create() {
            return new OpenCard();
        }

        @EntityCreator
        static PolymorphicCard create(Redeemed event) {
            return new ClosedCard();
        }
    }

    record OpenCard() implements PolymorphicCard {

    }

    record ClosedCard() implements PolymorphicCard {

    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    record TwoCreatorsCard(String origin) {

        @EntityCreator
        TwoCreatorsCard() {
            this("created without an event");
        }

        @EntityCreator
        TwoCreatorsCard(Redeemed event) {
            this("created from an event");
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    record CreatedAndHandledCard(int redeemed) {

        @EntityCreator
        CreatedAndHandledCard() {
            this(0);
        }

        @EntityCreator
        CreatedAndHandledCard(Redeemed event) {
            this(0);
        }

        @EventSourcingHandler
        CreatedAndHandledCard on(Redeemed event) {
            return new CreatedAndHandledCard(redeemed + event.amount());
        }
    }

    static class Commands {

        @CommandHandler
        String handle(Plain command, @InjectEntity Card card) {
            return describe(card);
        }

        @CommandHandler
        String handle(PlainNullable command, @InjectEntity @Nullable Card card) {
            return describe(card);
        }

        @CommandHandler
        String handle(PlainOptional command, @InjectEntity Optional<Card> card) {
            return describe(card.orElse(null));
        }

        @CommandHandler
        String handle(PlainManaged command, @InjectEntity ManagedEntity<String, Card> card) {
            return describe(card.entity());
        }

        @CommandHandler
        String handle(Disabled command, @InjectEntity(defaultState = DefaultState.DISABLED) Card card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledMutable command, @InjectEntity(defaultState = DefaultState.ENABLED) Card card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledImmutable command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ImmutableCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledStaticCreator command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) StaticallyCreatedCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledDeclared command, @InjectEntity(defaultState = DefaultState.ENABLED) DeclaredCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(DisabledForced command, @InjectEntity(defaultState = DefaultState.DISABLED) ForcedCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledForced command, @InjectEntity(defaultState = DefaultState.ENABLED) ForcedCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledNullable command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) @Nullable Card card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledOptional command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Optional<Card> card) {
            return describe(card.orElse(null));
        }

        @CommandHandler
        String handle(EnabledManaged command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ManagedEntity<String, Card> card) {
            return describe(card.entity());
        }

        @CommandHandler
        String handle(EnabledEventCreated command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) EventCreatedCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledStateBased command, @InjectEntity(defaultState = DefaultState.ENABLED) StoredCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledDerived command, @InjectEntity(defaultState = DefaultState.ENABLED) DerivedCard card) {
            return describe(card);
        }

        @CommandHandler
        String handle(EnabledOpen command, @InjectEntity(defaultState = DefaultState.ENABLED) OpenCard card) {
            return "open";
        }

        @CommandHandler
        String handle(EnabledClosed command, @InjectEntity(defaultState = DefaultState.ENABLED) ClosedCard card) {
            return "closed";
        }

        @CommandHandler
        String handle(EnabledOpenThenClosed command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) OpenCard open,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Optional<ClosedCard> closed) {
            return "open + " + (closed.isPresent() ? "closed" : "missing");
        }

        @CommandHandler
        String handle(RedeemEnabledClosed command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ManagedEntity<String, ClosedCard> card,
                      EventAppender appender) {
            String before = card.entity() == null ? "missing" : "closed";
            appender.append(new Redeemed(command.cardId(), 3));
            ClosedCard after = card.entity();
            return before + ", then " + (after == null ? "missing" : "closed");
        }

        @CommandHandler
        String handle(EnabledClosedThenOpen command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ManagedEntity<String, ClosedCard> closed,
                      @InjectEntity(defaultState = DefaultState.ENABLED) OpenCard open) {
            ClosedCard closedCard = closed.entity();
            return (closedCard == null ? "missing" : "closed") + " + open";
        }

        @CommandHandler
        void handle(NoticeForStateManager command,
                    @InjectEntity(defaultState = DefaultState.ENABLED) Card card,
                    EventAppender appender) {
            appender.append(new NoticedForStateManager(command.cardId()));
        }

        @CommandHandler
        String handle(RedeemTwoCreators command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ManagedEntity<String, TwoCreatorsCard> card,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            return card.entity().origin();
        }

        @CommandHandler
        String handle(RedeemTwoCreatorsWithoutDefault command,
                      @InjectEntity ManagedEntity<String, TwoCreatorsCard> card,
                      EventAppender appender) {
            String before = describe(card.entity());
            appender.append(new Redeemed(command.cardId(), 3));
            return before + ", then " + card.entity().origin();
        }

        @CommandHandler
        String handle(RedeemCreatedAndHandled command,
                      @InjectEntity(defaultState = DefaultState.ENABLED)
                      ManagedEntity<String, CreatedAndHandledCard> card,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            return "redeemed " + card.entity().redeemed();
        }

        @CommandHandler
        String handle(FindCreatedAndHandled command, @InjectEntity CreatedAndHandledCard card) {
            return "redeemed " + card.redeemed();
        }

        @CommandHandler
        CompletableFuture<String> handle(ForcedThenLoad command,
                                         @InjectEntity ForcedCard card,
                                         ProcessingContext context) {
            return loadForcedCard(command.cardId(), context);
        }

        @CommandHandler
        CompletableFuture<String> handle(EnabledForcedThenLoad command,
                                         @InjectEntity(defaultState = DefaultState.ENABLED) ForcedCard card,
                                         ProcessingContext context) {
            return loadForcedCard(command.cardId(), context);
        }

        private static CompletableFuture<String> loadForcedCard(String cardId, ProcessingContext context) {
            return context.component(StateManager.class)
                          .repository(ForcedCard.class, String.class)
                          .load(cardId, context)
                          .thenApply(card -> describe(card.entity()));
        }

        @CommandHandler
        String handle(CloseEnabledNextToOpen command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ManagedEntity<String, ClosedCard> closed,
                      @InjectEntity(defaultState = DefaultState.ENABLED) OpenCard open) {
            return close(closed);
        }

        @CommandHandler
        String handle(ClosePlainNextToOpen command,
                      @InjectEntity ManagedEntity<String, ClosedCard> closed,
                      @InjectEntity(defaultState = DefaultState.ENABLED) OpenCard open) {
            return close(closed);
        }

        private static String close(ManagedEntity<String, ClosedCard> card) {
            String before = describe(card.entity());
            ClosedCard closed = card.applyStateChange(current -> current == null ? new ClosedCard() : current);
            return before + ", then " + (closed == card.entity() ? "closed" : "not shared");
        }

        @CommandHandler
        String handle(KeepMissingNextToEnabled command,
                      @InjectEntity ManagedEntity<String, Card> missing,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ManagedEntity<String, Card> enabled) {
            missing.applyStateChange(current -> current);
            return describe(missing.entity()) + " + " + describe(enabled.entity());
        }

        @CommandHandler
        String handle(FindTwoCreators command, @InjectEntity TwoCreatorsCard card) {
            return card.origin();
        }

        @CommandHandler
        String handle(EnabledThenNullable command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Card first,
                      @InjectEntity @Nullable Card second) {
            return describe(first) + " + " + describe(second);
        }

        @CommandHandler
        String handle(NullableThenEnabled command,
                      @InjectEntity @Nullable Card first,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Card second) {
            return describe(first) + " + " + describe(second);
        }

        @CommandHandler
        String handle(RedeemEnabledTwice command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Card first,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Card second,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            return describeShared(first, second);
        }

        @CommandHandler
        String handle(EnabledThenPlain command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Card first,
                      @InjectEntity Card second) {
            return describe(first) + " + " + describe(second);
        }

        @CommandHandler
        String handle(EnabledThenForced command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ForcedCard first,
                      @InjectEntity ForcedCard second,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            return describeShared(first, second);
        }

        @CommandHandler
        String handle(ForcedThenEnabled command,
                      @InjectEntity ForcedCard first,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ForcedCard second,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            return describeShared(first, second);
        }

        @CommandHandler
        void handle(NoticeRedeemNotice command,
                    @InjectEntity(defaultState = DefaultState.ENABLED) Card card,
                    EventAppender appender) {
            appender.append(new NoticedIfPresent(command.cardId()));
            appender.append(new Redeemed(command.cardId(), 3));
            appender.append(new NoticedIfPresent(command.cardId()));
        }

        @CommandHandler
        void handle(NoticeOnly command,
                    @InjectEntity(defaultState = DefaultState.ENABLED) Card card,
                    EventAppender appender) {
            appender.append(new NoticedIfPresent(command.cardId()));
        }

        @CommandHandler
        String handle(RedeemMutable command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) Card card,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            return describe(card);
        }

        @CommandHandler
        String handle(RedeemManagedImmutable command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) ManagedEntity<String, ImmutableCard> card,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            appender.append(new Redeemed(command.cardId(), 4));
            return describe(card.entity());
        }

        @CommandHandler
        String handle(RedeemSnapshotting command,
                      @InjectEntity(defaultState = DefaultState.ENABLED) SnapshottingCard card,
                      EventAppender appender) {
            appender.append(new Redeemed(command.cardId(), 3));
            return describe(card);
        }
    }

    static class Queries {

        @QueryHandler
        String handle(FindCard query, @InjectEntity Card card) {
            return describe(card);
        }
    }

    class Events {

        @EventHandler
        void on(Noticed event, @InjectEntity Card card) {
            handled.add(describe(card));
        }

        @EventHandler
        CompletableFuture<Void> on(NoticedForStateManager event, ProcessingContext context) {
            return context.component(StateManager.class)
                          .loadEntity(Card.class, event.cardId(), context)
                          .thenAccept(card -> handled.add(describe(card)));
        }

        @EventHandler
        void on(NoticedIfPresent event, @InjectEntity @Nullable Card card) {
            handled.add(describe(card));
        }
    }
}
