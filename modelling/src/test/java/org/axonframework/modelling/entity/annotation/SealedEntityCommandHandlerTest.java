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

package org.axonframework.modelling.entity.annotation;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.DuplicateCommandHandlerSubscriptionException;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.annotation.AnnotationMessageTypeResolver;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.annotation.MultiHandlerDefinition;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.modelling.configuration.ModellingConfigurer;
import org.axonframework.modelling.configuration.StateBasedEntityModule;
import org.junit.jupiter.api.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests that a {@code @CommandHandler} taking a sealed command type receives every permitted subtype, when declared on
 * an entity as an instance or static method, and when declared on a stateless component that injects an entity.
 *
 * @author Mateusz Nowak
 */
class SealedEntityCommandHandlerTest {

    @Nested
    class InstanceHandler extends AbstractAnnotatedEntityMetamodelTest<Card> {

        @Override
        protected AnnotatedEntityMetamodel<Card> getMetamodel() {
            return concreteMetamodel(this, Card.class);
        }

        @Test
        void handlesEverySubtypeAndEvolvesTheEntity() {
            // given
            entityState = new Card();

            // when
            dispatchInstanceCommand(new Charge("c1", 5));
            dispatchInstanceCommand(new Block("c1"));

            // then
            assertThat(publishedEvents).containsExactly(new CardCharged(5), new CardBlocked("c1"));
            assertThat(entityState.charged).isEqualTo(5);
            assertThat(entityState.blocked).isTrue();
        }

        @Test
        void supportsEverySubtypeAsAnInstanceCommand() {
            // when / then
            assertThat(metamodel.supportedInstanceCommands()).containsExactlyInAnyOrder(
                    qualifiedName(CardCommand.class), qualifiedName(Charge.class), qualifiedName(Block.class)
            );
            assertThat(metamodel.supportedCreationalCommands()).isEmpty();
        }
    }

    @Nested
    class InstanceHandlerWithASerializedCommand extends InstanceHandler {

        @Override
        protected <P> CommandMessage createCommand(P command) {
            return serialized(command);
        }
    }

    @Nested
    class StaticHandler extends AbstractAnnotatedEntityMetamodelTest<Loan> {

        @Override
        protected AnnotatedEntityMetamodel<Loan> getMetamodel() {
            return concreteMetamodel(this, Loan.class);
        }

        @Test
        void handlesEverySubtypeAsACreationalCommand() {
            // when
            var requested = dispatchCreateCommand(new RequestLoan("l1"));
            var imported = dispatchCreateCommand(new ImportLoan("l2"));

            // then
            assertThat(requested).isEqualTo("l1");
            assertThat(imported).isEqualTo("l2");
            assertThat(publishedEvents).containsExactly(new LoanStarted("l1"), new LoanStarted("l2"));
            assertThat(metamodel.supportedCreationalCommands()).containsExactlyInAnyOrder(
                    qualifiedName(LoanCreation.class), qualifiedName(RequestLoan.class), qualifiedName(ImportLoan.class)
            );
            assertThat(metamodel.supportedInstanceCommands()).isEmpty();
        }
    }

    @Nested
    class StaticHandlerWithASerializedCommand extends StaticHandler {

        @Override
        protected <P> CommandMessage createCommand(P command) {
            return serialized(command);
        }
    }

    @Nested
    class StatelessHandlerWithInjectedEntity {

        @Test
        void loadsTheEntityByTheTargetIdentifierOfTheSubtype() {
            // given
            AxonConfiguration configuration =
                    ModellingConfigurer.create()
                                       .registerEntity(StateBasedEntityModule
                                                               .declarative(String.class, Wallet.class)
                                                               .loader((id, context) -> CompletableFuture
                                                                       .completedFuture(new Wallet(id)))
                                                               .persister((id, entity, context) -> CompletableFuture
                                                                       .completedFuture(null))
                                                               .build())
                                       .registerCommandHandlingModule(
                                               CommandHandlingModule.named("wallets")
                                                                    .commandHandlers()
                                                                    .autodetectedCommandHandlingComponent(
                                                                            c -> new WalletDecider()
                                                                    ))
                                       .start();
            try {
                var gateway = configuration.getComponent(CommandGateway.class);

                // when
                var opened = gateway.send(new OpenWallet("w1"), String.class).orTimeout(5, TimeUnit.SECONDS).join();
                var toppedUp = gateway.send(new TopUp("w2", 5), String.class).orTimeout(5, TimeUnit.SECONDS).join();
                var serialized = gateway.send(serialized(new TopUp("w3", 7)), String.class)
                                        .orTimeout(5, TimeUnit.SECONDS)
                                        .join();

                // then
                assertThat(opened).isEqualTo("opened w1");
                assertThat(toppedUp).isEqualTo("topped up w2 by 5");
                assertThat(serialized).isEqualTo("topped up w3 by 7");
            } finally {
                configuration.shutdown();
            }
        }
    }

