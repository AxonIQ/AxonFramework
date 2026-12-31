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

package org.axonframework.messaging.core.annotation;

import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.junit.jupiter.api.*;

import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test class validating the {@link SealedPayloadSplitter} on its own, with a handler annotation that belongs to no kind
 * of message.
 *
 * @author Mateusz Nowak
 */
class SealedPayloadSplitterTest {

    private static final MessageTypeResolver RESOLVER = new ClassBasedMessageTypeResolver();
    private static final String NAME = "NamedHandler.name";
    private static final String ALIAS = "NamedHandler.alias";

    @Nested
    class Splits {

        @Test
        void aSealedPayloadIntoOneHandlerForItselfAndPerConcreteSubtype() {
            // when
            var handlers = split("sealed");

            // then
            assertThat(handlers).extracting(MessageHandlingMember::payloadType)
                                .containsExactly(Shape.class, Circle.class, Square.class, Unit.class);
        }

        @Test
        void aConcreteSealedClassIntoItselfAndItsSubclasses() {
            // when
            var handlers = split("concreteSealed");

            // then
            assertThat(handlers).extracting(MessageHandlingMember::payloadType)
                                .containsExactly(Vehicle.class, Car.class);
        }

        @Test
        void withoutAHandlerForASubtypeThatSharesTheNameOfTheSealedType() {
            // given
            MessageTypeResolver resolver = type -> RESOLVER.resolve(type == Circle.class ? Shape.class : type);

            // when
            var handlers = SealedPayloadSplitter.split(handlersOf("sealed").getFirst(), resolver, NAME, ALIAS);

            // then
            assertThat(handlers).extracting(MessageHandlingMember::payloadType)
                                .containsExactly(Shape.class, Square.class, Unit.class);
        }

        @Test
        void withoutAHandlerForTheSealedTypeWhenItHasNoName() {
            // given
            MessageTypeResolver resolver = type -> type == Shape.class ? Optional.empty() : RESOLVER.resolve(type);

            // when
            var handlers = SealedPayloadSplitter.split(handlersOf("sealed").getFirst(), resolver, NAME, ALIAS);

            // then
            assertThat(handlers).extracting(MessageHandlingMember::payloadType)
                                .containsExactly(Circle.class, Square.class, Unit.class);
        }

        @Test
        void eachOccurrenceOfARepeatedAnnotationOnItsOwn() {
            // given
            var occurrences = handlersOf("repeated");

            // when / then
            assertThat(occurrences).hasSize(2);
            assertThat(SealedPayloadSplitter.split(occurrences.get(0), RESOLVER, NAME)).hasSize(4);
            assertThat(SealedPayloadSplitter.split(occurrences.get(1), RESOLVER, NAME)).containsExactly(occurrences.get(1));
        }

        @Test
        void intoHandlersThatAcceptOnlyTheirOwnSubtype() {
            // given
            var context = new StubProcessingContext();
            Message circle = new GenericMessage(new MessageType(Circle.class), new Circle());
            Message square = new GenericMessage(new MessageType(Square.class), new Square());

            // when
            var circleHandler = split("sealed").get(1);

            // then
            assertThat(circleHandler.canHandleType(Circle.class)).isTrue();
            assertThat(circleHandler.canHandleType(Square.class)).isFalse();
            assertThat(circleHandler.canHandle(circle, context)).isTrue();
            assertThat(circleHandler.canHandle(square, context)).isFalse();
        }

        @Test
        void intoHandlersThatInvokeAndDescribeTheOriginal() {
            // given
            var original = handlersOf("sealed").getFirst();
            var target = new Handlers();
            var message = new GenericMessage(new MessageType(Square.class), new Square());

            // when
            var squareHandler = SealedPayloadSplitter.split(original, RESOLVER, NAME, ALIAS).get(2);
            squareHandler.handle(message, StubProcessingContext.forMessage(message), target);

            // then
            assertThat(target.handled).isEqualTo(new Square());
            assertThat(squareHandler.signature()).isEqualTo(original.signature());
            assertThat(squareHandler.<String>attribute(NAME)).isEqualTo(original.attribute(NAME));
            assertThat(squareHandler.unwrap(Method.class)).isEqualTo(original.unwrap(Method.class));
        }
    }

