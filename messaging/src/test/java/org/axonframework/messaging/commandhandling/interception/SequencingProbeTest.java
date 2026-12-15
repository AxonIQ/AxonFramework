package org.axonframework.messaging.commandhandling.interception;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.commandhandling.CommandBus;
import org.axonframework.messaging.commandhandling.CommandResultMessage;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.configuration.MessagingConfigurer;
import org.axonframework.messaging.core.timeout.TaskTimeoutSettings;
import org.axonframework.messaging.core.timeout.TimeoutUnitOfWorkFactoryConfiguration;
import org.axonframework.messaging.core.unitofwork.transaction.Transaction;
import org.axonframework.messaging.core.unitofwork.transaction.TransactionManager;
import org.junit.jupiter.api.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * Probe, not a test: runs commands with one routing key through the default MessagingConfigurer wiring
 * (TransactionalUnitOfWorkFactory, TimeoutUnitOfWorkFactory, CommandSequencingInterceptor) and prints what happened.
 */
class SequencingProbeTest {

    static final QualifiedName NAME = new QualifiedName("probe.Cmd");

    static class ThreadBoundTx implements TransactionManager {
        final ThreadLocal<String> bound = new ThreadLocal<>();
        final boolean sameThread;
        volatile boolean rollbackThrows;
        final List<String> rollbacks = new CopyOnWriteArrayList<>();
        ThreadBoundTx(boolean sameThread) { this.sameThread = sameThread; }
        @Override public Transaction startTransaction() {
            bound.set(Thread.currentThread().getName());
            return new Transaction() {
                @Override public void commit() { bound.remove(); }
                @Override public void rollback() {
                    rollbacks.add(Thread.currentThread().getName() + " interrupted=" + Thread.currentThread().isInterrupted());
                    bound.remove();
                    if (rollbackThrows) { throw new IllegalStateException("rollback failed (probe)"); }
                }
            };
        }
        @Override public boolean requiresSameThreadInvocations() { return sameThread; }
    }

    record Outcome(String cmd, String dispatchThread, String handlerThread, String txOnHandlerThread, String result) {}

    static List<Outcome> run(ThreadBoundTx tx, TimeoutUnitOfWorkFactoryConfiguration timeouts,
                             long[] handlerMillis, long gapMillis) throws Exception {
        long[] gaps = new long[handlerMillis.length];
        java.util.Arrays.fill(gaps, gapMillis);
        return run(tx, timeouts, handlerMillis, gaps);
    }

