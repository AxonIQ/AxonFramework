package org.axonframework.messaging.commandhandling.interception;

import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.core.EmptyApplicationContext;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.unitofwork.SimpleUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.TransactionalUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.transaction.Transaction;
import org.axonframework.messaging.core.unitofwork.transaction.TransactionManager;
import org.junit.jupiter.api.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * Probe, not a test: N commands wait on one key behind a blocked command on their own (virtual) threads, each wait is
 * interrupted, then the blocked command completes. Does a command arriving afterwards still get its turn?
 */
class ChainProbeTest {

    static final CommandMessage CMD = new GenericCommandMessage(new MessageType("command"), "payload");

    @Test
    void interruptedWaitersChain() throws Exception {
        for (long stack : new long[]{256 * 1024, 512L * 1024 * 1024}) {
            for (int n : new int[]{2000, 10000}) {
                System.out.println("PROBE chain n=" + n + " first-command stack=" + stack / 1024 + "KiB: " + runChain(n, stack));
            }
        }
    }

    String runChain(int n, long stack) throws Exception {
        TransactionManager tm = new TransactionManager() {
            @Override public Transaction startTransaction() {
                return new Transaction() {
                    @Override public void commit() { }
                    @Override public void rollback() { }
                };
            }
            @Override public boolean requiresSameThreadInvocations() { return true; }
        };
        UnitOfWorkFactory factory = new TransactionalUnitOfWorkFactory(tm, new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE));
        var interceptor = new CommandSequencingInterceptor<CommandMessage>((c, ctx) -> Optional.of("key"));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor();
        FutureTask<Object> firstRun = new FutureTask<>(() -> factory.create().executeWithResult(ctx -> interceptor.interceptOnHandle(CMD, ctx, (m, c) -> {
            firstStarted.countDown();
            try { releaseFirst.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return MessageStream.empty();
        }).first().asCompletableFuture()).join());
        new Thread(null, firstRun, "first", stack).start();
        firstStarted.await();
        List<Thread> waiters = new CopyOnWriteArrayList<>();
        List<CompletableFuture<?>> results = new CopyOnWriteArrayList<>();
        for (int i = 0; i < n; i++) {
            CountDownLatch registered = new CountDownLatch(1);
            CompletableFuture<Object> r = new CompletableFuture<>();
            results.add(r);
            Thread t = Thread.ofVirtual().start(() -> {
                registered.countDown();
                factory.create().executeWithResult(ctx -> interceptor.interceptOnHandle(CMD, ctx, (m, c) -> MessageStream.empty())
                                                                    .first().asCompletableFuture())
                       .whenComplete((v, e) -> { if (e != null) r.completeExceptionally(e); else r.complete(v); });
            });
            waiters.add(t);
            registered.await();
            // wait until it parks in the interceptor, keeping arrival order
            long deadline = System.currentTimeMillis() + 2000;
            while (t.getState() != Thread.State.WAITING && System.currentTimeMillis() < deadline) { Thread.onSpinWait(); }
        }
        waiters.forEach(Thread::interrupt);
        long failed = 0;
        for (CompletableFuture<?> r : results) {
            try { r.get(10, TimeUnit.SECONDS); } catch (ExecutionException e) { failed++; }
        }
        CompletableFuture<Object> last = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> factory.create().executeWithResult(
                ctx -> interceptor.interceptOnHandle(CMD, ctx, (m, c) -> MessageStream.empty()).first().asCompletableFuture())
                .whenComplete((v, e) -> { if (e != null) last.completeExceptionally(e); else last.complete(v); }));
        Thread.sleep(200);
        Throwable soe = null;
        try {
            releaseFirst.countDown();
        } catch (Throwable t) { soe = t; }
        String lastOutcome;
        try {
            last.get(10, TimeUnit.SECONDS);
            lastOutcome = "command after the chain handled";
        } catch (TimeoutException e) {
            lastOutcome = "command after the chain STUCK >10s";
        } catch (ExecutionException e) {
            lastOutcome = "command after the chain failed: " + e.getCause();
        }
        String firstOutcome;
        try { firstRun.get(5, TimeUnit.SECONDS); firstOutcome = "first ok"; }
        catch (ExecutionException e) { firstOutcome = "first threw " + e.getCause().getClass().getSimpleName(); }
        catch (TimeoutException e) { firstOutcome = "first still running"; }
        vt.shutdownNow();
        return firstOutcome + "; " + "interrupted waiters failed=" + failed + "/" + n + "; " + lastOutcome + (soe != null ? " ; " + soe : "");
    }
}
