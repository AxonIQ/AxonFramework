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

package org.axonframework.eventsourcing.tracing;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.configuration.BaseModule;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.Snapshotting;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.snapshot.api.Snapshot;
import org.axonframework.eventsourcing.snapshot.api.SnapshotMatch;
import org.axonframework.eventsourcing.snapshot.api.SnapshotQuery;
import org.axonframework.eventsourcing.snapshot.inmemory.InMemorySnapshotStore;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.tracing.SpanFactory;
import org.axonframework.messaging.tracing.support.TestSpanFactory;
import org.axonframework.modelling.SimpleStateManager;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probes which tracing spans record an exception while an event-sourced entity with snapshotting is loaded through the
 * configuration users get: {@link EventSourcingConfigurer} with a {@link SpanFactory} and a {@link SnapshotStore}.
 * <p>
 * A load that ends well must not leave a span with an exception behind: tracing backends count such a span as an
 * error. The tests pin which normal situations do and which do not.
 */
class ExpectedMissSpanStatusTest {

    private static final String ID = "account-1";

    private TestSpanFactory spanFactory;
    private InMemorySnapshotStore snapshotStore;
    private AtomicReference<QualifiedName> storedSnapshotName;
    private AxonConfiguration configuration;
    private CommandGateway commandGateway;

    @BeforeEach
    void setUp() {
        spanFactory = new TestSpanFactory();
        snapshotStore = new InMemorySnapshotStore();
        storedSnapshotName = new AtomicReference<>();
    }

    @AfterEach
    void tearDown() {
        if (configuration != null) {
            configuration.shutdown();
        }
    }

    @Nested
    class CommandHandlerOnTheEntity {

        @BeforeEach
        void start() {
            startWith(null);
        }

        @Test
        void firstLoadWithoutSnapshotRecordsNoException() {
            // given
            send(new OpenAccount(ID));
            spanFactory.reset();

            // when the entity is loaded for the first time, and no snapshot exists yet
            send(new Deposit(ID, 10));

            // then
            System.out.println("[probe] entity handler, first load, no snapshot:\n" + spanFactory.describeSpans());
            assertThat(snapshotStore.load(storedSnapshotName.get(), ID, null).join()).isNotNull();
            assertThat(spanFactory.spansWithException()).isEmpty();
        }

        @Test
        void loadFromSnapshotRecordsNoException() {
            // given
            send(new OpenAccount(ID));
            send(new Deposit(ID, 10));
            spanFactory.reset();

            // when
            send(new Deposit(ID, 5));

            // then
            System.out.println("[probe] entity handler, load from snapshot:\n" + spanFactory.describeSpans());
            assertThat(spanFactory.spansWithException()).isEmpty();
        }

        @Test
        void loadWithUnreadableSnapshotRecordsNoException() {
            // given a snapshot whose payload cannot be converted into the entity
            send(new OpenAccount(ID));
            send(new Deposit(ID, 10));
            Snapshot stored = snapshotStore.load(storedSnapshotName.get(), ID, null).join();
            snapshotStore.store(storedSnapshotName.get(), ID, stored.payload("not an account"), null).join();
            spanFactory.reset();

            // when the handler falls back to sourcing all events
            send(new Deposit(ID, 5));

            // then
            System.out.println("[probe] entity handler, unreadable snapshot:\n" + spanFactory.describeSpans());
            assertThat(spanFactory.spansWithException()).isEmpty();
        }
    }

    @Nested
    class InjectedEntityInACommandHandlingModule {

        @Test
        void loadAtDefaultsRecordsNoException() {
            // given a module without a StateManager of its own, so the root StateManager is used directly
            startWith(depositModule());
            send(new OpenAccount(ID));
            spanFactory.reset();

            // when
            send(new DepositViaModule(ID, 10));

            // then
            System.out.println("[probe] module handler, @InjectEntity, defaults:\n" + spanFactory.describeSpans());
            assertThat(spanFactory.spansWithException()).isEmpty();
        }

