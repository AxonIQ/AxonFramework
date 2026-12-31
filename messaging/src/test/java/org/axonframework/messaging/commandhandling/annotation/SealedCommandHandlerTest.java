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

import org.axonframework.conversion.PassThroughConverter;
import org.axonframework.messaging.core.ClassBasedMessageTypeResolver;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.conversion.DelegatingMessageConverter;
import org.junit.jupiter.api.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating that a command handler with a sealed parameter type is subscribed to the name of the sealed type
 * itself, and not to the names of its subtypes.
 *
 * @author Mateusz Nowak
 */
class SealedCommandHandlerTest {

    private static final ClassBasedMessageTypeResolver TYPE_RESOLVER = new ClassBasedMessageTypeResolver();

    @Test
    void doesNotExpandASealedCommandParameter() {
        // given
        var handler = new Object() {
            @SuppressWarnings("unused")
            @CommandHandler
            void handle(AccountCommand command) {
                // Unimportant
            }
        };

        // when
        var component = new AnnotatedCommandHandlingComponent<>(
                handler,
                ClasspathParameterResolverFactory.forClass(handler.getClass()),
                ClasspathHandlerDefinition.forClass(handler.getClass()),
                TYPE_RESOLVER,
                new DelegatingMessageConverter(PassThroughConverter.INSTANCE)
        );

        // then
        assertThat(component.supportedCommands())
                .containsExactly(TYPE_RESOLVER.resolveOrThrow(AccountCommand.class).qualifiedName());
    }

    sealed interface AccountCommand permits OpenAccount {

    }

    record OpenAccount(String id) implements AccountCommand {

    }
}