    @Nested
    class KeepsWhole {

        @Test
        void aHandlerWithANameInOneOfTheGivenAttributes() {
            assertStaysWhole("named", NAME, ALIAS);
            assertStaysWhole("aliased", NAME, ALIAS);
        }

        @Test
        void aHandlerWithoutAnyOfTheGivenAttributes() {
            assertStaysWhole("sealed", "OtherHandler.name");
            assertStaysWhole("sealed");
        }

        @Test
        void aHandlerWithADeclaredPayloadType() {
            assertStaysWhole("declaredPayloadType", NAME, ALIAS);
        }

        @Test
        void aHandlerWithAnObjectPayload() {
            assertStaysWhole("object", NAME, ALIAS);
        }

        @Test
        void aHandlerWithAPlainOrEnumPayload() {
            assertStaysWhole("plain", NAME, ALIAS);
            assertStaysWhole("enumeration", NAME, ALIAS);
        }

        @Test
        void aGenericPayloadThatIsNotSealed() {
            assertStaysWhole("genericNotSealed", NAME, ALIAS);
        }

        @Test
        void aBridgeMethodAndLeavesTheNarrowerHandlerItForwardsTo() {
            // given
            var methods = Arrays.stream(CircleHandler.class.getDeclaredMethods())
                                .filter(method -> method.getName().equals("on"))
                                .toList();
            var bridge = methods.stream().filter(Method::isBridge).findFirst().orElseThrow();
            var handler = handlersOf(CircleHandler.class, bridge).getFirst();

            // when / then
            assertThat(methods).hasSize(2);
            assertThat(handler.payloadType()).isEqualTo(Shape.class);
            assertThat(SealedPayloadSplitter.split(handler, RESOLVER, NAME, ALIAS)).containsExactly(handler);
        }

        @Test
        void aHandlerThatIsAlreadySplit() {
            // given
            // Vehicle is concrete and sealed, so the handler for Vehicle has a sealed payload type again
            var vehicleHandler = split("concreteSealed").getFirst();

            // when / then
            assertThat(vehicleHandler.payloadType()).isEqualTo(Vehicle.class);
            assertThat(SealedPayloadSplitter.split(vehicleHandler, RESOLVER, NAME, ALIAS)).containsExactly(vehicleHandler);
        }

        private static void assertStaysWhole(String methodName, String... nameAttributes) {
            var handler = handlersOf(methodName).getFirst();

            assertThat(SealedPayloadSplitter.split(handler, RESOLVER, nameAttributes)).containsExactly(handler);
        }
    }

    @Nested
    class Rejects {

        @Test
        void aSealedTypeWithASubtypeThatIsNeitherSealedNorFinal() {
            assertThatThrownBy(() -> split("open"))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("open(" + OpenShape.class.getName() + ")")
                    .hasMessageContaining(LooseShape.class.getName())
                    .hasMessageContaining("separate handlers");
        }

        @Test
        void aSealedTypeWithATypeArgumentThatNotEverySubtypeMayFit() {
            assertThatThrownBy(() -> split("typeArgument"))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("typeArgument(" + Value.class.getName() + "<java.lang.String>)")
                    .hasMessageContaining("unbounded wildcards");
        }

        @Test
        void twoSubtypesWithOneNameNamingTheHandler() {
            // given
            MessageTypeResolver resolver = type -> RESOLVER.resolve(type == Circle.class ? Square.class : type);
            var handler = handlersOf("sealed").getFirst();

            // when / then
            assertThatThrownBy(() -> SealedPayloadSplitter.split(handler, resolver, NAME, ALIAS))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("sealed(" + Shape.class.getName() + ")")
                    .hasMessageContaining("[" + Circle.class.getName() + "] and [" + Square.class.getName() + "]")
                    .hasMessageContaining("distinct name");
        }