    static List<Outcome> run(ThreadBoundTx tx, TimeoutUnitOfWorkFactoryConfiguration timeouts,
                             long[] handlerMillis, long[] gaps) throws Exception {
        Map<String, String[]> seen = new ConcurrentHashMap<>();
        MessagingConfigurer configurer = MessagingConfigurer.create();
        if (tx != null) {
            configurer.componentRegistry(cr -> cr.registerComponent(TransactionManager.class, c -> tx));
        }
        if (timeouts != null) {
            configurer.componentRegistry(cr -> cr.registerComponent(TimeoutUnitOfWorkFactoryConfiguration.class,
                                                                    c -> timeouts));
        }
        configurer.registerCommandHandlingModule(
                CommandHandlingModule.named("probe").commandHandlers().commandHandler(NAME, (cmd, ctx) -> {
                    String[] p = ((String) cmd.payload()).split(":");
                    seen.put(p[0], new String[]{Thread.currentThread().getName(),
                            tx == null ? "n/a" : String.valueOf(tx.bound.get())});
                    long end = System.currentTimeMillis() + Long.parseLong(p[1]);
                    while (System.currentTimeMillis() < end) { Thread.onSpinWait(); } // busy, ignores interrupts
                    if (p.length > 2) { throw new IllegalArgumentException("handler throws (probe) " + p[0]); }
                    return MessageStream.empty().cast();
                }));
        AxonConfiguration config = configurer.build();
        config.start();
        try {
            CommandBus bus = config.getComponent(CommandBus.class);
            ExecutorService pool = Executors.newCachedThreadPool();
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < handlerMillis.length; i++) {
                String name = "cmd" + (i + 1);
                String payload = name + ":" + Math.abs(handlerMillis[i]) + (handlerMillis[i] < 0 ? ":throw" : "");
                results.add(pool.submit(() -> {
                    Thread.currentThread().setName("dispatcher-" + name);
                    try {
                        CompletableFuture<CommandResultMessage> f = bus.dispatch(new GenericCommandMessage(
                                new MessageType(NAME), payload, Map.of(), "same-key", null), null);
                        String flag = " interruptFlagAfterDispatch=" + Thread.interrupted();
                        try {
                            f.get(10, TimeUnit.SECONDS);
                            return "ok" + flag;
                        } catch (ExecutionException e) {
                            Throwable c = e.getCause();
                            return "failed: " + c.getClass().getSimpleName() + ": " + c.getMessage() + flag;
                        }
                    } catch (TimeoutException e) {
                        return "HUNG >10s";
                    }
                }));
                Thread.sleep(gaps[i]);
            }
            List<Outcome> out = new ArrayList<>();
            for (int i = 0; i < results.size(); i++) {
                String name = "cmd" + (i + 1);
                String r = results.get(i).get();
                String[] s = seen.get(name);
                out.add(new Outcome(name, "dispatcher-" + name, s == null ? "-" : s[0], s == null ? "-" : s[1], r));
            }
            pool.shutdownNow();
            return out;
        } finally {
            config.shutdown();
        }
    }

    static void print(String title, List<Outcome> outcomes) {
        System.out.println("PROBE " + title);
        outcomes.forEach(o -> System.out.println("PROBE   " + o));
    }

    @Test
    void issueScenarioThreadBoundTransactionDefaults() throws Exception {
        int foreign = 0;
        int rounds = 5;
        for (int r = 0; r < rounds; r++) {
            List<Outcome> o = run(new ThreadBoundTx(true), null, new long[]{300, 10}, 50);
            if (r == 0) {
                print("issue scenario, thread-bound tx, default timeouts (round 1)", o);
            }
            Outcome second = o.get(1);
            if (!second.handlerThread().equals(second.dispatchThread())) {
                foreign++;
            }
        }
        System.out.println("PROBE issue scenario: second command handled on a foreign thread in " + foreign + " of "
                                   + rounds + " rounds");
    }

    @Test
    void noTransactionManagerDefaults() throws Exception {
        print("no TransactionManager, default timeouts", run(null, null, new long[]{300, 10}, 50));
    }

    @Test
    void waitingLongerThanCommandTimeoutThreadBoundTx() throws Exception {
        var timeouts = new TimeoutUnitOfWorkFactoryConfiguration(new TaskTimeoutSettings(1000, 5000, 1000),
                                                                 TaskTimeoutSettings.DISABLED,
                                                                 TaskTimeoutSettings.DISABLED, Map.of());
        print("thread-bound tx, command timeout 1000 ms, cmd1 700 ms, cmd2 700 ms, cmd3 waits ~1350 ms",
              run(new ThreadBoundTx(true), timeouts, new long[]{700, 700, 10}, 25));
    }

    @Test
    void waitingLongerThanCommandTimeoutNoTx() throws Exception {
        var timeouts = new TimeoutUnitOfWorkFactoryConfiguration(new TaskTimeoutSettings(1000, 5000, 1000),
                                                                 TaskTimeoutSettings.DISABLED,
                                                                 TaskTimeoutSettings.DISABLED, Map.of());
        print("no TransactionManager, command timeout 1000 ms, cmd1 700 ms, cmd2 700 ms, cmd3 waits ~1350 ms",
              run(null, timeouts, new long[]{700, 700, 10}, 25));
    }

    @Test
    void interruptedWaiterWithThrowingRollback() throws Exception {
        var timeouts = new TimeoutUnitOfWorkFactoryConfiguration(new TaskTimeoutSettings(1000, 5000, 1000),
                                                                 TaskTimeoutSettings.DISABLED,
                                                                 TaskTimeoutSettings.DISABLED, Map.of());
        ThreadBoundTx tx = new ThreadBoundTx(true);
        tx.rollbackThrows = true;
        // cmd1 900 ms; cmd2 arrives at 0, its own 1000 ms timeout fires while waiting only if cmd1 is slower
        // so cmd1 = 1500 ms busy (its own timeout cannot interrupt a busy loop); cmd3 arrives at ~1100 ms
        print("thread-bound tx, rollback throws, timeout 1000 ms, cmd1 busy 1500 ms, cmd2 at 100 ms waits and times out at ~1100 ms, cmd3 at ~1150 ms",
              run(tx, timeouts, new long[]{1500, 10, 10}, new long[]{100, 1050, 0}));
        System.out.println("PROBE   rollbacks: " + tx.rollbacks);
    }

    @Test
    void contendedHandlerThrowsSynchronously() throws Exception {
        ThreadBoundTx tx = new ThreadBoundTx(true);
        print("thread-bound tx, cmd1 300 ms, cmd2 waits then its handler throws, cmd3 waits behind cmd2",
              run(tx, null, new long[]{300, -10, 10}, 50));
        System.out.println("PROBE   rollbacks: " + tx.rollbacks);
    }
}
