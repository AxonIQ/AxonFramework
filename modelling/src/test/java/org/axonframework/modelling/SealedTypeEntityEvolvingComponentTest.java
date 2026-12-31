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

package org.axonframework.modelling;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.MessageTypeNotResolvedException;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.junit.jupiter.api.*;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating the {@link SealedTypeEntityEvolvingComponent}.
 *
 * @author Mateusz Nowak
 */
class SealedTypeEntityEvolvingComponentTest {


    private static final ClassBasedMessageTypeResolver RESOLVER = new ClassBasedMessageTypeResolver();
    private static final EventConverter CONVERTER = new DelegatingEventConverter(new JacksonConverter());

    sealed interface AccountEvent permits AccountOpened, MoneyDeposited {

    }

    record AccountOpened(String owner) implements AccountEvent {

    }

    record MoneyDeposited(int amount) implements AccountEvent {

    }

    record Account(String owner, int balance) {

        Account evolve(AccountEvent event) {
            return switch (event) {
                case AccountOpened opened -> new Account(opened.owner(), balance);
                case MoneyDeposited deposited -> new Account(owner, balance + deposited.amount());
            };
        }
    }

    private static QualifiedName nameOf(Class<?> type) {
        return RESOLVER.resolveOrThrow(type).qualifiedName();
    }

    private static EventMessage jsonEvent(Class<?> type, Map<String, Object> payload) {
        return asEventMessage(new GenericMessage(new MessageType(nameOf(type)), payload));
    }

    @Nested
    class Evolving {

        private final SealedTypeEntityEvolvingComponent<Account, AccountEvent> testSubject =
                new SealedTypeEntityEvolvingComponent<>(AccountEvent.class, Account::evolve, RESOLVER, CONVERTER);

        @Test
        void evolvesForEachSubtypeByNameFromAJsonPayload() {
            // given
            EventMessage opened = jsonEvent(AccountOpened.class, Map.of("owner", "alice"));
            EventMessage deposited = jsonEvent(MoneyDeposited.class, Map.of("amount", 40));

            // when
            Account account = testSubject.evolve(
                    new Account(null, 0), opened, StubProcessingContext.forMessage(opened)
            );
            account = testSubject.evolve(account, deposited, StubProcessingContext.forMessage(deposited));

            // then
            assertThat(account).isEqualTo(new Account("alice", 40));
        }

        @Test
        void passesNullWhileTheEntityDoesNotExistYet() {
            // given
            SealedTypeEntityEvolvingComponent<Account, AccountEvent> creating = new SealedTypeEntityEvolvingComponent<>(
                    AccountEvent.class,
                    (account, event) -> switch (event) {
                        case AccountOpened opened when account == null -> new Account(opened.owner(), 0);
                        default -> account;
                    },
                    RESOLVER,
                    CONVERTER
            );
            EventMessage opened = jsonEvent(AccountOpened.class, Map.of("owner", "alice"));
            EventMessage deposited = jsonEvent(MoneyDeposited.class, Map.of("amount", 40));

            // when / then
            assertThat(creating.evolve(null, deposited, StubProcessingContext.forMessage(deposited))).isNull();
            assertThat(creating.evolve(null, opened, StubProcessingContext.forMessage(opened)))
                    .isEqualTo(new Account("alice", 0));
        }

        @Test
        void supportedEventsAreTheNamesOfTheSealedTypeAndItsSubtypes() {
            // then
            assertThat(testSubject.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(AccountEvent.class), nameOf(AccountOpened.class), nameOf(MoneyDeposited.class)
            );
        }

        @Test
        void leavesTheEntityUnchangedForAnEventOfAnotherName() {
            // given
            Account account = new Account("alice", 40);
            EventMessage other = jsonEvent(Account.class, Map.of("owner", "bob", "balance", 0));

            // when
            Account result = testSubject.evolve(account, other, StubProcessingContext.forMessage(other));

            // then
            assertThat(result).isSameAs(account);
        }
    }

    @Nested
    class GivenADiamondHierarchy {

        sealed interface LedgerEvent permits Credit, Audited {

        }

        sealed interface Credit extends LedgerEvent permits Refunded {

        }

        sealed interface Audited extends LedgerEvent permits Refunded {

        }

        record Refunded(int amount) implements Credit, Audited {

        }

        @Test
        void evolvesForATypePermittedThroughTwoSealedBranches() {
            // given
            var testSubject = new SealedTypeEntityEvolvingComponent<>(
                    LedgerEvent.class,
                    (Account account, LedgerEvent event) -> switch (event) {
                        case Refunded refunded -> new Account(account.owner(), account.balance() + refunded.amount());
                    },
                    RESOLVER, CONVERTER
            );
            EventMessage refunded = jsonEvent(Refunded.class, Map.of("amount", 7));

            // when
            Account result = testSubject.evolve(
                    new Account("alice", 0), refunded, StubProcessingContext.forMessage(refunded)
            );

            // then
            assertThat(testSubject.supportedEvents())
                    .containsExactlyInAnyOrder(nameOf(LedgerEvent.class), nameOf(Refunded.class));
            assertThat(result).isEqualTo(new Account("alice", 7));
        }
    }

