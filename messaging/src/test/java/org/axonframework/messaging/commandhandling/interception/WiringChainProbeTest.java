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
 * Probe, not a test: the interrupted-waits chain through the wiring users get. MessagingConfigurer defaults
 * (SimpleCommandBus handling on the caller thread, CommandSequencingInterceptor with RoutingKeySequencingPolicy,
 * TransactionalUnitOfWorkFactory, TimeoutUnitOfWorkFactory), a TransactionManager that requires same-thread
 * invocations (like SpringTransactionManager), and the JVM's default thread stack size (no -Xss).
 * <p>
 * The first command's handler spins and ignores interrupts (a stand-in for an uninterruptible JDBC read), so it outlives
 * the timeouts of N commands waiting behind it on one routing key. After all N failed, it returns; then one more
 * command arrives on the key. "handled" means the key still works, "WEDGED" means it does not.
 * <p>
 * System properties: probe.n (comma list), probe.timeoutMs (default: the framework default, 60000),
 * probe.firstThread (platform|virtual), probe.waiterThread (platform|virtual).
 */
class WiringChainProbeTest {

    static final QualifiedName NAME = new QualifiedName("probe.Cmd");

    static class ThreadBoundTx implements TransactionManager {
        final ThreadLocal<Boolean> bound = new ThreadLocal<>();
        @Override public Transaction startTransaction() {
            bound.set(true);
            return new Transaction() {
                @Override public void commit() { bound.remove(); }
                @Override public void rollback() { bound.remove(); }
            };
        }
        @Override public boolean requiresSameThreadInvocations() { return true; }
    }

    @Test
    void interruptedWaitsChainThroughTheWiring() throws Exception {
        String timeoutProp = System.getProperty("probe.timeoutMs");
        boolean firstVirtual = "virtual".equals(System.getProperty("probe.firstThread", "platform"));
        boolean waitersVirtual = "virtual".equals(System.getProperty("probe.waiterThread", "virtual"));
        for (String n : System.getProperty("probe.n", "1000").split(",")) {
            System.out.println("PROBE wiring n=" + n + " timeoutMs=" + (timeoutProp == null ? "default(60000)" : timeoutProp)
                                       + " first=" + (firstVirtual ? "virtual" : "platform")
                                       + " waiters=" + (waitersVirtual ? "virtual" : "platform") + ": "
                                       + run(Integer.parseInt(n.trim()),
                                             timeoutProp == null ? null : Integer.parseInt(timeoutProp),
                                             firstVirtual, waitersVirtual));
        }
    }

    String run(int n, Integer timeoutMs, boolean firstVirtual, boolean waitersVirtual) throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch handledLast = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean releaseFirst = new java.util.concurrent.atomic.AtomicBoolean();
        MessagingConfigurer configurer = MessagingConfigurer.create();
        configurer.componentRegistry(cr -> cr.registerComponent(TransactionManager.class, c -> new ThreadBoundTx()));
        if (timeoutMs != null) {
            var settings = new TaskTimeoutSettings(timeoutMs, timeoutMs, 1000);
            configurer.componentRegistry(cr -> cr.registerComponent(
                    TimeoutUnitOfWorkFactoryConfiguration.class,
                    c -> new TimeoutUnitOfWorkFactoryConfiguration(settings, TaskTimeoutSettings.DISABLED,
                                                                   TaskTimeoutSettings.DISABLED, Map.of())));
        }
        configurer.registerCommandHandlingModule(
                CommandHandlingModule.named("probe").commandHandlers().commandHandler(NAME, (cmd, ctx) -> {
                    String who = (String) cmd.payload();
                    if (who.equals("first")) {
                        firstStarted.countDown();
                        while (!releaseFirst.get()) { Thread.onSpinWait(); } // ignores its own timeout interrupt
                    } else if (who.equals("last")) {
                        handledLast.countDown();
                    }
                    return MessageStream.empty().cast();
                }));
        AxonConfiguration config = configurer.build();
        config.start();
        try {
            CommandBus bus = config.getComponent(CommandBus.class);
            java.util.function.Function<String, CompletableFuture<String>> dispatch = payload -> {
                CompletableFuture<String> outcome = new CompletableFuture<>();
                Runnable task = () -> {
                    try {
                        bus.dispatch(new GenericCommandMessage(new MessageType(NAME), payload, Map.of(), "tenant-1", null),
                                     null).get(5, TimeUnit.MINUTES);
                        outcome.complete("ok");
                    } catch (ExecutionException e) {
                        outcome.complete("failed " + e.getCause().getClass().getSimpleName());
                    } catch (Throwable t) {
                        outcome.complete("error " + t);
                    }
                };
                start(task, payload.equals("first") ? firstVirtual : waitersVirtual);
                return outcome;
            };
            CompletableFuture<String> first = dispatch.apply("first");
            if (!firstStarted.await(10, TimeUnit.SECONDS)) {
                return "first never started";
            }
            long t0 = System.currentTimeMillis();
            List<CompletableFuture<String>> waiters = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                waiters.add(dispatch.apply("waiter-" + i));
            }
            long dispatchMs = System.currentTimeMillis() - t0;
            long waitBound = (timeoutMs == null ? 60_000 : timeoutMs) * 2L + 5_000;
            try {
                CompletableFuture.allOf(waiters.toArray(CompletableFuture[]::new)).get(waitBound, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // on main a timed-out waiter is not released: it waits for the first command
            }
            Map<String, Long> waiterOutcomes = new TreeMap<>();
            waiters.forEach(w -> waiterOutcomes.merge(w.isDone() ? w.join() : "still waiting", 1L, Long::sum));
            releaseFirst.set(true);
            String firstOutcome = first.get(2, TimeUnit.MINUTES);
            CompletableFuture<String> last = dispatch.apply("last");
            boolean lastHandled = handledLast.await(15, TimeUnit.SECONDS);
            String lastOutcome = lastHandled ? last.get(1, TimeUnit.MINUTES) : "not handled within 15 s";
            return "dispatch " + n + " waiters took " + dispatchMs + " ms; waiters " + waiterOutcomes + "; first "
                    + firstOutcome + "; last " + (lastHandled ? "handled (" + lastOutcome + ")" : "WEDGED, " + lastOutcome);
        } finally {
            releaseFirst.set(true);
            config.shutdown();
        }
    }

    private static Thread start(Runnable task, boolean virtual) {
        return virtual ? Thread.ofVirtual().start(task) : Thread.ofPlatform().daemon().start(task);
    }
}
