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

package org.axonframework.test.fixture;

import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.modelling.entity.EntityMissingForInstanceCommandHandlerException;
import org.junit.jupiter.api.*;

/**
 * Tests that an event-sourced entity deciding on a sealed command type through one {@code @CommandHandler} receives
 * every permitted subtype, from the command bus to the events it appends.
 *
 * @author Mateusz Nowak
 */
class SealedCommandHandlerFixtureTest {

    private AxonTestFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = AxonTestFixture.with(EventSourcingConfigurer.create().registerEntity(
                EventSourcedEntityModule.autodetected(String.class, Card.class)
        ));
    }

    @AfterEach
    void tearDown() {
        fixture.stop();
    }

    @Test
    void chargesACardWithEnoughLimit() {
        fixture.given()
               .events(new CardIssued("c1", 10), new CardCharged("c1", 4))
               .when()
               .command(new Charge("c1", 6))
               .then()
               .success()
               .events(new CardCharged("c1", 6));
    }

    @Test
    void blocksACard() {
        fixture.given()
               .events(new CardIssued("c1", 10))
               .when()
               .command(new Block("c1"))
               .then()
               .success()
               .events(new CardBlocked("c1"));
    }

    @Test
    void issuesACard() {
        fixture.given()
               .noPriorActivity()
               .when()
               .command(new IssueGoldCard("c1"))
               .then()
               .success()
               .events(new CardIssued("c1", 1000));
    }

    @Test
    void rejectsACommandOfTheInstanceHandlerForAMissingEntity() {
        fixture.given()
               .noPriorActivity()
               .when()
               .command(new Charge("c1", 6))
               .then()
               .exception(EntityMissingForInstanceCommandHandlerException.class);
    }

    sealed interface CardCreation permits IssueCard, IssueGoldCard {

    }

    record IssueCard(@TargetEntityId String cardId, int limit) implements CardCreation {

    }

    record IssueGoldCard(@TargetEntityId String cardId) implements CardCreation {

    }

    sealed interface CardCommand permits Charge, Block {

    }

    record Charge(@TargetEntityId String cardId, int amount) implements CardCommand {

    }

    record Block(@TargetEntityId String cardId) implements CardCommand {

    }

    record CardIssued(@EventTag String cardId, int limit) {

    }

    record CardCharged(@EventTag String cardId, int amount) {

    }

    record CardBlocked(@EventTag String cardId) {

    }

    @EventSourcedEntity(tagKey = "cardId")
    static class Card {

        private int available;

        @EntityCreator
        Card(CardIssued event) {
            available = event.limit();
        }

        @CommandHandler
        static void issue(CardCreation command, EventAppender appender) {
            appender.append(switch (command) {
                case IssueCard issue -> new CardIssued(issue.cardId(), issue.limit());
                case IssueGoldCard issue -> new CardIssued(issue.cardId(), 1000);
            });
        }

        @CommandHandler
        void decide(CardCommand command, EventAppender appender) {
            switch (command) {
                case Charge charge -> {
                    if (charge.amount() > available) {
                        throw new IllegalStateException("Limit exceeded");
                    }
                    appender.append(new CardCharged(charge.cardId(), charge.amount()));
                }
                case Block block -> appender.append(new CardBlocked(block.cardId()));
            }
        }

        @EventSourcingHandler
        void on(CardCharged event) {
            available -= event.amount();
        }
    }
}
