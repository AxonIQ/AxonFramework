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
package commands.commandhandlers.sealed;

import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.TargetEntityId;

// tag::sealed-commands[]
sealed interface CardCommand permits ChargeCard, BlockCard {
}

@Command(namespace = "bank")
record ChargeCard(@TargetEntityId String cardId, int amount) implements CardCommand {
}

record BlockCard(@TargetEntityId String cardId) implements CardCommand {
}
// end::sealed-commands[]

sealed interface CardCreation permits IssueCard, ImportCard {
}

record IssueCard(@TargetEntityId String cardId) implements CardCreation {
}

record ImportCard(@TargetEntityId String cardId) implements CardCreation {
}

record CardIssued(@EventTag(key = "cardId") String cardId) {
}

record CardCharged(@EventTag(key = "cardId") String cardId, int amount) {
}

record CardBlocked(@EventTag(key = "cardId") String cardId) {
}

class SealedCommandHandlers {

    // tag::sealed-handler[]
    @CommandHandler
    public void handle(CardCommand command, EventAppender appender) {
        switch (command) {
            case ChargeCard charge -> appender.append(new CardCharged(charge.cardId(), charge.amount()));
            case BlockCard block -> appender.append(new CardBlocked(block.cardId()));
        }
    }
    // end::sealed-handler[]
}

// tag::sealed-entity[]
@EventSourcedEntity(tagKey = "cardId")
class Card {

    @CommandHandler
    static void create(CardCreation command, EventAppender appender) { // <1>
        switch (command) {
            case IssueCard issue -> appender.append(new CardIssued(issue.cardId()));
            case ImportCard imported -> appender.append(new CardIssued(imported.cardId()));
        }
    }

    @EntityCreator
    Card(CardIssued event) {
        // ...
    }

    @CommandHandler
    void decide(CardCommand command, EventAppender appender) { // <2>
        switch (command) {
            case ChargeCard charge -> appender.append(new CardCharged(charge.cardId(), charge.amount()));
            case BlockCard block -> appender.append(new CardBlocked(block.cardId()));
        }
    }
}
// end::sealed-entity[]
