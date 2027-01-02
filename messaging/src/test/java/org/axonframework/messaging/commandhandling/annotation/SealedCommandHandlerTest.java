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

package org.axonframework.messaging.commandhandling.annotation;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.commandhandling.DuplicateCommandHandlerSubscriptionException;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.commandhandling.SimpleCommandBus;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.annotation.AnnotationMessageTypeResolver;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.UnsupportedHandlerException;
import org.axonframework.messaging.core.conversion.DelegatingMessageConverter;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test class validating that a command handler with a sealed parameter type is subscribed to the name of that type and
 * of every concrete permitted subtype, and receives the payload converted to the type registered for the name of the
 * command.
 *
 * @author Mateusz Nowak
 */
class SealedCommandHandlerTest {

    private static final AnnotationMessageTypeResolver TYPE_RESOLVER = new AnnotationMessageTypeResolver();

    @Nested
    class GivenAHandlerForASealedInterface {

        @Test
        void subscribesToTheNameOfTheSealedTypeAndOfEveryConcreteSubtype() {
            // given
            var handler = new CardHandler();

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedCommands()).containsExactlyInAnyOrder(
                    nameOf(CardCommand.class), nameOf(Charge.class), nameOf(Block.class),
                    nameOf(Refund.class), nameOf(Payout.class)
            );
        }

        @Test
        void handlesEverySubtypeAndReturnsTheResultOfTheHandler() {
            // given
            var component = componentFor(new CardHandler());

            // when / then
            assertThat(send(component, new Charge("c1", 5))).isEqualTo("charged c1 by 5");
            assertThat(send(component, new Block("c2"))).isEqualTo("blocked c2");
            assertThat(send(component, new Refund("c3"))).isEqualTo("paid Refund[cardId=c3]");
            assertThat(send(component, new Payout("c4"))).isEqualTo("paid Payout[cardId=c4]");
        }

        static Stream<Object> serializedCharges() {
            return Stream.of(
                    "{\"cardId\":\"c1\",\"amount\":5}".getBytes(StandardCharsets.UTF_8),
                    Map.of("cardId", "c1", "amount", 5)
            );
        }

        @ParameterizedTest
        @MethodSource("serializedCharges")
        void convertsASerializedPayloadToTheSubtypeRegisteredForItsName(Object payload) {
            // given
            var component = componentFor(new CardHandler());

            // when
            var result = send(component, nameOf(Charge.class), payload);

            // then
            assertThat(result).isEqualTo("charged c1 by 5");
        }

