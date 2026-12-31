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

package org.axonframework.messaging.eventhandling.annotation;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.annotation.AnnotatedMessageHandlingMemberDefinition;
import org.axonframework.messaging.core.annotation.AnnotationMessageTypeResolver;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.HandlerDefinition;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandler;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.annotation.MultiHandlerDefinition;
import org.axonframework.messaging.core.annotation.ParameterResolverFactory;
import org.axonframework.messaging.core.annotation.SequencingPolicy;
import org.axonframework.messaging.core.annotation.UnsupportedHandlerException;
import org.axonframework.messaging.core.sequencing.PropertySequencingPolicy;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.axonframework.messaging.eventhandling.interception.annotation.EventHandlerInterceptor;
import org.junit.jupiter.api.*;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating that an event handler with a sealed parameter type is subscribed to the name of that type and of
 * every concrete permitted subtype, and receives the payload converted to the type registered for the name of the event.
 *
 * @author Mateusz Nowak
 */
class SealedEventHandlerTest {

    private static final AnnotationMessageTypeResolver TYPE_RESOLVER = new AnnotationMessageTypeResolver();

    private static final QualifiedName ACCOUNT_OPENED = nameOf(AccountOpened.class);
    private static final QualifiedName MONEY_DEPOSITED = nameOf(MoneyDeposited.class);
    private static final QualifiedName FEE_CHARGED = nameOf(FeeCharged.class);
    private static final QualifiedName INTEREST_PAID = nameOf(InterestPaid.class);

    @Nested
    class GivenAHandlerForASealedInterface {

        @Test
        void subscribesToTheNameOfEveryConcreteSubtypeRecursingThroughNestedSealedTypes() {
            // given
            var handler = new AccountHandler();

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(AccountEvent.class), ACCOUNT_OPENED, MONEY_DEPOSITED, FEE_CHARGED, INTEREST_PAID
            );
        }

