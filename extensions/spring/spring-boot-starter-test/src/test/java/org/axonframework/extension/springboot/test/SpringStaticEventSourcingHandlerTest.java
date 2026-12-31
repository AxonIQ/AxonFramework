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

package org.axonframework.extension.springboot.test;

import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.extension.spring.stereotype.EventSourced;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.test.fixture.AxonTestFixture;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;

/**
 * Verifies that a {@code static} {@link EventSourcingHandler} on a Spring {@link EventSourced} entity receives the
 * entity state, although the entity is also a prototype bean of its own type, and that other handlers with a
 * parameter of the entity's type keep receiving that bean.
 */
@AxonSpringBootTest(
        classes = SpringStaticEventSourcingHandlerTest.TestApplication.class,
        properties = "axon.axonserver.enabled=false"
)
class SpringStaticEventSourcingHandlerTest {

    private static final String ACCOUNT_ID = "account-1";

    @Autowired
    AxonTestFixture fixture;

    @Test
    void staticEventSourcingHandlerReceivesTheEntityStateRatherThanTheEntityBean() {
        fixture.given()
               .events(new MoneyDeposited(ACCOUNT_ID, 5), new MoneyDeposited(ACCOUNT_ID, 7))
               .when()
               .command(new ReadBalance(ACCOUNT_ID))
               .then()
               .success()
               .resultMessagePayload(12);
    }

    @Test
    void commandHandlerParameterOfTheEntityTypeStillReceivesTheEntityBean() {
        fixture.given()
               .events(new MoneyDeposited(ACCOUNT_ID, 5))
               .when()
               .command(new DescribeInjectedAccount(ACCOUNT_ID))
               .then()
               .success()
               .resultMessagePayload("bean");
    }

    record MoneyDeposited(@EventTag(key = "accountId") String accountId, int amount) {

    }

    record ReadBalance(@TargetEntityId String accountId) {

    }

    record DescribeInjectedAccount(@TargetEntityId String accountId) {

    }

    @EventSourced(tagKey = "accountId")
    static class Account {

        private final int balance;
        private final String origin;

        public Account() {
            this(0, "bean");
        }

        Account(int balance, String origin) {
            this.balance = balance;
            this.origin = origin;
        }

        @EventSourcingHandler
        static Account on(MoneyDeposited event, @Nullable Account state) {
            int previous = state == null ? 0 : state.balance;
            return new Account(previous + event.amount(), "state");
        }

        @CommandHandler
        int handle(ReadBalance command) {
            return balance;
        }

        @CommandHandler
        String handle(DescribeInjectedAccount command, Account injected) {
            return injected.origin;
        }
    }

    @EnableAutoConfiguration
    @Import(Account.class)
    static class TestApplication {

    }
}