    @Nested
    class StaticAndInstanceHandlerForOneSealedType extends AbstractAnnotatedEntityMetamodelTest<CreateOrUpdateCard> {

        @Override
        protected AnnotatedEntityMetamodel<CreateOrUpdateCard> getMetamodel() {
            return concreteMetamodel(this, CreateOrUpdateCard.class);
        }

        @Test
        void bothHandlersReceiveEverySubtype() {
            // given
            entityState = new CreateOrUpdateCard();

            // when / then
            assertThat(dispatchCreateCommand(new Charge("c1", 5))).isEqualTo("created");
            assertThat(dispatchInstanceCommand(new Charge("c1", 5))).isEqualTo("updated");
            assertThat(dispatchCreateCommand(new Block("c1"))).isEqualTo("created");
            assertThat(dispatchInstanceCommand(new Block("c1"))).isEqualTo("updated");
        }
    }

    @Nested
    class StaticAndInstanceHandlerForUnrelatedSealedTypes extends AbstractAnnotatedEntityMetamodelTest<Voucher> {

        @Override
        protected AnnotatedEntityMetamodel<Voucher> getMetamodel() {
            return concreteMetamodel(this, Voucher.class);
        }

        @Test
        void bothHandlersReceiveTheSharedSubtype() {
            // given
            entityState = new Voucher();

            // when / then
            assertThat(dispatchCreateCommand(new ReissueVoucher("v1"))).isEqualTo("created");
            assertThat(dispatchInstanceCommand(new ReissueVoucher("v1"))).isEqualTo("updated");
        }
    }

    @Nested
    class SeveralHandlersForOneCommand extends AbstractAnnotatedEntityMetamodelTest<Jar> {

        @Override
        protected AnnotatedEntityMetamodel<Jar> getMetamodel() {
            return concreteMetamodel(this, Jar.class);
        }

        @Test
        void rejectsAnInstanceHandlerForOneSubtypeNextToTheSealedHandler() {
            // when / then
            assertThatThrownBy(() -> AnnotatedEntityMetamodel.forConcreteType(
                    CardWithChargeHandler.class, parameterResolverFactory, handlerDefinition, messageTypeResolver,
                    messageConverter, eventConverter
            )).isInstanceOf(DuplicateCommandHandlerSubscriptionException.class);
        }

        @Test
        void rejectsAStaticAndAnInstanceHandlerForDifferentSubtypesWithOneName() {
            // when / then
            assertThatThrownBy(() -> AnnotatedEntityMetamodel.forConcreteType(
                    Ticket.class, parameterResolverFactory, handlerDefinition, new AnnotationMessageTypeResolver(),
                    messageConverter, eventConverter
            )).isInstanceOf(AxonConfigurationException.class);
        }