        @Test
        void handlesACommandSentUnderTheNameOfTheSealedType() {
            // given
            var component = componentFor(new CardHandler());

            // when
            var result = send(component, nameOf(CardCommand.class), Map.of("type", "block", "cardId", "c1"));

            // then
            assertThat(result).isEqualTo("blocked c1");
        }
    }

    @Nested
    class GivenADeclaredCommandName {

        @Test
        void keepsTheDeclaredNameOnly() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler(commandName = "x")
                String handle(CardCommand command) {
                    return command.cardId();
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedCommands()).containsExactly(new QualifiedName("x"));
            assertThat(send(component, new QualifiedName("x"), Map.of("type", "block", "cardId", "c1")))
                    .isEqualTo("c1");
        }
    }

    @Nested
    class GivenADeclaredCommandNameOnAFamilyThatCannotBeSplit {

        @Test
        void keepsTheDeclaredNameOnly() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler(commandName = "x")
                void handle(LooseFamily command) {
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedCommands()).containsExactly(new QualifiedName("x"));
        }
    }

    @Nested
    class GivenAParameterThatIsNotSealed {

        @Test
        void subscribesToTheNameOfTheParameterTypeOnly() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler
                void handle(OpenInterface command) {
                }

                @SuppressWarnings("unused")
                @CommandHandler
                void handle(OpenAbstractClass command) {
                }

                @SuppressWarnings("unused")
                @CommandHandler
                void handle(OpenRecord command) {
                }

                @SuppressWarnings("unused")
                @CommandHandler
                void handle(EnumWithConstantBodies command) {
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedCommands()).containsExactlyInAnyOrder(
                    nameOf(OpenInterface.class), nameOf(OpenAbstractClass.class),
                    nameOf(OpenRecord.class), nameOf(EnumWithConstantBodies.class)
            );
        }
    }

    @Nested
    class GivenSeveralHandlersForOneCommand {

        static Stream<Arguments> handlersThatShareACommand() {
            return Stream.of(
                    Arguments.of(Named.of("a handler for one subtype", new Object() {
                        @SuppressWarnings("unused")
                        @CommandHandler
                        void family(CardCommand command) {
                        }

                        @SuppressWarnings("unused")
                        @CommandHandler
                        void single(Charge command) {
                        }
                    })),
                    Arguments.of(Named.of("a handler that declares the name of a subtype", new Object() {
                        @SuppressWarnings("unused")
                        @CommandHandler
                        void family(TransferCommand command) {
                        }

                        @SuppressWarnings("unused")
                        @CommandHandler(commandName = "bank.Transfer")
                        void raw(Object command) {
                        }
                    })),
                    Arguments.of(Named.of("a handler for a nested sealed type", new Object() {
                        @SuppressWarnings("unused")
                        @CommandHandler
                        void family(CardCommand command) {
                        }

                        @SuppressWarnings("unused")
                        @CommandHandler
                        void payments(PaymentCommand command) {
                        }
                    })),
                    Arguments.of(Named.of("a handler for an unrelated sealed type", new Object() {
                        @SuppressWarnings("unused")
                        @CommandHandler
                        void first(LeftFamily command) {
                        }

                        @SuppressWarnings("unused")
                        @CommandHandler
                        void second(RightFamily command) {
                        }
                    })),
                    Arguments.of(Named.of("a handler for the same sealed type", new Object() {
                        @SuppressWarnings("unused")
                        @CommandHandler
                        void first(CardCommand command) {
                        }

                        @SuppressWarnings("unused")
                        @CommandHandler
                        void second(CardCommand command) {
                        }
                    }))
            );
        }

        @ParameterizedTest
        @MethodSource("handlersThatShareACommand")
        void rejectsASealedHandlerNextTo(Object handler) {
            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(DuplicateCommandHandlerSubscriptionException.class);
        }

        @Test
        void rejectsTwoHandlersDeclaringTheSameName() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler(commandName = "x")
                void first(OpenRecord command) {
                }

                @SuppressWarnings("unused")
                @CommandHandler(commandName = "x")
                void second(OpenRecord command) {
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(DuplicateCommandHandlerSubscriptionException.class);
        }
    }

    @Nested
    class GivenSeveralComponentsForOneCommand {

        @Test
        void rejectsAComponentForOneSubtypeNextToAComponentForTheSealedType() {
            // given
            var bus = new SimpleCommandBus(UnitOfWorkTestUtils.SIMPLE_FACTORY);
            var family = componentFor(new CardHandler());
            var single = componentFor(new Object() {
                @SuppressWarnings("unused")
                @CommandHandler
                String single(Charge command) {
                    return "single";
                }
            });

            // when / then
            assertThatThrownBy(() -> bus.subscribe(family).subscribe(single))
                    .isInstanceOf(DuplicateCommandHandlerSubscriptionException.class);
        }
    }

    @Nested
    class GivenSubtypesWithACommandAnnotation {

        @Test
        void usesTheNameAndNamespaceOfTheCommandAnnotation() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler
                String handle(AnnotatedCommand command) {
                    return command.toString();
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedCommands()).containsExactlyInAnyOrder(
                    nameOf(AnnotatedCommand.class),
                    new QualifiedName(Renamed.class.getPackageName(), "NewName"),
                    new QualifiedName("cards", "Moved")
            );
            assertThat(send(component, new QualifiedName("cards", "Moved"), Map.of("cardId", "c1")))
                    .isEqualTo("Moved[cardId=c1]");
        }
    }

    @Nested
    class GivenASealedTypeThatCannotBeSplit {

        @Test
        void rejectsANonSealedSubtype() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler
                void handle(LooseFamily command) {
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("handle(" + LooseFamily.class.getName() + ")");
        }

        @Test
        void rejectsTwoSubtypesWithTheSameName() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler
                void handle(SameNameFamily command) {
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("handle(" + SameNameFamily.class.getName() + ")")
                    .hasMessageContaining("cards.Same");
        }

        @Test
        void rejectsANarrowingTypeArgument() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @CommandHandler
                void handle(GenericFamily<String> command) {
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("handle(" + GenericFamily.class.getName() + "<java.lang.String>)");
        }
    }

    private static QualifiedName nameOf(Class<?> type) {
        return TYPE_RESOLVER.resolveOrThrow(type).qualifiedName();
    }

    private static AnnotatedCommandHandlingComponent<?> componentFor(Object handler) {
        return new AnnotatedCommandHandlingComponent<>(
                handler,
                ClasspathParameterResolverFactory.forClass(handler.getClass()),
                ClasspathHandlerDefinition.forClass(handler.getClass()),
                TYPE_RESOLVER,
                new DelegatingMessageConverter(new JacksonConverter())
        );
    }

    private static Object send(AnnotatedCommandHandlingComponent<?> component, Object command) {
        return send(component, nameOf(command.getClass()), command);
    }

    private static Object send(AnnotatedCommandHandlingComponent<?> component, QualifiedName name, Object payload) {
        var command = new GenericCommandMessage(new MessageType(name), payload);
        return component.handle(command, StubProcessingContext.forMessage(command))
                        .asCompletableFuture()
                        .join()
                        .message()
                        .payload();
    }

    static class CardHandler {

        @CommandHandler
        String handle(CardCommand command) {
            return switch (command) {
                case Charge charge -> "charged " + charge.cardId() + " by " + charge.amount();
                case Block block -> "blocked " + block.cardId();
                case PaymentCommand payment -> "paid " + payment;
            };
        }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes(@JsonSubTypes.Type(value = Block.class, name = "block"))
    sealed interface CardCommand permits Charge, Block, PaymentCommand {

        String cardId();
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NONE)
    record Charge(String cardId, int amount) implements CardCommand {

    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NONE)
    record Block(String cardId) implements CardCommand {

    }

    sealed interface PaymentCommand extends CardCommand permits Refund, Payout {

    }

    record Refund(String cardId) implements PaymentCommand {

    }

    record Payout(String cardId) implements PaymentCommand {

    }

    sealed interface TransferCommand permits MoneyTransfer {

    }

    @Command(namespace = "bank", name = "Transfer")
    record MoneyTransfer(String cardId) implements TransferCommand {

    }

    sealed interface LeftFamily permits Shared {

    }

    sealed interface RightFamily permits Shared {

    }

    record Shared(String cardId) implements LeftFamily, RightFamily {

    }

    interface OpenInterface {

    }

    abstract static class OpenAbstractClass {

    }

    record OpenRecord(String id) {

    }

    enum EnumWithConstantBodies {
        PLAIN,
        WITH_BODY {
            @Override
            public String toString() {
                return "body";
            }
        }
    }

    sealed interface AnnotatedCommand permits Renamed, Moved {

    }

    @Command(name = "NewName")
    record Renamed(String cardId) implements AnnotatedCommand {

    }

    @Command(namespace = "cards")
    record Moved(String cardId) implements AnnotatedCommand {

    }

    sealed interface LooseFamily permits Loose {

    }

    non-sealed interface Loose extends LooseFamily {

    }

    sealed interface SameNameFamily permits SameNameOne, SameNameTwo {

    }

    @Command(namespace = "cards", name = "Same")
    record SameNameOne() implements SameNameFamily {

    }

    @Command(namespace = "cards", name = "Same")
    record SameNameTwo() implements SameNameFamily {

    }

    sealed interface GenericFamily<T> permits TextCommand, NumberCommand {

    }

    record TextCommand(String value) implements GenericFamily<String> {

    }

    record NumberCommand(Integer value) implements GenericFamily<Integer> {

    }
}
