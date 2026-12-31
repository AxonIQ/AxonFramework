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

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.eventsourcing.annotation.reflection.ForcedEntityCreator;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.processing.errorhandling.ErrorHandler;
import org.axonframework.messaging.eventhandling.processing.errorhandling.PropagatingErrorHandler;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventstreaming.StreamingCondition;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.messaging.queryhandling.configuration.QueryHandlingModule;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.modelling.repository.EntityNotFoundException;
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
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Validates what command, event and query handlers outside the entity observe when the entity they inject with
 * {@link InjectEntity} has no events, wired through the {@link EventSourcingConfigurer}: a non-null parameter fails the
 * handler with an {@link EntityNotFoundException}, a {@link Nullable} parameter receives {@code null}. For event
 * handlers, the type of event processor decides where that failure surfaces.
 *
 * @author Mateusz Nowak
 */
class MissingInjectedEntityTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Duration RETRY_TIMEOUT = Duration.ofSeconds(20);
    private static final String PROCESSOR = "missing-entity-events";
    private static final String CARD_TAG = "missingEntityCard";

    private final List<String> handled = new CopyOnWriteArrayList<>();
    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private AxonConfiguration configuration;

    @AfterEach
    void tearDown() {
        configuration.shutdown();
    }

    private void startSubscribing(Object eventHandler) {
        start(EventSourcingConfigurer.create().messaging(m -> m.eventProcessing(
                ep -> ep.subscribing(subscribing -> subscribing.processor(
                        PROCESSOR,
                        phase -> phase.eventHandlingComponents(c -> c.autodetected("handler", cfg -> eventHandler))
                                      .notCustomized()
                ))
        )));
    }

    private void startPooledStreaming(Object eventHandler, ErrorHandler errorHandler) {
        start(EventSourcingConfigurer.create().messaging(m -> m.eventProcessing(
                ep -> ep.pooledStreaming(pooled -> pooled.processor(
                        PROCESSOR,
                        phase -> phase.eventHandlingComponents(c -> c.autodetected("handler", cfg -> eventHandler))
                                      // a single segment shows whether later events wait for the failing one
                                      .customized((cfg, processor) -> processor.initialSegmentCount(1)
                                                                               // the default waits 5 s per retry
                                                                               .tokenClaimInterval(100)
                                                                               .errorHandler(errorHandler))
                ))
        )));
    }

    private void start(EventSourcingConfigurer configurer) {
        configuration = configurer
                .registerCommandHandlingModule(
                        CommandHandlingModule.named("missing-entity-commands")
                                             .commandHandlers()
                                             .autodetectedCommandHandlingComponent(c -> new Commands())
                )
                .registerQueryHandlingModule(
                        QueryHandlingModule.named("missing-entity-queries")
                                           .queryHandlers()
                                           .autodetectedQueryHandlingComponent(c -> new Queries())
                )
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, Card.class))
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, ForcedCard.class))
                .start();
    }

    private CompletableFuture<Void> publish(Object... events) {
        return configuration.getComponent(EventGateway.class).publish(null, events);
    }

    private List<Object> storedPayloads() {
        EventStore eventStore = configuration.getComponent(EventStore.class);
        TrackingToken first = eventStore.firstToken(null).orTimeout(5, TimeUnit.SECONDS).join();
        var stream = eventStore.open(StreamingCondition.startingFrom(first), null);
        try {
            return Stream.generate(stream::next)
                         .takeWhile(Optional::isPresent)
                         .<Object>map(entry -> entry.get().message().payload())
                         .toList();
        } finally {
            stream.close();
        }
    }

    private PooledStreamingEventProcessor pooledProcessor() {
        return (PooledStreamingEventProcessor) configuration.getComponents(EventProcessor.class).get(PROCESSOR);
    }

    /** Records the error and then propagates it, as the default error handler does. */
    private ErrorHandler recordingAndPropagating() {
        return errorContext -> {
            errors.add(errorContext.error());
            PropagatingErrorHandler.instance().handleError(errorContext);
        };
    }

    @Nested
    class SubscribingProcessor {

        @Test
        void nonNullEntityFailsThePublishCallAfterTheEventIsStored() {
            // given
            startSubscribing(new NonNullEvents());

            // when
            var result = publish(new CardNoticed("card-1"));

            // then
            assertThat(result).failsWithin(TIMEOUT)
                              .withThrowableOfType(ExecutionException.class)
                              .withRootCauseInstanceOf(EntityNotFoundException.class);
            assertThat(handled).isEmpty();
            // publishing without a processing context commits the event before the processor is notified
            assertThat(storedPayloads()).containsExactly(new CardNoticed("card-1"));
        }

        @Test
        void nonNullEntityFailsTheCommandThatAppendedTheEventAndStoresNoEvent() {
            // given
            startSubscribing(new NonNullEvents());

            // when
            var result = configuration.getComponent(CommandGateway.class).send(new NoticeCard("card-1"), Object.class);

            // then
            assertThat(result).failsWithin(TIMEOUT)
                              .withThrowableOfType(ExecutionException.class)
                              .withRootCauseInstanceOf(EntityNotFoundException.class);
            assertThat(handled).isEmpty();
            assertThat(storedPayloads()).isEmpty();
        }

        @Test
        void nullableEntityIsNullAndThePublishCallSucceeds() {
            // given
            startSubscribing(new NullableEvents());

            // when
            var result = publish(new CardNoticed("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT);
            assertThat(handled).containsExactly("card-1: null");
        }

        @Test
        void nonNullEntityWithAForcedCreatorIsCreatedInsteadOfFailing() {
            // given
            startSubscribing(new NonNullForcedEvents());

            // when
            var result = publish(new CardNoticed("card-1"));

            // then
            assertThat(result).succeedsWithin(TIMEOUT);
            assertThat(handled).containsExactly("card-1: ForcedCard");
        }
    }

    @Nested
    class PooledStreamingProcessor {

        @Test
        void nonNullEntityIsRetriedAndHoldsBackLaterEventsUntilTheEntityHasEvents() {
            // given
            startPooledStreaming(new NonNullEvents(), recordingAndPropagating());

            // when
            var published = publish(new CardIssued("card-1"),
                                    new CardNoticed("card-1"),
                                    new CardNoticed("card-2"),
                                    new CardNoticed("card-1"));

            // then the publisher does not see the failure, the processor keeps retrying the event
            assertThat(published).succeedsWithin(TIMEOUT);
            await().atMost(RETRY_TIMEOUT).untilAsserted(() -> assertThat(errors).hasSizeGreaterThanOrEqualTo(3));
            assertThat(errors).hasOnlyElementsOfType(EntityNotFoundException.class);
            assertThat(handled).containsExactly("card-1: Card");
            assertThat(pooledProcessor().isRunning()).isTrue();

            // when the entity gets its first event
            assertThat(publish(new CardIssued("card-2"))).succeedsWithin(TIMEOUT);

            // then the retry succeeds and the processor moves on
            await().atMost(RETRY_TIMEOUT).untilAsserted(
                    () -> assertThat(handled).containsExactly("card-1: Card", "card-2: Card", "card-1: Card")
            );
        }

        @Test
        void nonNullEntityIsSkippedWhenTheErrorHandlerDoesNotPropagate() {
            // given
            startPooledStreaming(new NonNullEvents(), errorContext -> errors.add(errorContext.error()));

            // when
            assertThat(publish(new CardIssued("card-1"), new CardNoticed("card-2"), new CardNoticed("card-1")))
                    .succeedsWithin(TIMEOUT);

            // then
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(handled).containsExactly("card-1: Card"));
            assertThat(errors).hasSize(1);
        }

        @Test
        void nullableEntityIsNullAndTheProcessorMovesOn() {
            // given
            startPooledStreaming(new NullableEvents(), recordingAndPropagating());

            // when
            assertThat(publish(new CardIssued("card-1"), new CardNoticed("card-2"), new CardNoticed("card-1")))
                    .succeedsWithin(TIMEOUT);

            // then
            await().atMost(TIMEOUT)
                   .untilAsserted(() -> assertThat(handled).containsExactly("card-2: null", "card-1: Card"));
            assertThat(errors).isEmpty();
        }
    }

    /**
     * Spells out the annotations, since the build rejects importing the Jakarta and JetBrains ones.
     */
    @Nested
    class ExplicitNonNullAnnotation {

        static List<Object> payloads() {
            return List.of(new Unannotated("card-1"),
                           new JakartaNonnull("card-1"),
                           new JSpecifyNonNull("card-1"),
                           new JetBrainsNotNull("card-1"));
        }

        @ParameterizedTest
        @MethodSource("payloads")
        void commandHandlerFailsAsForAnUnannotatedParameter(Object command) {
            // given
            startSubscribing(new AnnotatedNonNullEvents());

            // when
            var result = configuration.getComponent(CommandGateway.class).send(command, Object.class);

            // then
            assertThat(result).failsWithin(TIMEOUT)
                              .withThrowableOfType(ExecutionException.class)
                              .withRootCauseInstanceOf(EntityNotFoundException.class);
            assertThat(handled).isEmpty();
        }

        @ParameterizedTest
        @MethodSource("payloads")
        void eventHandlerFailsAsForAnUnannotatedParameter(Object event) {
            // given
            startSubscribing(new AnnotatedNonNullEvents());

            // when
            var result = publish(event);

            // then
            assertThat(result).failsWithin(TIMEOUT)
                              .withThrowableOfType(ExecutionException.class)
                              .withRootCauseInstanceOf(EntityNotFoundException.class);
            assertThat(handled).isEmpty();
        }
    }

    @Nested
    class QueryHandling {

        @Test
        void nonNullEntityFailsTheQuery() {
            // given
            startSubscribing(new NullableEvents());

            // when
            var result = configuration.getComponent(QueryGateway.class)
                                      .query(new FindCard("card-1"), String.class, null);

            // then
            assertThat(result).failsWithin(TIMEOUT)
                              .withThrowableOfType(ExecutionException.class)
                              .withRootCauseInstanceOf(EntityNotFoundException.class);
        }

        @Test
        void nullableEntityIsNull() {
            // given
            startSubscribing(new NullableEvents());

            // when
            var result = configuration.getComponent(QueryGateway.class)
                                      .query(new FindCardIfPresent("card-1"), String.class, null);

            // then
            assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("card=null");
        }
    }

    record CardIssued(@EventTag(key = CARD_TAG) String cardId) {

    }

    record CardNoticed(@TargetEntityId String cardId) {

    }

    record NoticeCard(String cardId) {

    }

    record Unannotated(@TargetEntityId String cardId) {

    }

    record JakartaNonnull(@TargetEntityId String cardId) {

    }

    record JSpecifyNonNull(@TargetEntityId String cardId) {

    }

    record JetBrainsNotNull(@TargetEntityId String cardId) {

    }

    record FindCard(@TargetEntityId String cardId) {

    }

    record FindCardIfPresent(@TargetEntityId String cardId) {

    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    static class Card {

        @EntityCreator
        Card() {
        }

        @EventSourcingHandler
        void on(CardIssued event) {
        }

        @Override
        public String toString() {
            return "Card";
        }
    }

    @EventSourcedEntity(tagKey = CARD_TAG)
    static class ForcedCard {

        @ForcedEntityCreator
        ForcedCard() {
        }

        @EventSourcingHandler
        void on(CardIssued event) {
        }

        @Override
        public String toString() {
            return "ForcedCard";
        }
    }

    class Commands {

        @CommandHandler
        void handle(NoticeCard command, EventAppender appender) {
            appender.append(new CardNoticed(command.cardId()));
        }

        @CommandHandler
        void handle(Unannotated command, @InjectEntity Card card) {
            handled.add("Unannotated: " + card);
        }

        @CommandHandler
        void handle(JakartaNonnull command, @InjectEntity @jakarta.annotation.Nonnull Card card) {
            handled.add("JakartaNonnull: " + card);
        }

        @CommandHandler
        void handle(JSpecifyNonNull command, @InjectEntity @org.jspecify.annotations.NonNull Card card) {
            handled.add("JSpecifyNonNull: " + card);
        }

        @CommandHandler
        void handle(JetBrainsNotNull command, @InjectEntity @org.jetbrains.annotations.NotNull Card card) {
            handled.add("JetBrainsNotNull: " + card);
        }
    }

    static class Queries {

        @QueryHandler
        String handle(FindCard query, @InjectEntity Card card) {
            return "card=" + card;
        }

        @QueryHandler
        String handle(FindCardIfPresent query, @InjectEntity @Nullable Card card) {
            return "card=" + card;
        }
    }

    class NonNullEvents {

        @EventHandler
        void on(CardNoticed event, @InjectEntity Card card) {
            handled.add(event.cardId() + ": " + card);
        }
    }

    class AnnotatedNonNullEvents {

        @EventHandler
        void on(Unannotated event, @InjectEntity Card card) {
            handled.add("Unannotated: " + card);
        }

        @EventHandler
        void on(JakartaNonnull event, @InjectEntity @jakarta.annotation.Nonnull Card card) {
            handled.add("JakartaNonnull: " + card);
        }

        @EventHandler
        void on(JSpecifyNonNull event, @InjectEntity @org.jspecify.annotations.NonNull Card card) {
            handled.add("JSpecifyNonNull: " + card);
        }

        @EventHandler
        void on(JetBrainsNotNull event, @InjectEntity @org.jetbrains.annotations.NotNull Card card) {
            handled.add("JetBrainsNotNull: " + card);
        }
    }

    class NullableEvents {

        @EventHandler
        void on(CardNoticed event, @InjectEntity @Nullable Card card) {
            handled.add(event.cardId() + ": " + card);
        }
    }

    class NonNullForcedEvents {

        @EventHandler
        void on(CardNoticed event, @InjectEntity ForcedCard card) {
            handled.add(event.cardId() + ": " + card);
        }
    }
}
