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
import org.axonframework.eventsourcing.annotation.reflection.InjectEntityId;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.queryhandling.configuration.QueryHandlingModule;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.annotation.CreateIfMissing;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.modelling.entity.EntityMissingForInstanceCommandHandlerException;
import org.axonframework.modelling.entity.annotation.EntityMember;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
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
 * Validates {@link CreateIfMissing} on instance command handlers of an entity, wired through the
 * {@link EventSourcingConfigurer}: a marked handler runs on a default entity when the entity has no events, every other
 * handler keeps treating the entity as absent, and a marker that can never take effect fails at startup.
 *
 * @author Mateusz Nowak
 */
class CreateIfMissingTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private static AxonConfiguration start(EventSourcedEntityModule<?, ?> entityModule) {
        return EventSourcingConfigurer.create().registerEntity(entityModule).start();
    }

    private static CompletableFuture<Object> send(AxonConfiguration configuration, Object command) {
        return configuration.getComponent(CommandGateway.class).send(command, Object.class);
    }

    record Issue(@TargetEntityId String cardId, int amount) {

    }

    record Redeem(@TargetEntityId String cardId, int amount) {

    }

    record Issued(@EventTag(key = "createIfMissingCard") String cardId, int amount) {

    }

    record Redeemed(@EventTag(key = "createIfMissingCard") String cardId, int amount) {

    }

    @Nested
    class NoArgumentCreator {

        private AxonConfiguration configuration;

        @BeforeEach
        void setUp() {
            configuration = EventSourcingConfigurer
                    .create()
                    .registerEntity(EventSourcedEntityModule.autodetected(String.class, Card.class))
                    .registerEntity(EventSourcedEntityModule.autodetected(String.class, OtherCard.class))
                    .start();
        }

        @AfterEach
        void tearDown() {
            configuration.shutdown();
        }

        @Test
        void markedHandlerRunsOnDefaultEntityWhenEntityHasNoEvents() {
            // when
            var first = send(configuration, new Issue("card-1", 100));

            // then
            assertThat(first).succeedsWithin(TIMEOUT).isEqualTo("issued card-1 from balance 0");
        }

        @Test
        void markedHandlerRunsOnSourcedEntityWhenEntityHasEvents() {
            // given
            assertThat(send(configuration, new Issue("card-1", 100))).succeedsWithin(TIMEOUT);

            // when
            var second = send(configuration, new Issue("card-1", 50));

            // then
            assertThat(second).failsWithin(TIMEOUT)
                              .withThrowableOfType(ExecutionException.class)
                              .withMessageContaining("card-1 already issued with balance 100");
        }

        @Test
        void unmarkedInstanceHandlerStillFailsWhenEntityHasNoEvents() {
            // when
            var result = send(configuration, new Redeem("card-1", 10));

            // then
            assertThat(result).failsWithin(TIMEOUT)
                              .withThrowableOfType(ExecutionException.class)
                              .withCauseInstanceOf(EntityMissingForInstanceCommandHandlerException.class);
        }

        @Test
        void unmarkedInstanceHandlerRunsAfterMarkedHandlerCreatedTheEntity() {
            // given
            assertThat(send(configuration, new Issue("card-1", 100))).succeedsWithin(TIMEOUT);

            // when
            var result = send(configuration, new Redeem("card-1", 10));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("redeemed 10 from balance 100");
        }

        @Test
        void markedHandlerDoesNotCreateOtherEntitiesLoadedInTheSameContext() {
            // when
            var result = send(configuration, new IssueAndPeek("card-1", "card-2"));

            // then
            // card-2 has no events and is not the entity the marked handler targets, so it stays absent
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("other entity: null");
        }

        @Test
        void markedHandlerDoesNotCreateEntitiesOfAnotherTypeWithTheSameIdentifier() {
            // when
            var result = send(configuration, new IssueAndPeekOtherType("card-1"));

            // then
            // OtherCard card-1 has no events and is not the entity type the marked handler targets
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("other type: null");
        }

        record IssueAndPeek(@TargetEntityId String cardId, String otherCardId) {

        }

        record IssueAndPeekOtherType(@TargetEntityId String cardId) {

        }

        @EventSourcedEntity(tagKey = "createIfMissingOtherCard")
        static class OtherCard {

            @EntityCreator
            OtherCard() {
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class Card {

            private boolean issued;
            private int balance;

            @EntityCreator
            Card() {
            }

            @CommandHandler
            @CreateIfMissing
            String handle(Issue command, EventAppender appender) {
                if (issued) {
                    throw new IllegalStateException(command.cardId() + " already issued with balance " + balance);
                }
                String result = "issued " + command.cardId() + " from balance " + balance;
                appender.append(new Issued(command.cardId(), command.amount()));
                return result;
            }

            @CommandHandler
            @CreateIfMissing
            CompletableFuture<String> handle(IssueAndPeek command,
                                             StateManager stateManager,
                                             ProcessingContext context) {
                return stateManager.loadEntity(Card.class, command.otherCardId(), context)
                                   .thenApply(other -> "other entity: " + other);
            }

            @CommandHandler
            @CreateIfMissing
            CompletableFuture<String> handle(IssueAndPeekOtherType command,
                                             StateManager stateManager,
                                             ProcessingContext context) {
                return stateManager.loadEntity(OtherCard.class, command.cardId(), context)
                                   .thenApply(other -> "other type: " + other);
            }

            @CommandHandler
            String handle(Redeem command, EventAppender appender) {
                String result = "redeemed " + command.amount() + " from balance " + balance;
                appender.append(new Redeemed(command.cardId(), command.amount()));
                return result;
            }

            @EventSourcingHandler
            void on(Issued event) {
                issued = true;
                balance = event.amount();
            }

            @EventSourcingHandler
            void on(Redeemed event) {
                balance -= event.amount();
            }
        }
    }

    @Nested
    class IdentifierBasedCreator {

        @Test
        void markedHandlerRunsOnEntityConstructedWithItsIdentifier() {
            // given
            var configuration = start(EventSourcedEntityModule.autodetected(String.class, Card.class));

            // when
            var result = send(configuration, new Issue("card-1", 100));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("issued card-1");
            configuration.shutdown();
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class Card {

            private final String cardId;

            @EntityCreator
            Card(@InjectEntityId String cardId) {
                this.cardId = cardId;
            }

            @CommandHandler
            @CreateIfMissing
            String handle(Issue command, EventAppender appender) {
                appender.append(new Issued(cardId, command.amount()));
                return "issued " + cardId;
            }
        }
    }

    @Nested
    class CustomCommandName {

        @Test
        void markedHandlerWithCustomCommandNameCreatesTheEntity() {
            // given
            var configuration = start(EventSourcedEntityModule.autodetected(String.class, Card.class));
            CommandMessage command = new GenericCommandMessage(new MessageType("giftcard.IssueCustom"),
                                                               new Issue("card-1", 100));

            // when
            var result = configuration.getComponent(CommandGateway.class).send(command, Object.class);

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("issued from balance 0");
            configuration.shutdown();
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class Card {

            private int balance;

            @EntityCreator
            Card() {
            }

            @CommandHandler(commandName = "giftcard.IssueCustom")
            @CreateIfMissing
            String handle(Issue command, EventAppender appender) {
                String result = "issued from balance " + balance;
                appender.append(new Issued(command.cardId(), command.amount()));
                return result;
            }

            @EventSourcingHandler
            void on(Issued event) {
                balance = event.amount();
            }
        }
    }

    @Nested
    class MarkedHandlerInSuperclass {

        @Test
        void markedHandlerDeclaredInSuperclassCreatesTheEntity() {
            // given
            var configuration = start(EventSourcedEntityModule.autodetected(String.class, Card.class));

            // when
            var result = send(configuration, new Issue("card-1", 100));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("issued by superclass handler");
            configuration.shutdown();
        }

        abstract static class AbstractCard {

            @CommandHandler
            @CreateIfMissing
            String handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
                return "issued by superclass handler";
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class Card extends AbstractCard {

            @EntityCreator
            Card() {
            }
        }
    }

    @Nested
    class MetaAnnotatedMarker {

        @Test
        void annotationMetaAnnotatedWithCreateIfMissingCreatesTheEntity() {
            // given
            var configuration = start(EventSourcedEntityModule.autodetected(String.class, Card.class));

            // when
            var result = send(configuration, new Issue("card-1", 100));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("issued by meta-annotated handler");
            configuration.shutdown();
        }

        @CreateIfMissing
        @Retention(RetentionPolicy.RUNTIME)
        @Target(ElementType.METHOD)
        @interface Upsert {

        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class Card {

            @EntityCreator
            Card() {
            }

            @CommandHandler
            @Upsert
            String handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
                return "issued by meta-annotated handler";
            }
        }
    }

    @Nested
    class PolymorphicEntity {

        @Test
        void markedHandlerOnSuperTypeCreatesTheEntityThroughTheSuperTypeCreator() {
            // given
            var configuration = start(EventSourcedEntityModule.autodetected(String.class, Card.class));

            // when
            var result = send(configuration, new Issue("card-1", 100));

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("issued from DraftCard");
            configuration.shutdown();
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard", concreteTypes = {DraftCard.class, ActiveCard.class})
        abstract static class Card {

            @EntityCreator
            static Card create() {
                return new DraftCard();
            }

            @CommandHandler
            @CreateIfMissing
            String handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
                return "issued from " + getClass().getSimpleName();
            }

            @EventSourcingHandler
            Card on(Issued event) {
                return new ActiveCard();
            }
        }

        static class DraftCard extends Card {

        }

        static class ActiveCard extends Card {

        }
    }

    @Nested
    class HandlersOutsideTheEntity {

        private final List<String> seenByEventHandler = new CopyOnWriteArrayList<>();
        private AxonConfiguration configuration;

        @BeforeEach
        void setUp() {
            configuration = EventSourcingConfigurer
                    .create()
                    .registerCommandHandlingModule(
                            CommandHandlingModule.named("create-if-missing-observer-commands")
                                                 .commandHandlers()
                                                 .autodetectedCommandHandlingComponent(c -> new Observer())
                    )
                    .registerQueryHandlingModule(
                            QueryHandlingModule.named("create-if-missing-observer-queries")
                                               .queryHandlers()
                                               .autodetectedQueryHandlingComponent(c -> new Observer())
                    )
                    .messaging(m -> m.eventProcessing(ep -> ep.subscribing(subscribing -> subscribing.processor(
                            "create-if-missing-observer-events",
                            phase -> phase.eventHandlingComponents(
                                    components -> components.autodetected("observer", c -> new Observer())
                            ).notCustomized()
                    ))))
                    .registerEntity(EventSourcedEntityModule.autodetected(String.class, NoArgumentCreator.Card.class))
                    .start();
        }

        @AfterEach
        void tearDown() {
            configuration.shutdown();
        }

        @Test
        void commandHandlerOutsideTheEntityGetsNoEntityWhenEntityHasNoEvents() {
            assertThat(send(configuration, new Check("card-1"))).succeedsWithin(TIMEOUT)
                                                               .isEqualTo("card: null, Optional.empty");
        }

        @Test
        void queryHandlerGetsNoEntityWhenEntityHasNoEvents() {
            var result = configuration.getComponent(QueryGateway.class)
                                      .query(new Lookup("card-1"), String.class, null);

            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card: null, Optional.empty");
        }

        @Test
        void eventHandlerGetsNoEntityWhenEntityHasNoEvents() {
            var published = configuration.getComponent(EventGateway.class).publish(null, new Noticed("card-1"));

            assertThat(published).succeedsWithin(TIMEOUT);
            assertThat(seenByEventHandler).containsExactly("card: null, Optional.empty");
        }

        @Test
        void commandHandlerOutsideTheEntityStartsFromInitialStateWhenEntityHasNoEvents() {
            // when
            var first = send(configuration, new TopUp("card-1", 100));
            var second = send(configuration, new TopUp("card-1", 50));

            // then
            assertThat(first).succeedsWithin(TIMEOUT).isEqualTo("issued 100");
            // the second top-up sees the card the first one issued
            assertThat(second).succeedsWithin(TIMEOUT).isEqualTo("topped up 50 on balance 100");
        }

        record Check(@TargetEntityId String cardId) {

        }

        record Lookup(@TargetEntityId String cardId) {

        }

        record Noticed(@TargetEntityId String cardId) {

        }

        record TopUp(@TargetEntityId String cardId, int amount) {

        }

        class Observer {

            @CommandHandler
            String handle(Check command,
                          @InjectEntity NoArgumentCreator.@Nullable Card card,
                          @InjectEntity Optional<NoArgumentCreator.Card> optionalCard) {
                return "card: " + card + ", " + optionalCard;
            }

            @CommandHandler
            String handle(TopUp command, @InjectEntity NoArgumentCreator.@Nullable Card card, EventAppender appender) {
                NoArgumentCreator.Card state = card == null ? new NoArgumentCreator.Card() : card;
                if (!state.issued) {
                    appender.append(new Issued(command.cardId(), command.amount()));
                    return "issued " + command.amount();
                }
                String result = "topped up " + command.amount() + " on balance " + state.balance;
                appender.append(new Redeemed(command.cardId(), -command.amount()));
                return result;
            }

            @QueryHandler
            String handle(Lookup query,
                          @InjectEntity NoArgumentCreator.@Nullable Card card,
                          @InjectEntity Optional<NoArgumentCreator.Card> optionalCard) {
                return "card: " + card + ", " + optionalCard;
            }

            @EventHandler
            void on(Noticed event,
                    @InjectEntity NoArgumentCreator.@Nullable Card card,
                    @InjectEntity Optional<NoArgumentCreator.Card> optionalCard) {
                seenByEventHandler.add("card: " + card + ", " + optionalCard);
            }
        }
    }

    @Nested
    class EntityLoadedEarlierInTheSameContext {

        @Test
        void markedHandlerCreatesEntityThatAnInterceptorLoadedAsAbsent() {
            // given
            List<Object> loadedByInterceptor = new CopyOnWriteArrayList<>();
            MessageHandlerInterceptor<CommandMessage> loadingInterceptor = (command, context, chain) -> {
                var repository = context.component(StateManager.class)
                                        .repository(NoArgumentCreator.Card.class, String.class);
                var managed = repository.load("card-1", context).orTimeout(2, TimeUnit.SECONDS).join();
                loadedByInterceptor.add(String.valueOf(managed.entity()));
                return chain.proceed(command, context);
            };
            var configuration = EventSourcingConfigurer.create()
                                                       .messaging(m -> m.registerCommandHandlerInterceptor(
                                                               c -> loadingInterceptor
                                                       ))
                                                       .registerEntity(EventSourcedEntityModule.autodetected(
                                                               String.class, NoArgumentCreator.Card.class
                                                       ))
                                                       .start();

            // when
            var result = send(configuration, new Issue("card-1", 100));

            // then
            assertThat(loadedByInterceptor).containsExactly("null");
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("issued card-1 from balance 0");
            configuration.shutdown();
        }
    }

    @Nested
    class EventHandlerInTheSameUnitOfWork {

        private final List<String> seenByEventHandler = new CopyOnWriteArrayList<>();
        private AxonConfiguration configuration;

        @BeforeEach
        void setUp() {
            configuration = EventSourcingConfigurer
                    .create()
                    .messaging(m -> m.eventProcessing(ep -> ep.subscribing(subscribing -> subscribing.processor(
                            "create-if-missing-same-unit-of-work",
                            phase -> phase.eventHandlingComponents(
                                    components -> components.autodetected("observer", c -> new Observer())
                            ).notCustomized()
                    ))))
                    .registerEntity(EventSourcedEntityModule.autodetected(String.class, NoticingCard.class))
                    .start();
        }

        @AfterEach
        void tearDown() {
            configuration.shutdown();
        }

        @Test
        void seesTheEntityAsMissingWhenTheMarkedHandlerAppliedNoEventToIt() {
            // when
            var result = send(configuration, new NoticeInside("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT);
            assertThat(seenByEventHandler).containsExactly("noticed card-1: null");
        }

        @Test
        void seesTheEntityOnceTheMarkedHandlerAppliedItsEvent() {
            // when
            var result = send(configuration, new IssueInside("card-1"));

            // then
            // the appended event evolves the entity the handler runs on, as for any instance command handler
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("issued after appending: true");
            assertThat(seenByEventHandler).containsExactly("issued card-1: NoticingCard(issued=true)");
        }

        record NoticeInside(@TargetEntityId String cardId) {

        }

        record IssueInside(@TargetEntityId String cardId) {

        }

        record NoticedInside(@TargetEntityId @EventTag(key = "createIfMissingNotice") String cardId) {

        }

        record IssuedInside(@TargetEntityId @EventTag(key = "createIfMissingNoticingCard") String cardId) {

        }

        @EventSourcedEntity(tagKey = "createIfMissingNoticingCard")
        static class NoticingCard {

            private boolean issued;

            @EntityCreator
            NoticingCard() {
            }

            @CommandHandler
            @CreateIfMissing
            void handle(NoticeInside command, EventAppender appender) {
                appender.append(new NoticedInside(command.cardId()));
            }

            @CommandHandler
            @CreateIfMissing
            String handle(IssueInside command, EventAppender appender) {
                appender.append(new IssuedInside(command.cardId()));
                return "issued after appending: " + issued;
            }

            @EventSourcingHandler
            void on(IssuedInside event) {
                issued = true;
            }

            @Override
            public String toString() {
                return "NoticingCard(issued=" + issued + ")";
            }
        }

        class Observer {

            @EventHandler
            void on(NoticedInside event, @InjectEntity @Nullable NoticingCard card) {
                seenByEventHandler.add("noticed " + event.cardId() + ": " + card);
            }

            @EventHandler
            void on(IssuedInside event, @InjectEntity @Nullable NoticingCard card) {
                seenByEventHandler.add("issued " + event.cardId() + ": " + card);
            }
        }
    }

    @Nested
    class MisplacedMarker {

        private static final String WHERE_IT_BELONGS =
                "@CreateIfMissing belongs on an instance @CommandHandler method, but";
        private static final String WHAT_TO_USE_OUTSIDE = "inject the entity with @InjectEntity @Nullable";

        @Test
        void markerOnEventSourcingHandlerFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, MarkedEvolver.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining(WHERE_IT_BELONGS)
                    .hasMessageContaining("is not a command handler")
                    .hasMessageContaining(WHAT_TO_USE_OUTSIDE);
        }

        @Test
        void markerOnStaticCommandHandlerOutsideTheEntityFailsAtStartup() {
            assertThatThrownBy(() -> EventSourcingConfigurer
                    .create()
                    .registerCommandHandlingModule(
                            CommandHandlingModule.named("misplaced-static-command")
                                                 .commandHandlers()
                                                 .autodetectedCommandHandlingComponent(c -> new StaticOutside())
                    )
                    .start())
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining(WHERE_IT_BELONGS)
                    .hasMessageContaining("is static")
                    .hasMessageContaining(WHAT_TO_USE_OUTSIDE);
        }

        @Test
        void markerOnQueryHandlerFailsAtStartup() {
            assertThatThrownBy(() -> EventSourcingConfigurer
                    .create()
                    .registerQueryHandlingModule(
                            QueryHandlingModule.named("misplaced-query")
                                               .queryHandlers()
                                               .autodetectedQueryHandlingComponent(c -> new QueryOutside())
                    )
                    .start())
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining(WHERE_IT_BELONGS)
                    .hasMessageContaining("is not a command handler")
                    .hasMessageContaining(WHAT_TO_USE_OUTSIDE);
        }

        @Test
        void markerOnEventHandlerFailsAtStartup() {
            assertThatThrownBy(() -> EventSourcingConfigurer
                    .create()
                    .messaging(m -> m.eventProcessing(ep -> ep.subscribing(subscribing -> subscribing.processor(
                            "misplaced-event",
                            phase -> phase.eventHandlingComponents(
                                    components -> components.autodetected("observer", c -> new EventOutside())
                            ).notCustomized()
                    ))))
                    .start())
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining(WHERE_IT_BELONGS)
                    .hasMessageContaining("is not a command handler")
                    .hasMessageContaining(WHAT_TO_USE_OUTSIDE);
        }

        @Test
        void markerNextToNullableEntityOnInstanceCommandHandlerOutsideTheEntityFailsAtStartup() {
            assertThatThrownBy(() -> EventSourcingConfigurer
                    .create()
                    .registerCommandHandlingModule(
                            CommandHandlingModule.named("misplaced-instance-command")
                                                 .commandHandlers()
                                                 .autodetectedCommandHandlingComponent(c -> new InstanceOutside())
                    )
                    .registerEntity(EventSourcedEntityModule.autodetected(String.class, NoArgumentCreator.Card.class))
                    .start())
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("always provides the entity")
                    .hasMessageContaining("must not be @Nullable or Optional");
        }

        record Inspect(@TargetEntityId String cardId) {

        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class MarkedEvolver {

            @EntityCreator
            MarkedEvolver() {
            }

            @EventSourcingHandler
            @CreateIfMissing
            void on(Issued event) {
            }
        }

        static class StaticOutside {

            @CommandHandler
            @CreateIfMissing
            static void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        static class QueryOutside {

            @QueryHandler
            @CreateIfMissing
            String handle(Issue query) {
                return query.cardId();
            }
        }

        static class EventOutside {

            @EventHandler
            @CreateIfMissing
            void on(Issued event) {
            }
        }

        static class InstanceOutside {

            @CommandHandler
            @CreateIfMissing
            String handle(Inspect command, @InjectEntity NoArgumentCreator.@Nullable Card card) {
                return "card: " + card;
            }
        }
    }

    @Nested
    class StartupErrors {

        @Test
        void markerOnStaticHandlerFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, StaticMarked.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("@CreateIfMissing")
                    .hasMessageContaining("static");
        }

        @Test
        void markerWithOnlyEventBasedCreatorFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, EventCreator.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("@CreateIfMissing")
                    .hasMessageContaining(EventCreator.class.getName());
        }

        @Test
        void markerWithOnlyStaticEventSourcingHandlerFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, StaticEvolver.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("@CreateIfMissing")
                    .hasMessageContaining(StaticEvolver.class.getName());
        }

        @Test
        void markerOnInstanceHandlerOfCommandWithCreationalHandlerFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, BothHandlers.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("@CreateIfMissing")
                    .hasMessageContaining(".Issue]");
        }

        @Test
        void markerOnInstanceHandlerOfPolymorphicCommandWithCreationalHandlerOnConcreteTypeFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, Polymorphic.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("@CreateIfMissing")
                    .hasMessageContaining(".Issue]");
        }

        @Test
        void markerOnConcreteTypeWhileAnotherConcreteTypeHandlesTheSameCommandUnmarkedFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, MixedMarkers.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("@CreateIfMissing")
                    .hasMessageContaining(UnmarkedMixed.class.getName());
        }

        @Test
        void markerOnChildEntityHandlerFailsAtStartup() {
            assertThatThrownBy(() -> start(EventSourcedEntityModule.autodetected(String.class, Parent.class)))
                    .hasRootCauseInstanceOf(AxonConfigurationException.class)
                    .rootCause()
                    .hasMessageContaining("@CreateIfMissing")
                    .hasMessageContaining(Child.class.getName());
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class StaticMarked {

            @EntityCreator
            StaticMarked() {
            }

            @CommandHandler
            @CreateIfMissing
            static void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class EventCreator {

            @EntityCreator
            EventCreator(Issued event) {
            }

            @CommandHandler
            @CreateIfMissing
            void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        record StaticEvolver(int balance) {

            @EventSourcingHandler
            static StaticEvolver on(Issued event, @Nullable StaticEvolver state) {
                return new StaticEvolver(event.amount());
            }

            @CommandHandler
            @CreateIfMissing
            void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class BothHandlers {

            @EntityCreator
            BothHandlers() {
            }

            @CommandHandler
            static void create(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }

            @CommandHandler
            @CreateIfMissing
            void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard", concreteTypes = {DraftPolymorphic.class})
        abstract static class Polymorphic {

            @EntityCreator
            static Polymorphic create() {
                return new DraftPolymorphic();
            }

            @CommandHandler
            @CreateIfMissing
            void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        static class DraftPolymorphic extends Polymorphic {

            @CommandHandler
            static void create(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard", concreteTypes = {MarkedMixed.class, UnmarkedMixed.class})
        abstract static class MixedMarkers {

            @EntityCreator
            static MixedMarkers create() {
                return new UnmarkedMixed();
            }
        }

        static class MarkedMixed extends MixedMarkers {

            @CommandHandler
            @CreateIfMissing
            void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        static class UnmarkedMixed extends MixedMarkers {

            @CommandHandler
            void handle(Issue command, EventAppender appender) {
                appender.append(new Issued(command.cardId(), command.amount()));
            }
        }

        @EventSourcedEntity(tagKey = "createIfMissingCard")
        static class Parent {

            @EntityMember
            Child child;

            @EntityCreator
            Parent() {
            }
        }

        static class Child {

            @CommandHandler
            @CreateIfMissing
            void handle(Redeem command, EventAppender appender) {
                appender.append(new Redeemed(command.cardId(), command.amount()));
            }
        }
    }
}
