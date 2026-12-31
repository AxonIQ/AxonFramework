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
package org.axonframework.extension.spring.authorization;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.FutureUtils;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.messaging.core.interception.annotation.MessageHandlerInterceptor;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.annotation.AnnotatedMessageHandlingMemberDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.junit.jupiter.api.*;
import org.springframework.security.access.annotation.Secured;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.messaging.core.annotation.MessageStreamResolverUtils.resolveToStream;

/**
 * Test class validating the {@link SecuredMessageHandlerDefinition}.
 */
class SecuredMessageHandlerDefinitionTest {

    private final SecuredMessageHandlerDefinition testSubject = new SecuredMessageHandlerDefinition();

    @Nested
    class MethodLevel {

        @Test
        void rejectsMessageWithoutRequiredAuthority() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(MethodSecured.class, "handle"));

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(
                    message("ROLE_USER"),
                    new StubProcessingContext(),
                    new MethodSecured())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void failsTheReturnedStreamInsteadOfThrowingForUnauthorizedMessage() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(MethodSecured.class, "handle"));

            // when
            var result = handler.handle(message("ROLE_USER"), new StubProcessingContext(), new MethodSecured());

            // then
            assertThatThrownBy(() -> resolve(result)).isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void failsTheReturnedStreamForMessageWithoutAuthoritiesMetadata() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(MethodSecured.class, "handle"));
            var message = new GenericCommandMessage(new MessageType("command"), "payload");

            // when
            var result = handler.handle(message, new StubProcessingContext(), new MethodSecured());

            // then
            assertThatThrownBy(() -> resolve(result)).isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void acceptsMessageWithRequiredAuthority() throws NoSuchMethodException {
            // given
            var target = new MethodSecured();
            var handler = testSubject.wrapHandler(handler(MethodSecured.class, "handle"));

            // when
            handler.handle(message("ROLE_USER,ROLE_ADMIN"), new StubProcessingContext(), target).first()
                   .asCompletableFuture()
                   .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();

            // then
            assertThat(target.invocations).isEqualTo(1);
        }

        @Test
        void leavesUnsecuredHandlerUntouched() throws NoSuchMethodException {
            // given
            var original = handler(Unsecured.class, "handle");

            // when
            var result = testSubject.wrapHandler(original);

            // then
            assertThat(result).isSameAs(original);
        }
    }

    @Nested
    class ClassLevel {

        @Test
        void rejectsMessageWithoutRequiredAuthority() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(ClassSecured.class, "handle"));

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(
                    message("ROLE_USER"),
                    new StubProcessingContext(),
                    new ClassSecured())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void rejectsMessageWithoutAuthoritiesMetadata() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(ClassSecured.class, "handle"));
            var message = new GenericCommandMessage(new MessageType("command"), "payload");

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(message, new StubProcessingContext(), new ClassSecured())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void methodLevelAnnotationTakesPrecedenceOverClassLevel() throws NoSuchMethodException {
            // given
            var target = new ClassAndMethodSecured();
            var handler = testSubject.wrapHandler(handler(ClassAndMethodSecured.class, "handle"));

            // when
            handler.handle(message("ROLE_METHOD"), new StubProcessingContext(), target).first().asCompletableFuture()
                   .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();

            // then
            assertThat(target.invocations).isEqualTo(1);
            assertThatThrownBy(() -> resolve(
                    handler.handle(message("ROLE_CLASS"), new StubProcessingContext(), target)))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }
    }

    @Nested
    class EventSourcingHandlers {

        @Test
        void doesNotGuardEventSourcingHandlerOfSecuredClass() throws NoSuchMethodException {
            // given
            var original = handler(ClassSecuredWithEventSourcingHandler.class, "on");

            // when
            var result = testSubject.wrapHandler(original);

            // then events carry the authorities of their publisher, so sourcing must not be guarded
            assertThat(result).isSameAs(original);
        }

        @Test
        void doesNotGuardEventSourcingHandlerWithMethodLevelAnnotation() throws NoSuchMethodException {
            // given
            var original = handler(MethodSecuredEventSourcingHandler.class, "on");

            // when
            var result = testSubject.wrapHandler(original);

            // then
            assertThat(result).isSameAs(original);
        }

        @Test
        void doesNotGuardEventSourcingHandlerWhenEventHandlersAreSecured() throws NoSuchMethodException {
            // given
            var original = handler(ClassSecuredWithEventSourcingHandler.class, "on");

            // when
            var result = new SecuredMessageHandlerDefinition(true).wrapHandler(original);

            // then
            assertThat(result).isSameAs(original);
        }

        @Test
        void stillGuardsCommandHandlerOfSecuredClass() throws NoSuchMethodException {
            // given
            var commandHandler = testSubject.wrapHandler(handler(ClassSecuredWithEventSourcingHandler.class, "handle"));

            // when / then
            assertThatThrownBy(() -> resolve(commandHandler.handle(
                    message("ROLE_USER"), new StubProcessingContext(), new ClassSecuredWithEventSourcingHandler()
            ))).isInstanceOf(UnauthorizedMessageException.class);
        }
    }

    @Nested
    class EventHandlers {

        @Test
        void doesNotGuardEventHandlerOfSecuredClassByDefault() throws NoSuchMethodException {
            // given
            var original = handler(ClassSecuredWithEventSourcingHandler.class, "onEvent");

            // when
            var result = testSubject.wrapHandler(original);

            // then events carry no authorities out of the box
            assertThat(result).isSameAs(original);
        }

        @Test
        void doesNotGuardEventHandlerWithMethodLevelAnnotationByDefault() throws NoSuchMethodException {
            // given
            var original = handler(MethodSecuredEventHandler.class, "onEvent");

            // when
            var result = testSubject.wrapHandler(original);

            // then
            assertThat(result).isSameAs(original);
        }

        @Test
        void guardsEventHandlerOfSecuredClassWhenEnabled() throws NoSuchMethodException {
            // given
            var eventHandler = new SecuredMessageHandlerDefinition(true).wrapHandler(
                    handler(ClassSecuredWithEventSourcingHandler.class, "onEvent")
            );

            // when / then
            assertThatThrownBy(() -> resolve(eventHandler.handle(
                    message("ROLE_USER"), new StubProcessingContext(), new ClassSecuredWithEventSourcingHandler()
            ))).isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void guardsEventHandlerWithMethodLevelAnnotationWhenEnabled() throws NoSuchMethodException {
            // given
            var eventHandler = new SecuredMessageHandlerDefinition(true).wrapHandler(
                    handler(MethodSecuredEventHandler.class, "onEvent")
            );

            // when / then
            assertThatThrownBy(() -> resolve(eventHandler.handle(
                    message("ROLE_USER"), new StubProcessingContext(), new MethodSecuredEventHandler()
            ))).isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void handlesEventWithRequiredAuthorityWhenEnabled() throws NoSuchMethodException {
            // given
            var eventHandler = new SecuredMessageHandlerDefinition(true).wrapHandler(
                    handler(MethodSecuredEventHandler.class, "onEvent")
            );
            var target = new MethodSecuredEventHandler();

            // when
            resolve(eventHandler.handle(message("ROLE_ADMIN"), new StubProcessingContext(), target));

            // then
            assertThat(target.invocations).isEqualTo(1);
        }
    }

    @Nested
    class ResetHandlersAndInterceptors {

        @Test
        void doesNotGuardResetHandlerOfSecuredClass() throws NoSuchMethodException {
            // given
            var original = handler(ClassSecuredWithResetHandlerAndInterceptor.class, "reset");

            // when
            var result = testSubject.wrapHandler(original);

            // then reset messages carry no authorities
            assertThat(result).isSameAs(original);
        }

        @Test
        void doesNotGuardInterceptorOfSecuredClass() throws NoSuchMethodException {
            // given
            var original = handler(ClassSecuredWithResetHandlerAndInterceptor.class, "intercept");

            // when
            var result = testSubject.wrapHandler(original);

            // then
            assertThat(result).isSameAs(original);
        }

        @Test
        void doesNotGuardResetHandlerAndInterceptorWithMethodLevelAnnotation() throws NoSuchMethodException {
            // given
            var resetHandler = handler(MethodSecuredResetHandlerAndInterceptor.class, "reset");
            var interceptor = handler(MethodSecuredResetHandlerAndInterceptor.class, "intercept");

            // when / then
            assertThat(testSubject.wrapHandler(resetHandler)).isSameAs(resetHandler);
            assertThat(testSubject.wrapHandler(interceptor)).isSameAs(interceptor);
        }

        @Test
        void stillGuardsCommandHandlerOfSecuredClass() throws NoSuchMethodException {
            // given
            var commandHandler = testSubject.wrapHandler(
                    handler(ClassSecuredWithResetHandlerAndInterceptor.class, "handle")
            );

            // when / then
            assertThatThrownBy(() -> resolve(commandHandler.handle(
                    message("ROLE_USER"), new StubProcessingContext(), new ClassSecuredWithResetHandlerAndInterceptor()
            ))).isInstanceOf(UnauthorizedMessageException.class);
        }
    }

    @Nested
    class Hierarchy {

        @Test
        void enforcesAnnotationOnSuperClass() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(InheritsClassSecured.class, "handle"));

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(
                    message("ROLE_USER"),
                    new StubProcessingContext(),
                    new InheritsClassSecured())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void enforcesAnnotationOnInterface() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(ImplementsSecuredInterface.class, "handle"));

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(
                    message("ROLE_USER"),
                    new StubProcessingContext(),
                    new ImplementsSecuredInterface())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void rejectsCompetingClassLevelAnnotationsOnInterfaces() throws NoSuchMethodException {
            // given
            var original = handler(ImplementsCompetingSecuredInterfaces.class, "handle");

            // when / then
            assertThatThrownBy(() -> testSubject.wrapHandler(original))
                    .isInstanceOf(AxonConfigurationException.class);
        }

        @Test
        void rejectsCompetingMethodLevelAnnotationsOnInterfaces() throws NoSuchMethodException {
            // given
            var original = handler(ImplementsCompetingSecuredMethodInterfaces.class, "handle");

            // when / then
            assertThatThrownBy(() -> testSubject.wrapHandler(original))
                    .isInstanceOf(AxonConfigurationException.class);
        }

        @Test
        void acceptsIdenticalAnnotationsOnMultipleInterfaces() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(ImplementsAgreeingSecuredInterfaces.class, "handle"));

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(message("ROLE_USER"), new StubProcessingContext(),
                                                    new ImplementsAgreeingSecuredInterfaces())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void enforcesAnnotationOnOverriddenInterfaceMethod() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(ImplementsSecuredMethodInterface.class, "handle"));

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(
                    message("ROLE_USER"),
                    new StubProcessingContext(),
                    new ImplementsSecuredMethodInterface())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }
    }

    @Nested
    class PayloadLevel {

        @Test
        void rejectsMessageWithoutRequiredAuthorityForHandlerDeclaringSecuredPayload() throws NoSuchMethodException {
            // given
            var handler = testSubject.wrapHandler(handler(PayloadSecuredHandler.class, "handle", SecuredPayload.class));

            // when / then
            assertThatThrownBy(() -> resolve(handler.handle(message("ROLE_USER"), new StubProcessingContext(),
                                                    new PayloadSecuredHandler())))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void acceptsMessageWithRequiredAuthorityForHandlerDeclaringSecuredPayload() throws NoSuchMethodException {
            // given
            var target = new PayloadSecuredHandler();
            var handler = testSubject.wrapHandler(handler(PayloadSecuredHandler.class, "handle", SecuredPayload.class));

            // when
            handler.handle(securedMessage("ROLE_ADMIN"), new StubProcessingContext(), target)
                   .first().asCompletableFuture()
                   .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();

            // then
            assertThat(target.invocations).isEqualTo(1);
        }

        @Test
        void leavesHandlerDeclaringAnotherRepresentationUntouched() throws NoSuchMethodException {
            // given
            var original = handler(PayloadSecuredHandler.class, "handleRaw", String.class);

            // when
            var result = testSubject.wrapHandler(original);

            // then the payload class is not part of what this handler declares
            assertThat(result).isSameAs(original);
        }

        @Test
        void payloadLevelAnnotationTakesPrecedenceOverMethodLevel() throws NoSuchMethodException {
            // given
            var target = new PayloadSecuredHandler();
            var handler = testSubject.wrapHandler(handler(PayloadSecuredHandler.class, "handleOverride",
                                                          SecuredPayload.class));

            // when
            handler.handle(securedMessage("ROLE_ADMIN"), new StubProcessingContext(), target)
                   .first().asCompletableFuture()
                   .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();

            // then
            assertThat(target.invocations).isEqualTo(1);
            assertThatThrownBy(() -> resolve(
                    handler.handle(securedMessage("ROLE_METHOD"), new StubProcessingContext(), target)))
                    .isInstanceOf(UnauthorizedMessageException.class);
        }

        @Test
        void doesNotGuardEventSourcingHandlerDeclaringSecuredPayload() throws NoSuchMethodException {
            // given
            var original = handler(PayloadSecuredHandler.class, "source", SecuredPayload.class);

            // when
            var result = testSubject.wrapHandler(original);

            // then
            assertThat(result).isSameAs(original);
        }
    }

    private static void resolve(MessageStream<?> stream) {
        FutureUtils.joinAndUnwrap(stream.first().asCompletableFuture());
    }

    private static Message securedMessage(String authorities) {
        return new GenericCommandMessage(
                new MessageType("command"), new SecuredPayload("value"), Metadata.with("authorities", authorities)
        );
    }

    private static Message message(String authorities) {
        return new GenericCommandMessage(
                new MessageType("command"), "payload", Metadata.with("authorities", authorities)
        );
    }

    private static <T> MessageHandlingMember<T> handler(Class<T> type, String methodName)
            throws NoSuchMethodException {
        return handler(type, methodName, String.class);
    }

    private static <T> MessageHandlingMember<T> handler(Class<T> type, String methodName, Class<?> payloadType)
            throws NoSuchMethodException {
        return new AnnotatedMessageHandlingMemberDefinition().<T>createHandler(
                type,
                type.getDeclaredMethod(methodName, payloadType),
                ClasspathParameterResolverFactory.forClass(type),
                result -> resolveToStream(result, new ClassBasedMessageTypeResolver())
        ).orElseThrow();
    }

    static class Unsecured {

        @CommandHandler
        public void handle(String command) {
        }
    }

    static class MethodSecured {

        int invocations;

        @Secured("ROLE_ADMIN")
        @CommandHandler
        public void handle(String command) {
            invocations++;
        }
    }

    @Secured("ROLE_ADMIN")
    static class ClassSecured {

        @CommandHandler
        public void handle(String command) {
        }
    }

    @Secured("ROLE_ADMIN")
    static class ClassSecuredWithEventSourcingHandler {

        @CommandHandler
        public void handle(String command) {
        }

        @EventHandler
        public void onEvent(String event) {
        }

        @EventSourcingHandler
        public void on(String event) {
        }
    }

    @Secured("ROLE_ADMIN")
    static class ClassSecuredWithResetHandlerAndInterceptor {

        @CommandHandler
        public void handle(String command) {
        }

        @ResetHandler
        public void reset(String message) {
        }

        @MessageHandlerInterceptor
        public void intercept(String message) {
        }
    }

    static class MethodSecuredResetHandlerAndInterceptor {

        @Secured("ROLE_ADMIN")
        @ResetHandler
        public void reset(String message) {
        }

        @Secured("ROLE_ADMIN")
        @MessageHandlerInterceptor
        public void intercept(String message) {
        }
    }

    static class MethodSecuredEventHandler {

        int invocations;

        @Secured("ROLE_ADMIN")
        @EventHandler
        public void onEvent(String event) {
            invocations++;
        }
    }

    static class MethodSecuredEventSourcingHandler {

        @Secured("ROLE_ADMIN")
        @EventSourcingHandler
        public void on(String event) {
        }
    }

    @Secured("ROLE_CLASS")
    static class ClassAndMethodSecured {

        int invocations;

        @Secured("ROLE_METHOD")
        @CommandHandler
        public void handle(String command) {
            invocations++;
        }
    }

    static class InheritsClassSecured extends ClassSecured {

        @Override
        @CommandHandler
        public void handle(String command) {
        }
    }

    @Secured("ROLE_ADMIN")
    interface SecuredInterface {

    }

    static class ImplementsSecuredInterface implements SecuredInterface {

        @CommandHandler
        public void handle(String command) {
        }
    }

    interface SecuredMethodInterface {

        @Secured("ROLE_ADMIN")
        void handle(String command);
    }

    static class ImplementsSecuredMethodInterface implements SecuredMethodInterface {

        @Override
        @CommandHandler
        public void handle(String command) {
        }
    }

    @Secured("ROLE_A")
    interface SecuredInterfaceA {

    }

    @Secured("ROLE_B")
    interface SecuredInterfaceB {

    }

    @Secured("ROLE_A")
    interface SecuredInterfaceAgain {

    }

    static class ImplementsCompetingSecuredInterfaces implements SecuredInterfaceA, SecuredInterfaceB {

        @CommandHandler
        public void handle(String command) {
        }
    }

    static class ImplementsAgreeingSecuredInterfaces implements SecuredInterfaceA, SecuredInterfaceAgain {

        @CommandHandler
        public void handle(String command) {
        }
    }

    interface SecuredMethodInterfaceA {

        @Secured("ROLE_A")
        void handle(String command);
    }

    interface SecuredMethodInterfaceB {

        @Secured("ROLE_B")
        void handle(String command);
    }

    static class ImplementsCompetingSecuredMethodInterfaces
            implements SecuredMethodInterfaceA, SecuredMethodInterfaceB {

        @Override
        @CommandHandler
        public void handle(String command) {
        }
    }

    @Secured("ROLE_ADMIN")
    record SecuredPayload(String value) {

    }

    static class PayloadSecuredHandler {

        int invocations;

        @CommandHandler
        public void handle(SecuredPayload command) {
            invocations++;
        }

        @CommandHandler(commandName = "securedPayload")
        public void handleRaw(String command) {
        }

        @Secured("ROLE_METHOD")
        @CommandHandler
        public void handleOverride(SecuredPayload command) {
            invocations++;
        }

        @EventSourcingHandler
        public void source(SecuredPayload event) {
        }
    }
}
