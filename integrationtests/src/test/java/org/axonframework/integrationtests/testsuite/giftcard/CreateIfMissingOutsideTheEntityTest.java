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
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.messaging.queryhandling.configuration.QueryHandlingModule;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.annotation.CreateIfMissing;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.modelling.repository.EntityNotFoundException;
import org.axonframework.modelling.repository.ManagedEntity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Validates {@link CreateIfMissing} on a command handler outside the entity, wired through the
 * {@link EventSourcingConfigurer}: the entities the handler injects with {@link InjectEntity} are constructed when they
 * have no events, while other loads keep seeing them as missing, also in the same unit of work until an event is
 * applied to the entity.
 *
 * @author Mateusz Nowak
 */
class CreateIfMissingOutsideTheEntityTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final String DWELLING_TAG = "outsideCreateIfMissingDwelling";
    private static final String CARD_TAG = "outsideCreateIfMissingCard";
    private static final String NOTICE_TAG = "outsideCreateIfMissingNotice";

    private final List<String> seenByEventHandler = new CopyOnWriteArrayList<>();
    private AxonConfiguration configuration;

    @BeforeEach
    void setUp() {
        configuration = EventSourcingConfigurer
                .create()
                .registerCommandHandlingModule(
                        CommandHandlingModule.named("outside-create-if-missing-commands")
                                             .commandHandlers()
                                             .autodetectedCommandHandlingComponent(c -> new Commands())
                )
                .registerQueryHandlingModule(
                        QueryHandlingModule.named("outside-create-if-missing-queries")
                                           .queryHandlers()
                                           .autodetectedQueryHandlingComponent(c -> new Queries())
                )
                .messaging(m -> m.eventProcessing(ep -> ep.subscribing(subscribing -> subscribing.processor(
                        "outside-create-if-missing-events",
                        phase -> phase.eventHandlingComponents(
                                components -> components.autodetected("observer", c -> new Events())
                        ).notCustomized()
                ))))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, Dwelling.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, Card.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, Wallet.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, PayloadOnlyCard.class))
                .start();
    }

    @AfterEach
    void tearDown() {
        configuration.shutdown();
    }

    private CompletableFuture<Object> send(Object command) {
        return configuration.getComponent(CommandGateway.class).send(command, Object.class);
    }

    private static Object join(CompletableFuture<?> future) {
        return future.orTimeout(2, TimeUnit.SECONDS).join();
    }

    @Nested
    class MarkedHandler {

        @Test
        void createsTheInjectedEntityWhenItHasNoEvents() {
            // when
            var first = send(new BuildDwelling("dwelling-1"));
            var second = send(new BuildDwelling("dwelling-1"));

            // then
            assertThat(first).succeedsWithin(TIMEOUT).isEqualTo("built");
            // the second command sources the dwelling the first one built
            assertThat(second).succeedsWithin(TIMEOUT).isEqualTo("already built");
        }

        @Test
        void unmarkedHandlerStillFailsWhenTheInjectedEntityHasNoEvents() {
            assertThat(send(new BuildDwellingUnmarked("dwelling-1"))).failsWithin(TIMEOUT)
                                                                    .withThrowableOfType(ExecutionException.class)
                                                                    .withRootCauseInstanceOf(
                                                                            EntityNotFoundException.class
                                                                    );
        }

        @Test
        void createsEveryInjectedEntity() {
            assertThat(send(new Transfer("card-1", "card-2")))
                    .succeedsWithin(TIMEOUT)
                    .isEqualTo("from=Card(balance=0), to=Card(balance=0), same instance=false");
        }

        @Test
        void injectsOneEntityForTwoParametersWithTheSameIdentifier() {
            assertThat(send(new InspectTwice("card-1")))
                    .succeedsWithin(TIMEOUT)
                    .isEqualTo("first=Card(balance=0), second=Card(balance=0), same instance=true");
        }

        @Test
        void createsEntitiesOfTwoTypesWithTheSameIdentifier() {
            assertThat(send(new InspectCardAndWallet("card-1")))
                    .succeedsWithin(TIMEOUT)
                    .isEqualTo("card=Card(balance=0), wallet=Wallet");
        }

        @Test
        void createsTheEntityOfAManagedEntityParameter() {
            assertThat(send(new InspectManaged("card-1")))
                    .succeedsWithin(TIMEOUT)
                    .isEqualTo("managed entity=Card(balance=0)");
        }

        @Test
        void stateChangeThroughTheManagedEntityPromotesTheCreatedEntity() {
            assertThat(send(new ChangeManaged("card-1")))
                    .succeedsWithin(TIMEOUT)
                    // other loads in the same unit of work see the entity once a change is applied to it
                    .isEqualTo("identifier=card-1, changed=Card(balance=5), loaded again=Card(balance=5)");
        }
    }

    @Nested
    class OtherLoads {

        @Test
        void otherIdentifiersOtherTypesAndQueriesKeepSeeingTheEntityAsMissing() {
            assertThat(send(new InspectOtherLoads("card-1", "card-2")))
                    .succeedsWithin(TIMEOUT)
                    .isEqualTo("card=Card(balance=0), other identifier=null, other type=null, query=null, "
                                       + "query other identifier=null");
        }

        @Test
        void eventHandlerForAnotherIdentifierSeesTheEntityAsMissing() {
            // when
            var result = send(new InspectOtherLoads("card-1", "card-2"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT);
            assertThat(seenByEventHandler).containsExactly("card-2: null");
        }

        @Test
        void nextCommandSeesTheEntityAsMissingWhenTheMarkedHandlerAppendedNoEventForIt() {
            // given
            assertThat(send(new NoticeCard("card-1"))).succeedsWithin(TIMEOUT)
                                                      .isEqualTo("noticed Card(balance=0)");

            // when
            var peek = send(new PeekCard("card-1"));

            // then
            assertThat(peek).succeedsWithin(TIMEOUT).isEqualTo("card=null");
        }
    }

    @Nested
    class SameUnitOfWork {

        @Test
        void subscribingEventHandlerSeesTheEntityAsMissingWhileNoEventIsAppliedToIt() {
            // when
            var result = send(new NoticeCard("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("noticed Card(balance=0)");
            assertThat(seenByEventHandler).containsExactly("card-1: null");
        }

        @Test
        void subscribingEventHandlerSeesTheEntityOnceAnEventIsAppliedToIt() {
            // when
            var result = send(new TopUpCard("card-1", 100));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("topped up Card(balance=0)");
            assertThat(seenByEventHandler).containsExactly("card-1 topped up: Card(balance=100)");
        }

        @Test
        void loadingTheSameIdentifierAgainSeesTheEntityAsMissingWhileNoEventIsAppliedToIt() {
            assertThat(send(new ReloadCard("card-1")))
                    .succeedsWithin(TIMEOUT)
                    .isEqualTo("injected=Card(balance=0), loaded again=null");
        }
    }

    @Nested
    class StartupErrors {

        @Test
        void optionalEntityNextToTheMarkerFailsAtStartup() {
            assertThatThrownBy(() -> startWithCommandHandlers(new OptionalMarked()))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("always provides the entity")
                    .hasMessageContaining("must not be @Nullable or Optional");
        }

        @Test
        void markerOnQueryHandlerWithNullableEntityFailsAsNotACommandHandler() {
            assertThatThrownBy(() -> EventSourcingConfigurer
                    .create()
                    .registerQueryHandlingModule(
                            QueryHandlingModule.named("outside-create-if-missing-marked-query")
                                               .queryHandlers()
                                               .autodetectedQueryHandlingComponent(c -> new MarkedQuery())
                    )
                    .registerEntity(EventSourcedEntityModule.autodetected(String.class, Card.class))
                    .start())
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("is not a command handler");
        }

        private static void startWithCommandHandlers(Object handlers) {
            EventSourcingConfigurer.create()
                                   .registerCommandHandlingModule(
                                           CommandHandlingModule.named("outside-create-if-missing-startup")
                                                                .commandHandlers()
                                                                .autodetectedCommandHandlingComponent(c -> handlers)
                                   )
                                   .registerEntity(EventSourcedEntityModule.autodetected(String.class, Card.class))
                                   .start()
                                   .shutdown();
        }
    }

    @Nested
    class MarkerWithoutEffect {

        @Test
        void markerOnHandlerWithoutInjectedEntityCreatesNothing() {
            assertThat(send(new LoadWithoutInjection("card-1"))).succeedsWithin(TIMEOUT).isEqualTo("card=null");
        }

        @Test
        void entityWithOnlyAPayloadCreatorStaysMissing() {
            assertThat(send(new InspectPayloadOnly("card-1"))).failsWithin(TIMEOUT)
                                                              .withThrowableOfType(ExecutionException.class)
                                                              .withRootCauseInstanceOf(
                                                                      EntityNotFoundException.class
                                                              );
        }
    }

    record BuildDwelling(@TargetEntityId String dwellingId) {

    }

    record BuildDwellingUnmarked(@TargetEntityId String dwellingId) {

    }

    record DwellingBuilt(@EventTag(key = DWELLING_TAG) String dwellingId) {

    }

    record CardToppedUp(@TargetEntityId @EventTag(key = CARD_TAG) String cardId, int amount) {

    }

    record CardNoticed(@TargetEntityId @EventTag(key = NOTICE_TAG) String cardId) {

    }

    record Transfer(String fromId, String toId) {

    }

    record InspectTwice(@TargetEntityId String cardId) {

    }

    record InspectCardAndWallet(@TargetEntityId String cardId) {

    }

    record InspectManaged(@TargetEntityId String cardId) {

    }

    record ChangeManaged(@TargetEntityId String cardId) {

    }

    record InspectOtherLoads(@TargetEntityId String cardId, String otherId) {

    }

    record NoticeCard(@TargetEntityId String cardId) {

    }

    record PeekCard(@TargetEntityId String cardId) {

    }

    record TopUpCard(@TargetEntityId String cardId, int amount) {

    }

    record ReloadCard(@TargetEntityId String cardId) {

    }

    record FindCard(@TargetEntityId String cardId) {

    }

    record LoadWithoutInjection(String cardId) {

    }

    record InspectPayloadOnly(@TargetEntityId String cardId) {

    }

    @EventSourcedEntity(tagKey = DWELLING_TAG)
    static class Dwelling {

        private final boolean built;

        @EntityCreator
        Dwelling() {
            this(false);
        }

        private Dwelling(boolean built) {
            this.built = built;
        }

        @EventSourcingHandler
        Dwelling evolve(DwellingBuilt event) {
            return new Dwelling(true);
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    static class Card {

        private int balance;

        @EntityCreator
        Card() {
        }

        @EventSourcingHandler
        void on(CardToppedUp event) {
            balance += event.amount();
        }

        @Override
        public String toString() {
            return "Card(balance=" + balance + ")";
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    static class Wallet {

        @EntityCreator
        Wallet() {
        }

        @EventSourcingHandler
        void on(CardToppedUp event) {
        }

        @Override
        public String toString() {
            return "Wallet";
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    static class PayloadOnlyCard {

        @EntityCreator
        PayloadOnlyCard(CardToppedUp first) {
        }

        @EventSourcingHandler
        void on(CardToppedUp event) {
        }
    }

    static class Commands {

        @CommandHandler
        @CreateIfMissing
        String handle(BuildDwelling command, @InjectEntity Dwelling dwelling, EventAppender appender) {
            if (dwelling.built) {
                return "already built";
            }
            appender.append(new DwellingBuilt(command.dwellingId()));
            return "built";
        }

        @CommandHandler
        String handle(BuildDwellingUnmarked command, @InjectEntity Dwelling dwelling) {
            return "built: " + dwelling.built;
        }

        @CommandHandler
        @CreateIfMissing
        String handle(Transfer command,
                      @InjectEntity(idProperty = "fromId") Card from,
                      @InjectEntity(idProperty = "toId") Card to) {
            return "from=" + from + ", to=" + to + ", same instance=" + (from == to);
        }

        @CommandHandler
        @CreateIfMissing
        String handle(InspectTwice command, @InjectEntity Card first, @InjectEntity Card second) {
            return "first=" + first + ", second=" + second + ", same instance=" + (first == second);
        }

        @CommandHandler
        @CreateIfMissing
        String handle(InspectCardAndWallet command, @InjectEntity Card card, @InjectEntity Wallet wallet) {
            return "card=" + card + ", wallet=" + wallet;
        }

        @CommandHandler
        @CreateIfMissing
        String handle(InspectManaged command, @InjectEntity ManagedEntity<String, Card> managed) {
            return "managed entity=" + managed.entity();
        }

        @CommandHandler
        @CreateIfMissing
        String handle(ChangeManaged command,
                      @InjectEntity ManagedEntity<String, Card> managed,
                      ProcessingContext context) {
            String identifier = managed.identifier();
            Card changed = managed.applyStateChange(card -> {
                card.balance = 5;
                return card;
            });
            StateManager states = context.component(StateManager.class);
            return "identifier=" + identifier + ", changed=" + changed
                    + ", loaded again=" + join(states.loadEntity(Card.class, command.cardId(), context));
        }

        @CommandHandler
        @CreateIfMissing
        String handle(InspectOtherLoads command,
                      @InjectEntity Card card,
                      ProcessingContext context,
                      EventAppender appender) {
            StateManager states = context.component(StateManager.class);
            QueryGateway queries = context.component(QueryGateway.class);
            appender.append(new CardNoticed(command.otherId()));
            return "card=" + card
                    + ", other identifier=" + join(states.loadEntity(Card.class, command.otherId(), context))
                    + ", other type=" + join(states.loadEntity(Wallet.class, command.cardId(), context))
                    + ", query=" + join(queries.query(new FindCard(command.cardId()), String.class, context))
                    + ", query other identifier="
                    + join(queries.query(new FindCard(command.otherId()), String.class, context));
        }

        @CommandHandler
        @CreateIfMissing
        String handle(NoticeCard command, @InjectEntity Card card, EventAppender appender) {
            appender.append(new CardNoticed(command.cardId()));
            return "noticed " + card;
        }

        @CommandHandler
        @CreateIfMissing
        String handle(TopUpCard command, @InjectEntity Card card, EventAppender appender) {
            String before = card.toString();
            appender.append(new CardToppedUp(command.cardId(), command.amount()));
            return "topped up " + before;
        }

        @CommandHandler
        @CreateIfMissing
        String handle(ReloadCard command, @InjectEntity Card card, ProcessingContext context) {
            return "injected=" + card + ", loaded again="
                    + join(context.component(StateManager.class).loadEntity(Card.class, command.cardId(), context));
        }

        @CommandHandler
        String handle(PeekCard command, @InjectEntity @Nullable Card card) {
            return "card=" + card;
        }

        @CommandHandler
        @CreateIfMissing
        String handle(LoadWithoutInjection command, ProcessingContext context) {
            return "card=" + join(context.component(StateManager.class)
                                         .loadEntity(Card.class, command.cardId(), context));
        }

        @CommandHandler
        @CreateIfMissing
        String handle(InspectPayloadOnly command, @InjectEntity PayloadOnlyCard card) {
            return "card=" + card;
        }
    }

    static class Queries {

        @QueryHandler
        String handle(FindCard query, @InjectEntity @Nullable Card card) {
            return String.valueOf(card);
        }
    }

    class Events {

        @EventHandler
        void on(CardNoticed event, @InjectEntity @Nullable Card card) {
            seenByEventHandler.add(event.cardId() + ": " + card);
        }

        @EventHandler
        void on(CardToppedUp event, @InjectEntity @Nullable Card card) {
            seenByEventHandler.add(event.cardId() + " topped up: " + card);
        }
    }

    static class OptionalMarked {

        @CommandHandler
        @CreateIfMissing
        String handle(PeekCard command, @InjectEntity Optional<Card> card) {
            return "card=" + card;
        }
    }

    static class MarkedQuery {

        @QueryHandler
        @CreateIfMissing
        String handle(FindCard query, @InjectEntity @Nullable Card card) {
            return String.valueOf(card);
        }
    }
}