        @Test
        void convertsEachEventToTheSubtypeRegisteredForItsName() {
            // given
            var handler = new AccountHandler();
            var component = componentFor(handler);

            // when
            handle(component, event(ACCOUNT_OPENED, Map.of("id", "a1")));
            handle(component, event(MONEY_DEPOSITED, Map.of("id", "a1", "amount", 5)));
            handle(component, event(FEE_CHARGED, Map.of("id", "a2")));
            handle(component, event(INTEREST_PAID, Map.of("id", "a3")));

            // then
            assertThat(handler.handled).containsExactly(
                    new AccountOpened("a1"),
                    new MoneyDeposited("a1", 5),
                    new FeeCharged("a2"),
                    new InterestPaid("a3")
            );
        }
    }

    @Nested
    class GivenSubtypesWithAndWithoutAnEventAnnotation {

        @Test
        void usesTheEventNameWhenPresentAndTheClassBasedNameOtherwise() {
            // given
            var handler = new AccountHandler();

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).contains(
                    new QualifiedName("bank", "AccountOpened"),
                    new QualifiedName("bank", "Fee"),
                    new QualifiedName(MoneyDeposited.class.getPackageName(), "MoneyDeposited")
            );
        }
    }

    @Nested
    class GivenDeclaredNameParts {

        @Test
        void appliesADeclaredNamespaceToEverySubtype() {
            // given
            var handler = new NamespaceHandler();

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    new QualifiedName("legacy", nameOf(AccountEvent.class).localName()),
                    new QualifiedName("legacy", ACCOUNT_OPENED.localName()),
                    new QualifiedName("legacy", MONEY_DEPOSITED.localName()),
                    new QualifiedName("legacy", FEE_CHARGED.localName()),
                    new QualifiedName("legacy", INTEREST_PAID.localName())
            );
        }

        @Test
        void keepsOneSingleNameWhenANameIsDeclared() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(namespace = "legacy", name = "AccountChanged")
                void on(AccountEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactly(new QualifiedName("legacy", "AccountChanged"));
        }

        @Test
        void keepsTheNamespaceOfTheSealedTypeWhenOnlyALocalNameIsDeclared() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(name = "AccountChanged")
                void on(AccountEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactly(
                    new QualifiedName(AccountEvent.class.getPackageName(), "AccountChanged")
            );
        }

        @Test
        void convertsAPayloadUnderADeclaredNameToTheSubtypeItsTypeInformationNames() {
            // given
            var handled = new ArrayList<TypedPaymentEvent>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(eventName = "legacy.PaymentChanged")
                void on(TypedPaymentEvent event) {
                    handled.add(event);
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(new QualifiedName("legacy.PaymentChanged"),
                                    Map.of("type", "refunded", "id", "p1")));

            // then
            assertThat(handled).containsExactly(new PaymentRefunded("p1"));
        }

        @Test
        void keepsOneSingleNameWhenAnEventNameIsDeclared() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(eventName = "legacy.AccountChanged")
                void on(AccountEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactly(new QualifiedName("legacy.AccountChanged"));
        }
    }

    @Nested
    class GivenARepeatedAnnotation {

        @Test
        void expandsEveryOccurrenceOnItsOwn() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                @EventHandler(namespace = "legacy")
                void on(PaymentEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(PaymentEvent.class),
                    nameOf(PaymentAuthorized.class),
                    nameOf(PaymentCaptured.class),
                    new QualifiedName("legacy", nameOf(PaymentEvent.class).localName()),
                    new QualifiedName("legacy", nameOf(PaymentAuthorized.class).localName()),
                    new QualifiedName("legacy", nameOf(PaymentCaptured.class).localName())
            );
        }
    }

    @Nested
    class GivenAnOpenHierarchy {

        @Test
        void rejectsANonSealedPermittedSubtypeAtStartupNamingTheType() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(OpenEvent event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining(LooseEvent.class.getName())
                    .hasMessageContaining("Make it sealed or final")
                    .hasMessageContaining("separate handlers");
        }
    }

    @Nested
    class GivenSubtypesResolvingToTheSameName {

        @Test
        void rejectsTwoSubtypesWithTheSameName() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(SameNameEvent event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("x.Same")
                    .hasMessageContaining(SameNameOne.class.getName())
                    .hasMessageContaining(SameNameTwo.class.getName())
                    .hasMessageContaining("distinct name");
        }

        @Test
        void rejectsACollisionCausedByANamespaceOverride() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(namespace = "legacy")
                void on(NamespaceCollisionEvent event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("legacy.Created");
        }

        @Test
        void receivesSubtypesNamedAsTheSealedTypeAsTheSealedType() {
            // given
            var handled = new ArrayList<>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(SharedNameEvent event) {
                    handled.add(event);
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(new QualifiedName("x.Shared"), Map.of("type", "one", "id", "s1")));
            handle(component, event(new QualifiedName("x.Shared"), Map.of("type", "two", "id", "s2")));
            handle(component, event(new QualifiedName("x.Own"), Map.of("type", "own", "id", "s3")));

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    new QualifiedName("x.Shared"), new QualifiedName("x.Own")
            );
            assertThat(handled).containsExactly(new SharedNameOne("s1"), new SharedNameTwo("s2"), new OwnName("s3"));
        }

        @Test
        void receivesAnEventStoredUnderTheNameOfTheSealedType() {
            // given
            var handled = new ArrayList<>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(TypedPaymentEvent event) {
                    handled.add(event);
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(nameOf(TypedPaymentEvent.class), Map.of("type", "refunded", "id", "p1")));

            // then
            assertThat(handled).containsExactly(new PaymentRefunded("p1"));
        }

        @Test
        void acceptsTheSameSubtypesWithoutTheNamespaceOverride() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(NamespaceCollisionEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(NamespaceCollisionEvent.class),
                    new QualifiedName("a", "Created"),
                    new QualifiedName("b", "Created")
            );
        }
    }

    @Nested
    class GivenEnums {

        @Test
        void doesNotExpandAnEnumParameter() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(Color event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactly(nameOf(Color.class));
        }

        @Test
        void countsAnEnumPermittedSubtypeAsOneName() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(Status event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(Status.class), nameOf(Paid.class), nameOf(Level.class)
            );
        }
    }

    @Nested
    class GivenAnInterceptor {

        @Test
        void buildsForAnOpenHierarchy() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandlerInterceptor
                void audit(OpenEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).isEmpty();
        }

        @Test
        void runsOncePerEventNextToASealedHandler() {
            // given
            var log = new ArrayList<String>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandlerInterceptor
                void audit(AccountEvent event) {
                    log.add("audit");
                }

                @SuppressWarnings("unused")
                @EventHandler
                void on(AccountEvent event) {
                    log.add("handler");
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(ACCOUNT_OPENED, Map.of("id", "a1")));

            // then
            assertThat(log).containsExactly("audit", "handler");
        }
    }

    @Nested
    class GivenACustomHandlerAnnotation {

        @Test
        void expandsAnAnnotationBuiltOnEventHandler() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @AccountEventHandler
                void on(AccountEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(AccountEvent.class), ACCOUNT_OPENED, MONEY_DEPOSITED, FEE_CHARGED, INTEREST_PAID
            );
        }

        @Test
        void doesNotExpandAMessageHandlerAnnotationNotBuiltOnEventHandler() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventMessageHandler
                void on(AccountEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            // only annotations built on @EventHandler are subscribed by name, so this one keeps the sealed type's name
            assertThat(component.supportedEvents()).containsExactly(nameOf(AccountEvent.class));
        }
    }

    @Nested
    class GivenAConcreteSealedClass {

        @Test
        void subscribesToItsOwnNameAndItsSubclassesNames() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(Base event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(Base.class), nameOf(Derived.class)
            );
        }
    }

    @Nested
    class GivenADiamondHierarchy {

        @Test
        void handlesATypePermittedThroughTwoSealedBranchesOncePerEvent() {
            // given
            var handled = new ArrayList<LedgerEvent>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(LedgerEvent event) {
                    handled.add(event);
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(nameOf(Refunded.class), Map.of("amount", 7)));

            // then
            assertThat(component.supportedEvents()).contains(nameOf(Refunded.class));
            assertThat(handled).containsExactly(new Refunded(7));
        }
    }

    @Nested
    class GivenAnAbstractSealedClass {

        @Test
        void subscribesToItsOwnNameAndTheNamesOfItsConcreteSubclasses() {
            // given
            var handled = new ArrayList<Movement>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(Movement event) {
                    handled.add(event);
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(nameOf(Inflow.class), Map.of("amount", 10)));

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(Movement.class), nameOf(Inflow.class), nameOf(Outflow.class)
            );
            assertThat(handled).singleElement().isInstanceOfSatisfying(
                    Inflow.class, inflow -> assertThat(inflow.amount).isEqualTo(10)
            );
        }
    }

    @Nested
    class GivenAnEventNameNextToTheExpansion {

        @Test
        void subscribesToTheSubtypeNamesPlusTheDeclaredEventName() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                @EventHandler(eventName = "x.Old")
                void on(PaymentEvent event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(PaymentEvent.class), nameOf(PaymentAuthorized.class), nameOf(PaymentCaptured.class),
                    new QualifiedName("x.Old")
            );
        }
    }

    @Nested
    class GivenAGenericBaseClassTypedOnTheSealedType {

        @Test
        void invokesTheHandlerOnceForTheSubtypeItDeclares() {
            // given
            var handler = new OpenedProjection();
            var component = componentFor(handler);

            // when
            handle(component, event(ACCOUNT_OPENED, Map.of("id", "a1")));

            // then
            assertThat(handler.handled).containsExactly(new AccountOpened("a1"));
        }

        @Test
        void doesNotSubscribeToTheOtherSubtypesThroughTheBridgeMethod() {
            // given
            var handler = new OpenedProjection();

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).contains(ACCOUNT_OPENED)
                                                   .doesNotContain(MONEY_DEPOSITED, FEE_CHARGED, INTEREST_PAID);
        }
    }

    @Nested
    class GivenAGenericSealedType {

        @Test
        void rejectsAParameterWithATypeArgumentAtStartupNamingTheMethod() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(GenericValue<String> event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("on(" + GenericValue.class.getName() + "<java.lang.String>)")
                    .hasMessageContaining("unbounded wildcards");
        }

        @Test
        void handlesEverySubtypeThroughAnUnboundedWildcardParameter() {
            // given
            var handled = new ArrayList<Object>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(GenericValue<?> event) {
                    handled.add(event.value());
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(nameOf(TextValue.class), Map.of("value", "text")));
            handle(component, event(nameOf(NumberValue.class), Map.of("value", 42)));

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(GenericValue.class), nameOf(TextValue.class), nameOf(NumberValue.class)
            );
            assertThat(handled).containsExactly("text", 42);
        }

        @Test
        void handlesEverySubtypeThroughARawParameter() {
            // given
            var handled = new ArrayList<Object>();
            var handler = new Object() {
                @SuppressWarnings({"unused", "rawtypes"})
                @EventHandler
                void on(GenericValue event) {
                    handled.add(event.value());
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(nameOf(TextValue.class), Map.of("value", "text")));
            handle(component, event(nameOf(NumberValue.class), Map.of("value", 42)));

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(GenericValue.class), nameOf(TextValue.class), nameOf(NumberValue.class)
            );
            assertThat(handled).containsExactly("text", 42);
        }
    }

    @Nested
    class GivenAGenericTypeThatIsNotSealed {

        @Test
        void acceptsAParameterWithATypeArgument() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(Envelope<String> event) {
                    // Unimportant
                }
            };

            // when
            var component = componentFor(handler);

            // then
            assertThat(component.supportedEvents()).containsExactly(nameOf(Envelope.class));
        }
    }

    @Nested
    class GivenAGenericSealedTypeWithABoundedTypeParameter {

        @Test
        void handlesEverySubtypeThroughAWildcardEqualToTheDeclaredBound() {
            // given
            var handled = new ArrayList<Number>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(BoundedValue<? extends Number> event) {
                    handled.add(event.value());
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(nameOf(IntegerValue.class), Map.of("value", 1)));
            handle(component, event(nameOf(LongValue.class), Map.of("value", 2L)));

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(BoundedValue.class), nameOf(IntegerValue.class), nameOf(LongValue.class)
            );
            assertThat(handled).containsExactly(1, 2L);
        }

        @Test
        void rejectsAWildcardNarrowerThanTheDeclaredBound() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(BoundedValue<? extends Integer> event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("on(" + BoundedValue.class.getName() + "<? extends java.lang.Integer>)");
        }

        @Test
        void rejectsAWildcardEqualToADeclaredBoundWithATypeArgument() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(GenericallyBoundedValue<? extends Comparable<String>> event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("on(" + GenericallyBoundedValue.class.getName());
        }
    }

    @Nested
    class GivenATypeVariableBoundToASealedType {

        @Test
        void rejectsAMethodTypeVariableWhoseBoundHasATypeArgument() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                <E extends GenericValue<String>> void on(E event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining(".on(E)");
        }

        @Test
        void rejectsAMethodTypeVariableWithSeveralBounds() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                <E extends AccountEvent & Runnable> void on(E event) {
                    event.run();
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining(".on(E)");
        }

        @Test
        void rejectsAClassTypeVariableASubclassCanNarrow() {
            // when / then
            assertThatThrownBy(() -> componentFor(new OpenedOnlyProjection()))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining(".on(E)");
        }

        @Test
        void handlesEverySubtypeThroughAMethodTypeVariableBoundToTheSealedType() {
            // given
            var handled = new ArrayList<AccountEvent>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                <E extends AccountEvent> void on(E event) {
                    handled.add(event);
                }
            };
            var component = componentFor(handler);

            // when
            handle(component, event(ACCOUNT_OPENED, Map.of("id", "a1")));
            handle(component, event(MONEY_DEPOSITED, Map.of("id", "a1", "amount", 5)));

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(AccountEvent.class), ACCOUNT_OPENED, MONEY_DEPOSITED, FEE_CHARGED, INTEREST_PAID
            );
            assertThat(handled).containsExactly(new AccountOpened("a1"), new MoneyDeposited("a1", 5));
        }
    }

    @Nested
    class GivenAHandlerDefinitionThatOnlyDefinesCreateHandler {

        @Test
        void handlesEverySubtypeOfASealedParameter() {
            // given
            var handler = new AccountHandler();
            var definition = MultiHandlerDefinition.ordered(new CreateHandlerOnlyDefinition());

            // when
            var component = new AnnotatedEventHandlingComponent<>(
                    handler,
                    ClasspathParameterResolverFactory.forClass(handler.getClass()),
                    definition,
                    TYPE_RESOLVER,
                    new DelegatingEventConverter(new JacksonConverter())
            );
            handle(component, event(ACCOUNT_OPENED, Map.of("id", "a1")));
            handle(component, event(MONEY_DEPOSITED, Map.of("id", "a1", "amount", 5)));

            // then
            assertThat(component.supportedEvents()).containsExactlyInAnyOrder(
                    nameOf(AccountEvent.class), ACCOUNT_OPENED, MONEY_DEPOSITED, FEE_CHARGED, INTEREST_PAID
            );
            assertThat(handler.handled).containsExactly(new AccountOpened("a1"), new MoneyDeposited("a1", 5));
        }

        @Test
        void handlesEverySubtypeWithoutAMultiHandlerDefinition() {
            // given
            var handler = new AccountHandler();
            HandlerDefinition definition = new HandlerDefinition() {

                private final HandlerEnhancerDefinition enhancer = new MethodEventHandlerDefinition();
                private final HandlerDefinition delegate = new CreateHandlerOnlyDefinition();

                @Override
                public <T> Optional<MessageHandlingMember<T>> createHandler(
                        Class<T> declaringType,
                        Method method,
                        ParameterResolverFactory parameterResolverFactory,
                        Function<Object, MessageStream<?>> messageStreamResolver
                ) {
                    return delegate.createHandler(declaringType, method, parameterResolverFactory, messageStreamResolver)
                                   .map(enhancer::wrapHandler);
                }
            };

            // when
            var component = new AnnotatedEventHandlingComponent<>(
                    handler,
                    ClasspathParameterResolverFactory.forClass(handler.getClass()),
                    definition,
                    TYPE_RESOLVER,
                    new DelegatingEventConverter(new JacksonConverter())
            );
            handle(component, event(ACCOUNT_OPENED, Map.of("id", "a1")));

            // then
            assertThat(handler.handled).containsExactly(new AccountOpened("a1"));
        }
    }

    @Nested
    class GivenAMessageTypeResolverThatNamesTheFamily {

        @Test
        void receivesEverySubtypeUnderTheOneNameAsTheSealedType() {
            // given
            var familyName = new QualifiedName("bank", "Payment");
            var handled = new ArrayList<TypedPaymentEvent>();
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                void on(TypedPaymentEvent event) {
                    handled.add(event);
                }
            };

            // when
            var component = new AnnotatedEventHandlingComponent<>(
                    handler,
                    ClasspathParameterResolverFactory.forClass(handler.getClass()),
                    ClasspathHandlerDefinition.forClass(handler.getClass()),
                    payloadType -> Optional.of(new MessageType(familyName)),
                    new DelegatingEventConverter(new JacksonConverter())
            );
            handle(component, event(familyName, Map.of("type", "refunded", "id", "p1")));

            // then
            assertThat(component.supportedEvents()).containsExactly(familyName);
            assertThat(handled).containsExactly(new PaymentRefunded("p1"));
        }
    }

    @Nested
    class GivenASequencingPolicyOnAPropertyOfTheSubtypes {

        @Test
        void readsThePropertyFromTheSubtypeOfTheEvent() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler
                @SequencingPolicy(type = PropertySequencingPolicy.class, parameters = "id")
                void on(PaymentEvent event) {
                    // Unimportant
                }
            };
            var component = componentFor(handler);
            var event = event(nameOf(PaymentCaptured.class), Map.of("id", "p1"));

            // when / then
            assertThat(sequenceIdentifierFor(component, event)).isEqualTo("p1");
        }

        @Test
        void readsThePropertyOfTheSubtypeThatArrivesUnderADeclaredName() {
            // given
            // TypedPaymentEvent declares no id itself
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(eventName = "legacy.PaymentChanged")
                @SequencingPolicy(type = PropertySequencingPolicy.class, parameters = "id")
                void on(TypedPaymentEvent event) {
                    // Unimportant
                }
            };
            var component = componentFor(handler);
            var name = new QualifiedName("legacy.PaymentChanged");

            // when / then
            assertThat(sequenceIdentifierFor(component, event(name, Map.of("type", "refunded", "id", "p1"))))
                    .isEqualTo("p1");
            assertThat(sequenceIdentifierFor(component, event(name, Map.of("type", "voided", "id", "p2"))))
                    .isEqualTo("p2");
        }

        @Test
        void rejectsAPropertyThatNotEverySubtypeDeclares() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(eventName = "legacy.StatusChanged")
                @SequencingPolicy(type = PropertySequencingPolicy.class, parameters = "id")
                void on(Status event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler)).isInstanceOf(UnsupportedHandlerException.class);
        }

        @Test
        void rejectsAPropertyTheSealedTypeOfAnOpenHierarchyDoesNotDeclare() {
            // given
            var handler = new Object() {
                @SuppressWarnings("unused")
                @EventHandler(eventName = "legacy.Opened")
                @SequencingPolicy(type = PropertySequencingPolicy.class, parameters = "id")
                void on(OpenEvent event) {
                    // Unimportant
                }
            };

            // when / then
            assertThatThrownBy(() -> componentFor(handler))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("Failed to create SequencingPolicy instance");
        }

        private static Object sequenceIdentifierFor(AnnotatedEventHandlingComponent<?> component, EventMessage event) {
            var context = StubProcessingContext.withComponent(
                    EventConverter.class, new DelegatingEventConverter(new JacksonConverter())
            );
            return component.sequenceIdentifierFor(event, Message.addToContext(context, event));
        }
    }

    private static QualifiedName nameOf(Class<?> type) {
        return TYPE_RESOLVER.resolveOrThrow(type).qualifiedName();
    }

    private static AnnotatedEventHandlingComponent<?> componentFor(Object handler) {
        return new AnnotatedEventHandlingComponent<>(
                handler,
                ClasspathParameterResolverFactory.forClass(handler.getClass()),
                ClasspathHandlerDefinition.forClass(handler.getClass()),
                TYPE_RESOLVER,
                new DelegatingEventConverter(new JacksonConverter())
        );
    }

    private static void handle(AnnotatedEventHandlingComponent<?> component, EventMessage event) {
        var result = component.handle(event, StubProcessingContext.forMessage(event));
        assertThat(result.error()).isEmpty();
    }

    private static EventMessage event(QualifiedName name, Map<String, Object> payload) {
        return asEventMessage(new GenericMessage(new MessageType(name), payload));
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @EventHandler
    @interface AccountEventHandler {

    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @MessageHandler(messageType = EventMessage.class)
    @interface EventMessageHandler {

    }

    sealed interface AccountEvent permits AccountOpened, MoneyDeposited, Adjustment {

    }

    sealed interface Adjustment extends AccountEvent permits FeeCharged, InterestPaid {

    }

    @Event(namespace = "bank")
    record AccountOpened(String id) implements AccountEvent {

    }

    record MoneyDeposited(String id, int amount) implements AccountEvent {

    }

    @Event(namespace = "bank", name = "Fee")
    record FeeCharged(String id) implements Adjustment {

    }

    record InterestPaid(String id) implements Adjustment {

    }

    sealed interface PaymentEvent permits PaymentAuthorized, PaymentCaptured {

    }

    @Event(namespace = "pay")
    record PaymentAuthorized(String id) implements PaymentEvent {

    }

    @Event(namespace = "pay")
    record PaymentCaptured(String id) implements PaymentEvent {

    }

    sealed interface OpenEvent permits ClosedEvent, LooseEvent {

    }

    record ClosedEvent() implements OpenEvent {

    }

    non-sealed interface LooseEvent extends OpenEvent {

    }

    sealed interface SameNameEvent permits SameNameOne, SameNameTwo {

    }

    @Event(namespace = "x", name = "Same")
    record SameNameOne() implements SameNameEvent {

    }

    @Event(namespace = "x", name = "Same")
    record SameNameTwo() implements SameNameEvent {

    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = SharedNameOne.class, name = "one"),
            @JsonSubTypes.Type(value = SharedNameTwo.class, name = "two"),
            @JsonSubTypes.Type(value = OwnName.class, name = "own")
    })
    @Event(namespace = "x", name = "Shared")
    sealed interface SharedNameEvent permits SharedNameOne, SharedNameTwo, OwnName {

    }

    @Event(namespace = "x", name = "Shared")
    record SharedNameOne(String id) implements SharedNameEvent {

    }

    @Event(namespace = "x", name = "Shared")
    record SharedNameTwo(String id) implements SharedNameEvent {

    }

    @Event(namespace = "x", name = "Own")
    record OwnName(String id) implements SharedNameEvent {

    }

    sealed interface NamespaceCollisionEvent permits FirstCreated, SecondCreated {

    }

    @Event(namespace = "a", name = "Created")
    record FirstCreated() implements NamespaceCollisionEvent {

    }

    @Event(namespace = "b", name = "Created")
    record SecondCreated() implements NamespaceCollisionEvent {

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

    sealed interface Status permits Paid, Level {

    }

    record Paid() implements Status {

    }

    enum Level implements Status {
        LOW,
        HIGH
    }

    sealed static class Base permits Derived {

    }

    static final class Derived extends Base {

    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = PaymentRefunded.class, name = "refunded"),
            @JsonSubTypes.Type(value = PaymentVoided.class, name = "voided")
    })
    sealed interface TypedPaymentEvent permits PaymentRefunded, PaymentVoided {

    }

    record PaymentRefunded(String id) implements TypedPaymentEvent {

    }

    record PaymentVoided(String id) implements TypedPaymentEvent {

    }

    sealed interface LedgerEvent permits Credit, Audited {

    }

    sealed interface Credit extends LedgerEvent permits Refunded {

    }

    sealed interface Audited extends LedgerEvent permits Refunded {

    }

    record Refunded(int amount) implements Credit, Audited {

    }

    abstract static sealed class Movement permits Inflow, Outflow {

    }

    static final class Inflow extends Movement {

        public int amount;
    }

    static final class Outflow extends Movement {

        public int amount;
    }

    sealed interface GenericValue<T> permits TextValue, NumberValue {

        T value();
    }

    record TextValue(String value) implements GenericValue<String> {

    }

    record NumberValue(Integer value) implements GenericValue<Integer> {

    }

    sealed interface BoundedValue<T extends Number> permits IntegerValue, LongValue {

        T value();
    }

    record IntegerValue(Integer value) implements BoundedValue<Integer> {

    }

    record LongValue(Long value) implements BoundedValue<Long> {

    }

    sealed interface GenericallyBoundedValue<T extends Comparable<String>> permits StringValue {

    }

    record StringValue(String value) implements GenericallyBoundedValue<String> {

    }

    record Envelope<T>(T value) {

    }

    static class AccountHandler {

        final List<AccountEvent> handled = new ArrayList<>();

        @EventHandler
        void on(AccountEvent event) {
            handled.add(event);
        }
    }

    abstract static class BaseProjection<E extends AccountEvent> {

        abstract void on(E event);
    }

    static class OpenedProjection extends BaseProjection<AccountOpened> {

        final List<AccountOpened> handled = new ArrayList<>();

        @EventHandler
        void on(AccountOpened event) {
            handled.add(event);
        }
    }

    abstract static class TypedProjection<E extends AccountEvent> {

        @EventHandler
        void on(E event) {
            project(event);
        }

        abstract void project(E event);
    }

    static class OpenedOnlyProjection extends TypedProjection<AccountOpened> {

        @Override
        void project(AccountOpened event) {
            // Unimportant
        }
    }

    static class NamespaceHandler {

        @EventHandler(namespace = "legacy")
        void on(AccountEvent event) {
            // Unimportant
        }
    }

    static class CreateHandlerOnlyDefinition implements HandlerDefinition {

        private final HandlerDefinition delegate = new AnnotatedMessageHandlingMemberDefinition();

        @Override
        public <T> Optional<MessageHandlingMember<T>> createHandler(
                Class<T> declaringType,
                Method method,
                ParameterResolverFactory parameterResolverFactory,
                Function<Object, MessageStream<?>> messageStreamResolver
        ) {
            return delegate.createHandler(declaringType, method, parameterResolverFactory, messageStreamResolver);
        }
    }
}
