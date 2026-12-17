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
package queries.queryhandlers.readingentities;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.messaging.queryhandling.configuration.QueryHandlingModule;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.repository.EntityNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the examples of the "Reading an entity in a query handler" section of the query handlers page.
 */
class ReadingAnEntityInAQueryHandlerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private AxonConfiguration configuration;

    @AfterEach
    void tearDown() {
        if (configuration != null) {
            configuration.shutdown();
        }
    }

    private void start(Class<?> entityType, Object queryHandler) {
        configuration = EventSourcingConfigurer
                .create()
                .registerEntity(EventSourcedEntityModule.autodetected(String.class, entityType))
                .registerQueryHandlingModule(
                        QueryHandlingModule.named("reading-an-entity")
                                           .queryHandlers()
                                           .autodetectedQueryHandlingComponent(c -> queryHandler)
                )
                .start();
        EventGateway events = configuration.getComponent(EventGateway.class);
        assertThat(events.publish(null,
                                  new GiftCardOrdered("card-1", "customer-1"),
                                  new GiftCardIssued("card-1", 100),
                                  new GiftCardRedeemed("card-1", 30),
                                  new GiftCardOrdered("card-2", "customer-2")))
                .succeedsWithin(TIMEOUT);
    }

    private CompletableFuture<GiftCardBalance> balanceOf(String cardId) {
        return configuration.getComponent(QueryGateway.class)
                            .query(new FindGiftCardBalance(cardId), GiftCardBalance.class, null);
    }

    @Nested
    class NullableEntityParameter {

        @BeforeEach
        void setUp() {
            start(GiftCard.class, new GiftCardQueryHandler());
        }

        @Test
        void issuedCardReturnsItsBalance() {
            assertThat(balanceOf("card-1")).succeedsWithin(TIMEOUT)
                                           .isEqualTo(new GiftCardBalance("card-1", true, 70));
        }

        @Test
        void orderedButNotIssuedCardIsNotIssued() {
            assertThat(balanceOf("card-2")).succeedsWithin(TIMEOUT)
                                           .isEqualTo(GiftCardBalance.notIssued("card-2"));
        }

        @Test
        void cardWithoutEventsResolvesToNullInsteadOfFailing() {
            assertThat(balanceOf("card-3")).succeedsWithin(TIMEOUT)
                                           .isEqualTo(GiftCardBalance.notIssued("card-3"));
        }
    }

    @Nested
    class NonNullEntityParameter {

        @BeforeEach
        void setUp() {
            start(GiftCard.class, new NonNullGiftCardQueryHandler());
        }

        @Test
        void cardWithoutEventsFailsTheQueryWithEntityNotFoundException() {
            assertThat(balanceOf("card-3")).failsWithin(TIMEOUT)
                                           .withThrowableThat()
                                           .withRootCauseInstanceOf(EntityNotFoundException.class);
        }
    }

    @Nested
    class InlineProjection {

        @BeforeEach
        void setUp() {
            start(GiftCardBalanceInlineProjection.class, new GiftCardBalanceInlineProjectionQueryHandler());
        }

        @Test
        void issuedCardReturnsItsBalance() {
            assertThat(balanceOf("card-1")).succeedsWithin(TIMEOUT)
                                           .isEqualTo(new GiftCardBalance("card-1", true, 70));
        }

        @Test
        void projectionStaysAbsentWhileTheCardOnlyHasEventsOutsideItsCriteria() {
            // then
            // a present projection would answer issued=true with amount 0; null answers notIssued
            assertThat(balanceOf("card-2")).succeedsWithin(TIMEOUT)
                                           .isEqualTo(GiftCardBalance.notIssued("card-2"));
        }
    }

    static class NonNullGiftCardQueryHandler {

        @QueryHandler
        GiftCardBalance handle(FindGiftCardBalance query, @InjectEntity GiftCard card) {
            return new GiftCardBalance(query.cardId(), card.issued(), card.balance());
        }
    }
}
