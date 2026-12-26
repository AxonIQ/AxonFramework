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
package migration.paths.aggregates.index.defaultstatecreateifmissing;

import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.DefaultState;
import org.axonframework.modelling.annotation.InjectEntity;

// tag::default-state-create-if-missing[]
@EventSourcedEntity(tagKey = "GiftCard")
public class GiftCard {

    private int balance;

    @EntityCreator
    protected GiftCard() {
    }

    int balance() {
        return balance;
    }

    @EventSourcingHandler
    void on(GiftCardToppedUp event) {
        balance += event.amount();
    }
}

class TopUpGiftCardHandler {

    @CommandHandler
    void handle(TopUpGiftCard cmd,
                @InjectEntity(defaultState = DefaultState.ENABLED) GiftCard giftCard,
                EventAppender eventAppender) {
        if (giftCard.balance() + cmd.amount() > 1000) {
            throw new IllegalStateException("A gift card holds at most 1000");
        }
        eventAppender.append(new GiftCardToppedUp(cmd.cardId(), cmd.amount()));
    }
}
// end::default-state-create-if-missing[]
