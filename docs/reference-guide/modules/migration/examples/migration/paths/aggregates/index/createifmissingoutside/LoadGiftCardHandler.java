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
package migration.paths.aggregates.index.createifmissingoutside;

import migration.paths.aggregates.index.creationpolicycreateifmissing.GiftCardIssued;
import migration.paths.aggregates.index.creationpolicycreateifmissing.GiftCardToppedUp;
import migration.paths.aggregates.index.creationpolicycreateifmissing.LoadGiftCard;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.jspecify.annotations.Nullable;

// tag::create-if-missing-outside[]
public class LoadGiftCardHandler {

    @CommandHandler
    public void handle(LoadGiftCard cmd,
                       @InjectEntity @Nullable GiftCard card,
                       EventAppender eventAppender) {
        GiftCard state = card == null ? GiftCard.initial() : card;
        if (!state.isIssued()) {
            eventAppender.append(new GiftCardIssued(cmd.cardId(), cmd.amount()));
        } else {
            eventAppender.append(new GiftCardToppedUp(cmd.cardId(), cmd.amount()));
        }
    }
}
// end::create-if-missing-outside[]