    @Nested
    class GivenAnAbstractSealedClass {

        abstract static sealed class Movement permits Inflow, Outflow {

        }

        static final class Inflow extends Movement {

            public int amount;
        }

        static final class Outflow extends Movement {

            public int amount;
        }

        @Test
        void evolvesForEachConcreteSubclassOfAnAbstractClass() {
            // given
            SealedTypeEntityEvolvingComponent<Account, Movement> testSubject = new SealedTypeEntityEvolvingComponent<>(
                    Movement.class,
                    (Account account, Movement event) -> switch (event) {
                        case Inflow in -> new Account(account.owner(), account.balance() + in.amount);
                        case Outflow out -> new Account(account.owner(), account.balance() - out.amount);
                    },
                    RESOLVER, CONVERTER
            );
            EventMessage inflow = jsonEvent(Inflow.class, Map.of("amount", 10));
            EventMessage outflow = jsonEvent(Outflow.class, Map.of("amount", 3));

            // when
            Account account = testSubject.evolve(
                    new Account("alice", 0), inflow, StubProcessingContext.forMessage(inflow)
            );
            account = testSubject.evolve(account, outflow, StubProcessingContext.forMessage(outflow));

            // then
            assertThat(testSubject.supportedEvents())
                    .containsExactlyInAnyOrder(nameOf(Movement.class), nameOf(Inflow.class), nameOf(Outflow.class));
            assertThat(account).isEqualTo(new Account("alice", 7));
        }
    }

    @Nested
    class Rejecting {

        sealed interface Clashing permits First.Created, Second.Created {

        }

        static final class First {

            record Created() implements Clashing {

            }
        }

        static final class Second {

            record Created() implements Clashing {

            }
        }

        sealed interface Open permits Closed, Wide {

        }

        record Closed() implements Open {

        }

        non-sealed interface Wide extends Open {

        }

        @Test
        void aTypeThatIsNotSealed() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, MoneyDeposited>(
                    MoneyDeposited.class, (account, event) -> account, RESOLVER, CONVERTER
            )).isInstanceOf(IllegalArgumentException.class)
              .hasMessageContaining(MoneyDeposited.class.getName());
        }

        enum Color {
            RED,
            GREEN {
                @Override
                public String toString() {
                    return "green";
                }
            }
        }

        @Test
        void anEnumWithConstantBodies() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, Color>(
                    Color.class, (account, event) -> account, RESOLVER, CONVERTER
            )).isInstanceOf(IllegalArgumentException.class)
              .hasMessageContaining("not a sealed type");
        }

        @Test
        void aHierarchyWithAnOpenBranch() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, Open>(
                    Open.class, (account, event) -> account, RESOLVER, CONVERTER
            )).isInstanceOf(IllegalArgumentException.class)
              .hasMessageContaining(Wide.class.getName())
              .hasMessageContaining("Make it sealed or final");
        }

        @Test
        void twoSubtypesResolvingToTheSameName() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, Clashing>(
                    Clashing.class, (account, event) -> account, RESOLVER, CONVERTER
            )).isInstanceOf(AxonConfigurationException.class)
              .hasMessageContaining(nameOf(First.Created.class).fullName())
              .hasMessageContaining("Give each type a distinct name");
        }

        @Test
        void aSubtypeTheResolverCannotName() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, AccountEvent>(
                    AccountEvent.class, Account::evolve, type -> Optional.empty(), CONVERTER
            )).isInstanceOf(MessageTypeNotResolvedException.class);
        }

        @Test
        void nullSealedType() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, AccountEvent>(
                    null, Account::evolve, RESOLVER, CONVERTER
            )).isInstanceOf(NullPointerException.class);
        }

        @Test
        void nullEvolver() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, AccountEvent>(
                    AccountEvent.class, null, RESOLVER, CONVERTER
            )).isInstanceOf(NullPointerException.class);
        }

        @Test
        void nullMessageTypeResolver() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, AccountEvent>(
                    AccountEvent.class, Account::evolve, null, CONVERTER
            )).isInstanceOf(NullPointerException.class);
        }

        @Test
        void nullEventConverter() {
            // when / then
            assertThatThrownBy(() -> new SealedTypeEntityEvolvingComponent<Account, AccountEvent>(
                    AccountEvent.class, Account::evolve, RESOLVER, null
            )).isInstanceOf(NullPointerException.class);
        }
    }
}
