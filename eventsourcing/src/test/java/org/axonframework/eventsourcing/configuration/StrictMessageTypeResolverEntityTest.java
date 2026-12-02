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

package org.axonframework.eventsourcing.configuration;

import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.NamespaceMessageTypeResolver;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StrictMessageTypeResolverEntityTest {

    @Test
    void reloadsImmutableRoomForSecondBooking() {
        var resolver = NamespaceMessageTypeResolver.namespace("hotel")
                .message(Book.class, "Book", "1")
                .message(BookAgain.class, "BookAgain", "1")
                .message(RoomBooked.class, "RoomBooked", "1")
                .noFallback();
        var configuration = EventSourcingConfigurer.create().componentRegistry(registry -> {
            registry.registerComponent(MessageTypeResolver.class, c -> resolver);
            registry.registerModule(EventSourcedEntityModule.autodetected(String.class, Room.class));
        }).start();
        try {
            var gateway = configuration.getComponent(CommandGateway.class);
            gateway.sendAndWait(new Book("101"));
            gateway.sendAndWait(new BookAgain("101"));
        } finally {
            configuration.shutdown();
        }
    }

    record Book(String roomId) {}

    record BookAgain(@TargetEntityId String roomId) {}

    record RoomBooked(@EventTag(key = "roomId") String roomId) {}

    @EventSourcedEntity(tagKey = "roomId")
    record Room(int bookings) {

        @EntityCreator
        Room() {
            this(0);
        }

        @CommandHandler
        static void handle(Book command, EventAppender appender) {
            appender.append(new RoomBooked(command.roomId()));
        }

        @CommandHandler
        void handle(BookAgain command, EventAppender appender) {
            assertEquals(1, bookings, "Replay should restore the first booking");
            appender.append(new RoomBooked(command.roomId()));
        }

        @EventSourcingHandler
        Room on(RoomBooked event) {
            return new Room(bookings + 1);
        }
    }
}
