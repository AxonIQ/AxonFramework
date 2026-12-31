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
package events.eventhandlers.sealed;

import org.axonframework.common.configuration.Configuration;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.eventhandling.EventHandlingComponent;
import org.axonframework.messaging.eventhandling.SealedTypeEventHandler;
import org.axonframework.messaging.eventhandling.SimpleEventHandlingComponent;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;

class SealedDeclarativeEventHandler {

    // tag::sealed-declarative-handler[]
    static EventHandlingComponent accountProjection(Configuration config) {
        var handler = new SealedTypeEventHandler<>(
                AccountEvent.class,
                (event, context) -> {
                    switch (event) {
                        case AccountOpened opened -> { /* ... */ }
                        case MoneyDeposited deposited -> { /* ... */ }
                    }
                    return MessageStream.empty();
                },
                config.getComponent(MessageTypeResolver.class),
                config.getComponent(EventConverter.class)
        );
        return SimpleEventHandlingComponent.create("account-projection")
                                           .subscribe(handler.supportedEvents(), handler);
    }
    // end::sealed-declarative-handler[]
}
