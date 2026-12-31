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

package org.axonframework.messaging.eventhandling;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating the {@link SealedTypeEventHandler}.
 *
 * @author Mateusz Nowak
 */
class SealedTypeEventHandlerTest {

    private static final ClassBasedMessageTypeResolver RESOLVER = new ClassBasedMessageTypeResolver();
    private static final EventConverter CONVERTER = new DelegatingEventConverter(new JacksonConverter());

    private final List<AccountEvent> handled = new ArrayList<>();
    private final SealedTypeEventHandler<AccountEvent> testSubject = new SealedTypeEventHandler<>(
            AccountEvent.class,
            (event, context) -> {
                handled.add(event);
                return MessageStream.empty();
            },
            RESOLVER,
            CONVERTER
    );

    @Test
    void handlesEachSubtypeByNameWhenSubscribedToASimpleComponent() {
        // given
        SimpleEventHandlingComponent component =
                SimpleEventHandlingComponent.create("accounts").subscribe(testSubject.supportedEvents(), testSubject);

        // when
        handle(component, jsonEvent(AccountOpened.class, Map.of("owner", "alice")));
        handle(component, jsonEvent(MoneyDeposited.class, Map.of("amount", 40)));

        // then
        assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                nameOf(AccountEvent.class), nameOf(AccountOpened.class), nameOf(MoneyDeposited.class)
        );
        assertThat(handled).containsExactly(new AccountOpened("alice"), new MoneyDeposited(40));
    }

    @Test
    void receivesSubtypesThatShareTheNameOfTheSealedTypeAsTheSealedType() {
        // given
        SealedTypeEventHandler<AccountEvent> oneName = new SealedTypeEventHandler<>(
                AccountEvent.class,
                (event, context) -> {
                    handled.add(event);
                    return MessageStream.empty();
                },
                type -> RESOLVER.resolve(AccountEvent.class),
                CONVERTER
        );
        EventMessage opened = asEventMessage(
                new GenericMessage(new MessageType(nameOf(AccountEvent.class)), new AccountOpened("alice"))
        );

        // when
        oneName.handle(opened, StubProcessingContext.forMessage(opened));

        // then
        assertThat(oneName.supportedEvents()).containsExactly(nameOf(AccountEvent.class));
        assertThat(handled).containsExactly(new AccountOpened("alice"));
    }

    @Test
    void failsForAnEventOfAnotherName() {
        // given
        EventMessage other = jsonEvent(Open.class, Map.of("owner", "alice"));

        // when
        MessageStream.Empty<Message> result = testSubject.handle(other, StubProcessingContext.forMessage(other));

        // then
        assertThat(result.error()).containsInstanceOf(NoHandlerForEventException.class);
        assertThat(handled).isEmpty();
    }

    @Nested
    class Rejecting {

        private static final BiFunction<Object, ProcessingContext, MessageStream.Empty<Message>> HANDLER =
                (event, context) -> MessageStream.empty();

        @Test
        void aTypeThatIsNotSealed() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEventHandler<>(MoneyDeposited.class, HANDLER, RESOLVER, CONVERTER))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("not a sealed type");
        }

        @Test
        void aHierarchyWithAnOpenBranch() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEventHandler<>(Open.class, HANDLER, RESOLVER, CONVERTER))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(Wide.class.getName());
        }

        @Test
        void twoSubtypesResolvingToTheSameName() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEventHandler<>(
                    AccountEvent.class,
                    HANDLER,
                    type -> RESOLVER.resolve(type == AccountEvent.class ? type : AccountOpened.class),
                    CONVERTER
            )).isInstanceOf(AxonConfigurationException.class)
              .hasMessageContaining(nameOf(AccountOpened.class).fullName());
        }

        @Test
        void missingArguments() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEventHandler<>(null, HANDLER, RESOLVER, CONVERTER))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new SealedTypeEventHandler<>(AccountEvent.class, null, RESOLVER, CONVERTER))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new SealedTypeEventHandler<>(AccountEvent.class, HANDLER, null, CONVERTER))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new SealedTypeEventHandler<>(AccountEvent.class, HANDLER, RESOLVER, null))
                    .isInstanceOf(NullPointerException.class);
        }
    }

    private static QualifiedName nameOf(Class<?> type) {
        return RESOLVER.resolveOrThrow(type).qualifiedName();
    }

    private static EventMessage jsonEvent(Class<?> type, Map<String, Object> payload) {
        return asEventMessage(new GenericMessage(new MessageType(nameOf(type)), payload));
    }

    private static void handle(SimpleEventHandlingComponent component, EventMessage event) {
        assertThat(component.handle(event, StubProcessingContext.forMessage(event)).error()).isEmpty();
    }

    sealed interface AccountEvent permits AccountOpened, MoneyDeposited {

    }

    record AccountOpened(String owner) implements AccountEvent {

    }

    record MoneyDeposited(int amount) implements AccountEvent {

    }

    sealed interface Open permits Wide {

    }

    non-sealed interface Wide extends Open {

    }
}
