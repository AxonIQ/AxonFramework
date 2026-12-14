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
package commands.entities.eventsourcedentity.sealed;

import org.axonframework.common.configuration.Configuration;
import org.axonframework.eventsourcing.EventSourcedEntityFactory;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.Tag;
import org.axonframework.modelling.EntityEvolver;
import org.axonframework.modelling.SimpleEntityEvolvingComponent;

class AccountEvolverConfiguration {

    // tag::sealed-declarative-evolver[]
    static EventSourcingConfigurer configure(EventSourcingConfigurer configurer) {
        return configurer.registerEntity(
            EventSourcedEntityModule.declarative(String.class, Account.class)
                .messagingModel((config, model) -> model
                    .entityEvolver(accountEvolver(config))
                    .build())
                .entityFactory(c -> EventSourcedEntityFactory.fromIdentifier(accountId -> new Account(accountId, 0)))
                .criteriaResolver(c -> (id, ctx) -> EventCriteria.havingTags(Tag.of("accountId", id)))
                .build()
        );
    }

    static EntityEvolver<Account> accountEvolver(Configuration config) {
        return SimpleEntityEvolvingComponent.forSealedType(
                AccountEvent.class,
                Account::evolve,
                config.getComponent(MessageTypeResolver.class),
                config.getComponent(EventConverter.class)
        );
    }
    // end::sealed-declarative-evolver[]
}
