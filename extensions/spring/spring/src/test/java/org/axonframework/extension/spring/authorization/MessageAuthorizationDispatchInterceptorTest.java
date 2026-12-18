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

import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.core.MessageDispatchInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.security.Principal;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating the {@link MessageAuthorizationDispatchInterceptor}.
 *
 * @author Steven van Beelen
 */
class MessageAuthorizationDispatchInterceptorTest {

    private MessageAuthorizationDispatchInterceptor<CommandMessage> testSubject =
            new MessageAuthorizationDispatchInterceptor<>();

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void storesAuthenticationNameAndAuthoritiesInMetadata() {
        // given
        testSubject = new MessageAuthorizationDispatchInterceptor<>(true);
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice", "credentials", "ROLE_USER", "ROLE_ADMIN")
        );

        // when
        CommandMessage result = intercept();

        // then
        assertThat(result.metadata().get("username")).isEqualTo("alice");
        assertThat(result.metadata().get("authorities")).isEqualTo("ROLE_USER,ROLE_ADMIN");
    }

    @Test
    void doesNotSerializeThePrincipalIntoMetadata() {
        // given
        testSubject = new MessageAuthorizationDispatchInterceptor<>(true);
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(
                        new RichPrincipal("alice", "secret-bearer-token"),
                        "credentials",
                        "ROLE_USER"
                )
        );

        // when
        CommandMessage result = intercept();

        // then
        assertThat(result.metadata().get("username")).isEqualTo("alice");
        assertThat(result.metadata().values()).noneMatch(value -> value.contains("secret-bearer-token"));
    }

    @Test
    void omitsUsernameByDefault() {
        // given
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice", "credentials", "ROLE_USER", "ROLE_ADMIN")
        );

        // when
        CommandMessage result = intercept();

        // then
        assertThat(result.metadata()).doesNotContainKey("username");
        assertThat(result.metadata().get("authorities")).isEqualTo("ROLE_USER,ROLE_ADMIN");
    }

    @Test
    void omitsUsernameWhenDisabledExplicitly() {
        // given
        testSubject = new MessageAuthorizationDispatchInterceptor<>(false);
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice", "credentials", "ROLE_USER")
        );

        // when
        CommandMessage result = intercept();

        // then
        assertThat(result.metadata()).doesNotContainKey("username");
    }

    @Test
    void storesUsernameWhenEnabledExplicitly() {
        // given
        testSubject = new MessageAuthorizationDispatchInterceptor<>(true);
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice", "credentials", "ROLE_USER")
        );

        // when
        CommandMessage result = intercept();

        // then
        assertThat(result.metadata().get("username")).isEqualTo("alice");
    }

    @Test
    void leavesMessageUntouchedWithoutAuthentication() {
        // when
        CommandMessage result = intercept();

        // then
        assertThat(result.metadata()).doesNotContainKeys("username", "authorities");
    }

    private CommandMessage intercept() {
        CommandMessage message = new GenericCommandMessage(new MessageType("command"), "payload");
        AtomicReference<CommandMessage> proceeded = new AtomicReference<>();
        MessageDispatchInterceptorChain<CommandMessage> chain = (msg, ctx) -> {
            proceeded.set(msg);
            return MessageStream.empty();
        };
        testSubject.interceptOnDispatch(message, null, chain);
        return proceeded.get();
    }

    private record RichPrincipal(String username, String tokenValue) implements Principal {

        @Override
        public String getName() {
            return username;
        }
    }
}
