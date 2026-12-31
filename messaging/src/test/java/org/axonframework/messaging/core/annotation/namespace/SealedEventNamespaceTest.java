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

package org.axonframework.messaging.core.annotation.namespace;

import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.annotation.AnnotationMessageTypeResolver;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.eventhandling.annotation.AnnotatedEventHandlingComponent;
import org.axonframework.messaging.eventhandling.annotation.Event;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.junit.jupiter.api.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating which subtypes of a sealed event type, handled by one event handler, take the namespace of the
 * {@link org.axonframework.messaging.core.annotation.Namespace} annotation on their package.
 *
 * @author Mateusz Nowak
 */
class SealedEventNamespaceTest {

    @Test
    void appliesThePackageNamespaceOnlyToSubtypesAnnotatedWithEvent() {
        // given
        var handler = new Object() {
            @SuppressWarnings("unused")
            @EventHandler
            void on(CardEvent event) {
                // Unimportant
            }
        };

        // when
        var component = componentFor(handler);

        // then
        // CardBlocked has no @Event, so it falls back to the class-based name, which ignores the package @Namespace
        assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                new QualifiedName(CardEvent.class.getPackageName(), "CardEvent"),
                new QualifiedName("namespace-info", "CardIssued"),
                new QualifiedName(CardEvent.class.getPackageName(), "CardBlocked")
        );
    }

    @Test
    void appliesTheNamespaceOfTheSealedTypeOnlyToNestedSubtypesAnnotatedWithEvent() {
        // when
        var component = componentFor(new Object() {
            @SuppressWarnings("unused")
            @EventHandler
            void on(LoanEvent event) {
                // Unimportant
            }
        });

        // then
        assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                new QualifiedName(LoanEvent.class.getPackageName(), "LoanEvent"),
                new QualifiedName("bank", "Granted"),
                new QualifiedName(LoanEvent.class.getPackageName(), "Repaid")
        );
    }

    @Test
    void doesNotInheritAnEventAnnotationOfTheSealedType() {
        // when
        var component = componentFor(new Object() {
            @SuppressWarnings("unused")
            @EventHandler
            void on(TransferEvent event) {
                // Unimportant
            }
        });

        // then
        assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                new QualifiedName("payments", "Transfer"),
                new QualifiedName(TransferEvent.class.getPackageName(), "TransferSent")
        );
    }

    private static AnnotatedEventHandlingComponent<?> componentFor(Object handler) {
        return new AnnotatedEventHandlingComponent<>(
                handler,
                ClasspathParameterResolverFactory.forClass(handler.getClass()),
                ClasspathHandlerDefinition.forClass(handler.getClass()),
                new AnnotationMessageTypeResolver(),
                new DelegatingEventConverter(new JacksonConverter())
        );
    }

    @Namespace("bank")
    sealed interface LoanEvent permits LoanEvent.Granted, LoanEvent.Repaid {

        @Event
        record Granted(String loanId) implements LoanEvent {

        }

        record Repaid(String loanId) implements LoanEvent {

        }
    }

    @Event(namespace = "payments", name = "Transfer")
    sealed interface TransferEvent permits TransferSent {

    }

    record TransferSent(String transferId) implements TransferEvent {

    }

    sealed interface CardEvent permits CardIssued, CardBlocked {

    }

    @Event
    record CardIssued(String cardId) implements CardEvent {

    }

    record CardBlocked(String cardId) implements CardEvent {

    }
}
