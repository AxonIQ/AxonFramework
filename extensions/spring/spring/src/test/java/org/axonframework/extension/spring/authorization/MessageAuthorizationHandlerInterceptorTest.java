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
import org.axonframework.messaging.core.MessageHandlerInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.junit.jupiter.api.*;
import org.springframework.security.access.annotation.Secured;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating the {@link MessageAuthorizationHandlerInterceptor}.
 */
class MessageAuthorizationHandlerInterceptorTest {

    private final MessageAuthorizationHandlerInterceptor<CommandMessage> testSubject =
            new MessageAuthorizationHandlerInterceptor<>();

    @Test
    void rejectsSecuredPayloadWithoutAuthorities() {
        // given
        CommandMessage message = new GenericCommandMessage(new MessageType(DeleteAccount.class),
                                                           new DeleteAccount("account-1"));

        // when
        boolean proceeded = intercept(message);

        // then
        assertThat(proceeded).isFalse();
    }

    @Test
    void serializedPayloadOfSecuredTypeIsNotChecked() {
        // given a message as it arrives from a distributed bus, before its payload is converted
        CommandMessage message = new GenericCommandMessage(
                new MessageType(DeleteAccount.class),
                "{\"accountId\":\"account-1\"}".getBytes(StandardCharsets.UTF_8)
        );

        // when
        boolean proceeded = intercept(message);

        // then the interceptor only looks at the payload class, which is byte[] here
        System.out.println("PROBE serialized DeleteAccount without authorities proceeded: " + proceeded);
        assertThat(proceeded).isTrue();
    }

    private boolean intercept(CommandMessage message) {
        AtomicBoolean proceeded = new AtomicBoolean();
        MessageHandlerInterceptorChain<CommandMessage> chain = (msg, ctx) -> {
            proceeded.set(true);
            return MessageStream.empty();
        };
        testSubject.interceptOnHandle(message, new StubProcessingContext(), chain);
        return proceeded.get();
    }

    @Secured("ROLE_ADMIN")
    record DeleteAccount(String accountId) {

    }
}
