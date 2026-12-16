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

import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.annotation.AnnotatedMessageHandlingMemberDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.junit.jupiter.api.*;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authorization.method.SecuredAuthorizationManager;
import org.springframework.security.util.SimpleMethodInvocation;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.core.annotation.MessageStreamResolverUtils.resolveToStream;

/**
 * Test class validating that {@link SecuredMessageHandlerDefinition} resolves {@link Secured} the same way Spring
 * Security's own method security does, so that one annotation means the same on a Spring bean method and on an Axon
 * message handler.
 */
class SecuredResolutionSpringSecurityParityTest {

    private static final List<String> CANDIDATE_ROLES = List.of("ROLE_A", "ROLE_B", "ROLE_OTHER");

    @Test
    void classLevelAnnotationOfSubclassDoesNotCoverInheritedHandler() throws Exception {
        assertSameAcceptedRoles(Child.class, Base.class.getDeclaredMethod("handle", String.class), new Child());
    }

    @Test
    void annotationOnGenericInterfaceMethodCoversImplementingHandler() throws Exception {
        assertSameAcceptedRoles(GenericImpl.class,
                                GenericImpl.class.getDeclaredMethod("handle", String.class),
                                new GenericImpl());
    }

    @Test
    void competingInterfaceAnnotations() throws Exception {
        Method method = ImplementsBoth.class.getDeclaredMethod("handle", String.class);
        List<String> axon = axonAcceptedRoles(ImplementsBoth.class, method, new ImplementsBoth());
        String spring;
        try {
            spring = springAcceptedRoles(method, new ImplementsBoth()).toString();
        } catch (RuntimeException e) {
            spring = e.getClass().getSimpleName();
        }
        System.out.println("PROBE competing interface annotations: axon accepts " + axon + ", spring -> " + spring);
    }

    private static void assertSameAcceptedRoles(Class<?> type, Method method, Object target) {
        List<String> axon = axonAcceptedRoles(type, method, target);
        List<String> spring = springAcceptedRoles(method, target);
        System.out.println("PROBE " + type.getSimpleName() + ": axon accepts " + axon + ", spring accepts " + spring);
        assertThat(axon).isEqualTo(spring);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<String> axonAcceptedRoles(Class<?> type, Method method, Object target) {
        MessageHandlingMember member = new SecuredMessageHandlerDefinition().wrapHandler(
                new AnnotatedMessageHandlingMemberDefinition().createHandler(
                        type, method, ClasspathParameterResolverFactory.forClass(type),
                        result -> resolveToStream(result, new ClassBasedMessageTypeResolver())
                ).orElseThrow()
        );
        List<String> accepted = new ArrayList<>();
        for (String role : CANDIDATE_ROLES) {
            try {
                member.handle(new GenericCommandMessage(new MessageType("command"), "payload",
                                                        Metadata.with("authorities", role)),
                              new StubProcessingContext(), target);
                accepted.add(role);
            } catch (UnauthorizedMessageException e) {
                // not accepted
            }
        }
        return accepted;
    }

    @SuppressWarnings("deprecation")
    private static List<String> springAcceptedRoles(Method method, Object target) {
        SecuredAuthorizationManager manager = new SecuredAuthorizationManager();
        List<String> accepted = new ArrayList<>();
        for (String role : CANDIDATE_ROLES) {
            var decision = manager.check(() -> new TestingAuthenticationToken("alice", "pw", role),
                                         new SimpleMethodInvocation(target, method));
            if (decision == null || decision.isGranted()) {
                accepted.add(role);
            }
        }
        return accepted;
    }

    static class Base {

        @CommandHandler
        public void handle(String command) {
        }
    }

    @Secured("ROLE_A")
    static class Child extends Base {

    }

    interface GenericHandler<T> {

        @Secured("ROLE_A")
        void handle(T command);
    }

    static class GenericImpl implements GenericHandler<String> {

        @Override
        @CommandHandler
        public void handle(String command) {
        }
    }

    @Secured("ROLE_A")
    interface InterfaceA {

    }

    @Secured("ROLE_B")
    interface InterfaceB {

    }

    static class ImplementsBoth implements InterfaceA, InterfaceB {

        @CommandHandler
        public void handle(String command) {
        }
    }
}