        @Test
        void rejectsStaticHandlersForOneSubtypeOnTwoConcreteTypes() {
            // when / then
            assertThatThrownBy(() -> AnnotatedEntityMetamodel.forPolymorphicType(
                    Pass.class, Set.of(DayPass.class, YearPass.class), parameterResolverFactory,
                    handlerDefinition, messageTypeResolver, messageConverter, eventConverter
            )).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void rejectsStaticHandlersForUnrelatedSealedTypesOnTwoConcreteTypes() {
            // when / then
            assertThatThrownBy(() -> AnnotatedEntityMetamodel.forPolymorphicType(
                    Coupon.class, Set.of(CreatedCoupon.class, UpdatedCoupon.class), parameterResolverFactory,
                    handlerDefinition, messageTypeResolver, messageConverter, eventConverter
            )).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class EntityWithASealedCommandHandler extends AbstractAnnotatedEntityMetamodelTest<Card> {

        @Override
        protected AnnotatedEntityMetamodel<Card> getMetamodel() {
            return concreteMetamodel(this, Card.class);
        }

        @Test
        void createsEveryHandlerOnce() {
            // given
            var enhanced = new ArrayList<String>();
            var recording = new HandlerEnhancerDefinition() {
                @Override
                public <T> MessageHandlingMember<T> wrapHandler(MessageHandlingMember<T> original) {
                    enhanced.add(original.unwrap(Method.class).orElseThrow().getName());
                    return original;
                }
            };

            // when
            AnnotatedEntityMetamodel.forConcreteType(
                    Card.class, parameterResolverFactory, MultiHandlerDefinition.ordered(recording, handlerDefinition),
                    messageTypeResolver, messageConverter, eventConverter
            );

            // then
            assertThat(enhanced).containsExactlyInAnyOrder("decide", "on", "on");
        }
    }

    @Nested
    class PolymorphicEntity extends AbstractAnnotatedEntityMetamodelTest<Account> {

        @Override
        protected AnnotatedEntityMetamodel<Account> getMetamodel() {
            return AnnotatedEntityMetamodel.forPolymorphicType(
                    Account.class, Set.of(PersonalAccount.class, BusinessAccount.class), parameterResolverFactory,
                    handlerDefinition, messageTypeResolver, messageConverter, eventConverter
            );
        }

        @Test
        void registersTheStaticHandlerOfTheSuperTypeOnce() {
            // when
            var requested = dispatchCreateCommand(new RequestLoan("l1"));
            var imported = dispatchCreateCommand(new ImportLoan("l2"));

            // then
            assertThat(requested).isEqualTo("l1");
            assertThat(imported).isEqualTo("l2");
            assertThat(publishedEvents).containsExactly(new LoanStarted("l1"), new LoanStarted("l2"));
        }
    }

    @Nested
    class PolymorphicEntityHidingTheStaticSealedHandler extends AbstractAnnotatedEntityMetamodelTest<Credit> {

        @Override
        protected AnnotatedEntityMetamodel<Credit> getMetamodel() {
            return AnnotatedEntityMetamodel.forPolymorphicType(
                    Credit.class, Set.of(ShortCredit.class, LongCredit.class), parameterResolverFactory,
                    handlerDefinition, messageTypeResolver, messageConverter, eventConverter
            );
        }

        @Test
        void keepsTheStaticHandlerOfTheSuperTypeForEverySubtype() {
            // when / then
            assertThat(dispatchCreateCommand(new RequestLoan("l1"))).isEqualTo("super");
            assertThat(dispatchCreateCommand(new ImportLoan("l1"))).isEqualTo("super");
        }
    }

    @Nested
    class ChildEntityForOneSubtypeOfTheParent extends AbstractAnnotatedEntityMetamodelTest<Tray> {

        @Override
        protected AnnotatedEntityMetamodel<Tray> getMetamodel() {
            return concreteMetamodel(this, Tray.class);
        }

        @Test
        void keepsTheHandlerOfTheChildForThatSubtype() {
            // given
            entityState = new Tray();

            // when / then
            assertThat(dispatchInstanceCommand(new Charge("c1", 5))).isEqualTo("child");
            assertThat(dispatchInstanceCommand(new Block("c1"))).isEqualTo("parent");
        }
    }

    private static CommandMessage serialized(Object command) {
        return new GenericCommandMessage(new MessageType(command.getClass()),
                                         new JacksonConverter().convert(command, byte[].class));
    }

    private static <E> AnnotatedEntityMetamodel<E> concreteMetamodel(AbstractAnnotatedEntityMetamodelTest<E> test,
                                                                     Class<E> entityType) {
        return AnnotatedEntityMetamodel.forConcreteType(
                entityType, test.parameterResolverFactory, test.handlerDefinition, test.messageTypeResolver,
                test.messageConverter, test.eventConverter
        );
    }

    sealed interface CardCommand permits Charge, Block {

    }

    record Charge(String cardId, int amount) implements CardCommand {

    }

    record Block(String cardId) implements CardCommand {

    }

    record CardCharged(int amount) {

    }

    record CardBlocked(String cardId) {

    }

    static class Card {

        private int charged;
        private boolean blocked;

        @CommandHandler
        void decide(CardCommand command, EventAppender appender) {
            switch (command) {
                case Charge charge -> appender.append(new CardCharged(charge.amount()));
                case Block block -> appender.append(new CardBlocked(block.cardId()));
            }
        }

        @EventHandler
        void on(CardCharged event) {
            charged += event.amount();
        }

        @EventHandler
        void on(CardBlocked event) {
            blocked = true;
        }
    }

    static class CardWithChargeHandler {

        @CommandHandler
        String decide(CardCommand command) {
            return "family";
        }

        @CommandHandler
        String charge(Charge command) {
            return "single";
        }
    }

    static class CreateOrUpdateCard {

        @CommandHandler
        static String create(CardCommand command) {
            return "created";
        }

        @CommandHandler
        String update(CardCommand command) {
            return "updated";
        }
    }

    sealed interface LoanCreation permits RequestLoan, ImportLoan {

        String loanId();
    }

    record RequestLoan(String loanId) implements LoanCreation {

    }

    record ImportLoan(String loanId) implements LoanCreation {

    }

    record LoanStarted(String loanId) {

    }

    static class Loan {

        @CommandHandler
        static String create(LoanCreation command, EventAppender appender) {
            return switch (command) {
                case RequestLoan request -> start(request.loanId(), appender);
                case ImportLoan imported -> start(imported.loanId(), appender);
            };
        }

        private static String start(String loanId, EventAppender appender) {
            appender.append(new LoanStarted(loanId));
            return loanId;
        }
    }

    abstract static class Account {

        @CommandHandler
        static String open(LoanCreation command, EventAppender appender) {
            appender.append(new LoanStarted(command.loanId()));
            return command.loanId();
        }
    }

    static class PersonalAccount extends Account {

    }

    static class BusinessAccount extends Account {

    }

    abstract static class Credit {

        @CommandHandler
        static String open(LoanCreation command) {
            return "super";
        }
    }

    static class ShortCredit extends Credit {

        @CommandHandler
        static String open(LoanCreation command) {
            return "short";
        }
    }

    static class LongCredit extends Credit {

        @CommandHandler
        static String open(LoanCreation command) {
            return "long";
        }
    }

    sealed interface VoucherCreation permits ReissueVoucher {

    }

    sealed interface VoucherUpdate permits ReissueVoucher {

    }

    record ReissueVoucher(String voucherId) implements VoucherCreation, VoucherUpdate {

    }

    static class Voucher {

        @CommandHandler
        static String create(VoucherCreation command) {
            return "created";
        }

        @CommandHandler
        String update(VoucherUpdate command) {
            return "updated";
        }
    }

    sealed interface TicketCreation permits OpenTicket {

    }

    sealed interface TicketUpdate permits ReopenTicket {

    }

    @Command(namespace = "tickets", name = "open")
    record OpenTicket(String ticketId) implements TicketCreation {

    }

    @Command(namespace = "tickets", name = "open")
    record ReopenTicket(String ticketId) implements TicketUpdate {

    }

    static class Ticket {

        @CommandHandler
        static String create(TicketCreation command) {
            return "created";
        }

        @CommandHandler
        String update(TicketUpdate command) {
            return "updated";
        }
    }

    static class Jar {

        @EntityMember
        private final ChargeableChip chip = new ChargeableChip();

        @CommandHandler
        String block(Block command) {
            return "parent";
        }
    }

    static class Tray {

        @EntityMember
        private final ChargeableChip chip = new ChargeableChip();

        @CommandHandler
        String decide(CardCommand command) {
            return "parent";
        }
    }

    abstract static class Pass {

    }

    static class DayPass extends Pass {

        @CommandHandler
        static String create(CardCommand command) {
            return "family";
        }
    }

    static class YearPass extends Pass {

        @CommandHandler
        static String create(Charge command) {
            return "single";
        }
    }

    static class ChargeableChip {

        @CommandHandler
        String charge(Charge command) {
            return "child";
        }
    }

    abstract static class Coupon {

    }

    static class CreatedCoupon extends Coupon {

        @CommandHandler
        static String create(VoucherCreation command) {
            return "created";
        }
    }

    static class UpdatedCoupon extends Coupon {

        @CommandHandler
        static String create(VoucherUpdate command) {
            return "updated";
        }
    }

    sealed interface WalletCommand permits OpenWallet, TopUp {

    }

    record OpenWallet(@TargetEntityId String walletId) implements WalletCommand {

    }

    record TopUp(@TargetEntityId String target, int amount) implements WalletCommand {

    }

    record Wallet(String id) {

    }

    record WalletDecided(String walletId) {

    }

    static class WalletDecider {

        @CommandHandler
        String decide(WalletCommand command, @InjectEntity Wallet wallet, EventAppender appender) {
            appender.append(new WalletDecided(wallet.id()));
            return switch (command) {
                case OpenWallet open -> "opened " + wallet.id();
                case TopUp topUp -> "topped up " + wallet.id() + " by " + topUp.amount();
            };
        }
    }
}