        @Test
        void neitherOfThemWhenTheHandlerDeclaresAName() {
            assertThat(split("namedOpen")).hasSize(1);
            assertThat(split("namedTypeArgument")).hasSize(1);
        }
    }

    private static List<MessageHandlingMember<Handlers>> split(String methodName) {
        return SealedPayloadSplitter.split(handlersOf(methodName).getFirst(), RESOLVER, NAME, ALIAS);
    }

    private static List<MessageHandlingMember<Handlers>> handlersOf(String methodName) {
        Method method = Arrays.stream(Handlers.class.getDeclaredMethods())
                              .filter(candidate -> candidate.getName().equals(methodName))
                              .findFirst()
                              .orElseThrow();
        return handlersOf(Handlers.class, method);
    }

    private static <T> List<MessageHandlingMember<T>> handlersOf(Class<T> declaringType, Method method) {
        return new AnnotatedMessageHandlingMemberDefinition().createHandlers(
                declaringType,
                method,
                ClasspathParameterResolverFactory.forClass(declaringType),
                result -> MessageStream.empty()
        );
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(NamedHandlers.class)
    @MessageHandler
    @HasHandlerAttributes
    @interface NamedHandler {

        String name() default "";

        String alias() default "";

        Class<?> payloadType() default Object.class;
    }

    @Retention(RetentionPolicy.RUNTIME)
    @interface NamedHandlers {

        NamedHandler[] value();
    }

    sealed interface Shape permits Circle, Square, Unit {

    }

    record Circle() implements Shape {

    }

    record Square() implements Shape {

    }

    enum Unit implements Shape {
        INSTANCE
    }

    static sealed class Vehicle permits Car {

    }

    static final class Car extends Vehicle {

    }

    sealed interface OpenShape permits LooseShape {

    }

    non-sealed interface LooseShape extends OpenShape {

    }

    sealed interface Value<T> permits Text {

    }

    record Text() implements Value<String> {

    }

    abstract static class GenericHandler<S extends Shape> {

        @NamedHandler
        abstract void on(S shape);
    }

    static class CircleHandler extends GenericHandler<Circle> {

        @NamedHandler
        @Override
        void on(Circle shape) {
            // Unimportant
        }
    }

    @SuppressWarnings("unused")
    static class Handlers {

        private Object handled;

        @NamedHandler
        void sealed(Shape payload) {
            handled = payload;
        }

        @NamedHandler
        void concreteSealed(Vehicle payload) {
            // Unimportant
        }

        @NamedHandler(name = "shape")
        void named(Shape payload) {
            // Unimportant
        }

        @NamedHandler(alias = "shape")
        void aliased(Shape payload) {
            // Unimportant
        }

        @NamedHandler
        @NamedHandler(name = "shape")
        void repeated(Shape payload) {
            // Unimportant
        }

        @NamedHandler(payloadType = Shape.class)
        void declaredPayloadType(Shape payload) {
            // Unimportant
        }

        @NamedHandler
        void object(Object payload) {
            // Unimportant
        }

        @NamedHandler
        void plain(Circle payload) {
            // Unimportant
        }

        @NamedHandler
        void enumeration(Unit payload) {
            // Unimportant
        }

        @NamedHandler
        void genericNotSealed(List<String> payload) {
            // Unimportant
        }

        @NamedHandler
        void open(OpenShape payload) {
            // Unimportant
        }

        @NamedHandler(name = "open")
        void namedOpen(OpenShape payload) {
            // Unimportant
        }

        @NamedHandler
        void typeArgument(Value<String> payload) {
            // Unimportant
        }

        @NamedHandler(name = "text")
        void namedTypeArgument(Value<String> payload) {
            // Unimportant
        }
    }
}