        @Test
        void loadThroughAModuleWithItsOwnStateManagerRecordsMissingRepositoryException() {
            // given a module that registers its own StateManager, which knows no repository for the entity
            CommandHandlingModule module = depositModule();
            ((BaseModule<?>) module).componentRegistry(
                    cr -> cr.registerComponent(StateManager.class, c -> SimpleStateManager.named("deposits"))
            );
            startWith(module);
            send(new OpenAccount(ID));
            spanFactory.reset();

            // when the module's handler loads the entity, which only the root configuration knows
            send(new DepositViaModule(ID, 10));

            // then the load succeeds through the parent StateManager, yet the child's span recorded the miss
            System.out.println("[probe] module handler, @InjectEntity, module StateManager:\n"
                                       + spanFactory.describeSpans());
            assertThat(spanFactory.spansWithException())
                    .containsExactly("StateManager.loadManagedEntity Account -> MissingRepositoryException");
        }

        private CommandHandlingModule depositModule() {
            return CommandHandlingModule.named("deposits")
                                        .commandHandlers()
                                        .autodetectedCommandHandlingComponent(c -> new DepositHandler())
                                        .build();
        }
    }

    private void startWith(CommandHandlingModule module) {
        EventSourcingConfigurer configurer =
                EventSourcingConfigurer.create()
                                       .componentRegistry(cr -> cr
                                               .registerComponent(SpanFactory.class, c -> spanFactory)
                                               .registerComponent(SnapshotStore.class, c -> recording(snapshotStore)))
                                       .registerEntity(EventSourcedEntityModule.autodetected(String.class,
                                                                                             Account.class));
        if (module != null) {
            configurer.registerCommandHandlingModule(() -> module);
        }
        configuration = configurer.start();
        commandGateway = configuration.getComponent(CommandGateway.class);
    }

    private SnapshotStore recording(InMemorySnapshotStore delegate) {
        return new SnapshotStore() {
            @Override
            public CompletableFuture<Void> store(QualifiedName qualifiedName, Object identifier,
                                                                      Snapshot snapshot,
                                                                      ProcessingContext context) {
                storedSnapshotName.set(qualifiedName);
                return delegate.store(qualifiedName, identifier, snapshot, context);
            }

            @Override
            public CompletableFuture<SnapshotMatch> load(
                    List<SnapshotQuery> queries,
                    Object identifier,
                    ProcessingContext context) {
                return delegate.load(queries, identifier, context);
            }

            @Override
            @SuppressWarnings("removal")
            public CompletableFuture<Snapshot> load(QualifiedName qualifiedName, Object identifier,
                                                                         ProcessingContext context) {
                return delegate.load(qualifiedName, identifier, context);
            }

            @Override
            public void describeTo(ComponentDescriptor descriptor) {
                descriptor.describeWrapperOf(delegate);
            }
        };
    }

    private void send(Object command) {
        commandGateway.send(command).getResultMessage().orTimeout(5, TimeUnit.SECONDS).join();
    }

    record OpenAccount(@TargetEntityId String id) {

    }

    record Deposit(@TargetEntityId String id, int amount) {

    }

    record DepositViaModule(@TargetEntityId String id, int amount) {

    }

    record AccountOpened(@EventTag(key = "Account") String id) {

    }

    record Deposited(@EventTag(key = "Account") String id, int amount) {

    }

    @EventSourcedEntity(tagKey = "Account")
    @Snapshotting(afterEvents = 1)
    static class Account {

        int balance;

        @EntityCreator
        Account() {
        }

        @CommandHandler
        static void handle(OpenAccount command, EventAppender appender) {
            appender.append(new AccountOpened(command.id()));
        }

        @CommandHandler
        void handle(Deposit command, EventAppender appender) {
            appender.append(new Deposited(command.id(), command.amount()));
        }

        @EventSourcingHandler
        void on(AccountOpened event) {
        }

        @EventSourcingHandler
        void on(Deposited event) {
            balance += event.amount();
        }
    }

    static class DepositHandler {

        @CommandHandler
        void handle(DepositViaModule command, @InjectEntity Account account, EventAppender appender) {
            appender.append(new Deposited(command.id(), command.amount()));
        }
    }
}
