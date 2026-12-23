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
package org.axonframework.messaging.core.timeout;

import org.axonframework.common.BuilderUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Represents a task with a timeout.
 * <p>
 * Every {@link Thread} bound via {@link #bindToCurrentThread()} will be interrupted when the {@code timeout} is
 * reached, since more than one may be executing work guarded by this task at the same time. If the
 * {@code warningThreshold} is lower than the timeout, warnings will be logged at the configured {@code warningInterval}
 * until the timeout is reached. All times are in milliseconds.
 * <p>
 * Warning logging will include the task's name, the current time taken by the task and its remaining time to execute.
 * The stack trace of every currently bound thread will also be included in the log, up to the point where the task was
 * started.
 * <p>
 * Once the {@code timeout} is reached, a message will be logged with the current stack trace of every currently bound
 * thread, and each of them will be interrupted. If the task is completed before the timeout, the task should be marked
 * as completed.
 * <p>
 * An interrupt only reaches work that holds a thread. Work that returned a result that is still pending holds none, so
 * the {@link #onTimeout(Runnable) timeout listeners} are invoked once the {@code timeout} is reached, to end that work
 * as well. They are invoked also when something else interrupted the task before. A listener registered after the
 * {@code timeout} was reached is invoked right away, and none is invoked when the task is completed in time.
 *
 * @author Mitchell Herrijgers
 * @since 4.11.0
 */
class AxonTimeLimitedTask {

    private final String taskName;
    private final int timeout;
    private final int warningThreshold;
    private final int warningInterval;
    private final ScheduledExecutorService scheduledExecutorService;
    private final Logger logger;
    private final Object lock = new Object();
    @Nullable
    private final String callerClassName; // stored as name to avoid getName() on every stack frame check
    private final Set<Thread> activeThreads = ConcurrentHashMap.newKeySet();
    // Both guarded by the lock, so a listener is either registered before the timeout is reached and invoked by it, or
    // invoked on registration. It is never missed and never invoked twice.
    private final List<Runnable> timeoutListeners = new ArrayList<>();
    private boolean timeoutReached = false;

    // These fields are written by the janitor thread (scheduled warnings/interrupts) and read by the handling
    // thread (or vice versa), so they must be volatile to guarantee cross-thread visibility. Without it, a write
    // from one thread is not guaranteed to be observed by the other, allowing a fired timeout to be misreported
    // as a bare InterruptedException instead of the intended AxonTimeoutException.
    private volatile boolean completed = false;
    private volatile boolean interrupted = false;
    private volatile boolean interruptedExternally = false;
    // Volatile so startIfNotStarted()'s lock-free fast path can observe another thread's completed start promptly.
    private volatile long startTimeMs = -1;
    @Nullable
    private volatile Future<?> currentScheduledFuture = null;

    /**
     * Creates a new {@code AxonTimeLimitedTask} for the given {@code task} with the given {@code timeout},
     * {@code warningThreshold} and {@code warningInterval}. For scheduling, the provided
     * {@code scheduledExecutorService} will be used. To log warnings and errors, the provided {@code logger} will be
     * used.
     * <p>
     * Runs the provided task on the current thread after scheduling a timeout and warnings on the provided
     * {@code scheduledExecutorService}. It is <b>strongly</b> recommended that this {@code scheduledExecutorService} is
     * the instance registered in the current {@code Configuration} based on {@link AxonTaskJanitor#executorComponent()}
     * at all times and for each task, to ensure a single executor that is tied to the lifecycle of that
     * {@code Configuration} is used throughout.
     *
     * @param taskName                 the task's name to be included in the logging
     * @param timeout                  the timeout in milliseconds
     * @param warningThreshold         the threshold in milliseconds after which a warning is logged. Setting this to a
     *                                 value equal or higher than {@code timeout} will disable warnings
     * @param warningInterval          the interval in milliseconds between warnings
     * @param scheduledExecutorService the executor service to schedule the timeout and warnings
     * @param logger                   the logger to log the warnings and errors
     */
    public AxonTimeLimitedTask(String taskName,
                               int timeout,
                               int warningThreshold,
                               int warningInterval,
                               ScheduledExecutorService scheduledExecutorService,
                               Logger logger) {
        this(taskName, timeout, warningThreshold, warningInterval, scheduledExecutorService, logger, null);
    }

    /**
     * Creates a new {@code AxonTimeLimitedTask} for the given {@code task} with the given {@code timeout},
     * {@code warningThreshold} and {@code warningInterval}. For scheduling, the provided
     * {@code scheduledExecutorService} will be used. To log warnings and errors, the provided {@code logger} will be
     * used.
     * <p>
     * The {@code callerClass} is used to trim the stack trace in timeout/warning logs, cutting off framework internals
     * below the caller. If you do not need trimming, use
     * {@link #AxonTimeLimitedTask(String, int, int, int, ScheduledExecutorService, Logger)}.
     *
     * @param taskName                 the task's name to be included in the logging
     * @param timeout                  the timeout in milliseconds
     * @param warningThreshold         the threshold in milliseconds after which a warning is logged. Setting this to a
     *                                 value equal or higher than {@code timeout} will disable warnings
     * @param warningInterval          the interval in milliseconds between warnings
     * @param scheduledExecutorService the executor service to schedule the timeout and warnings
     * @param logger                   the logger to log the warnings and errors
     * @param callerClass              the class of the direct caller, used to trim the stack trace in timeout/warning
     *                                 logs
     */
    public AxonTimeLimitedTask(String taskName,
                               int timeout,
                               int warningThreshold,
                               int warningInterval,
                               ScheduledExecutorService scheduledExecutorService,
                               Logger logger,
                               @Nullable Class<?> callerClass) {
        BuilderUtils.assertNonEmpty(taskName, "The task name may not be empty or null.");
        this.taskName = taskName;
        this.timeout = timeout;
        this.warningThreshold = warningThreshold;
        this.warningInterval = warningInterval;
        this.scheduledExecutorService = Objects.requireNonNull(
                scheduledExecutorService, "The scheduled executor service may not be null."
        );
        this.logger = Objects.requireNonNull(logger, "The logger may not be null.");
        this.callerClassName = callerClass != null ? callerClass.getName() : null;
    }

    /**
     * Starts the task, scheduling the first warning or immediate interrupt.
     * <p>
     * Once the task is completed, the {@link #complete()} method should be called. At completion, the caller should
     * also call {@link #ensureNoInterruptionWasSwallowed()} to ensure that any swallowed interruptions are properly
     * handled. In addition, any exceptions thrown during the handling of the message should be passed to
     * {@link #detectInterruptionInsteadOfException(Exception)} to ensure that the proper error status is restored.
     */
    public void start() {
        if (startTimeMs != -1) {
            throw new IllegalStateException("Task can only be run once");
        }
        startTimeMs = System.currentTimeMillis();

        if (warningThreshold < 0 || warningThreshold >= timeout) {
            scheduleImmediateInterrupt();
        } else {
            scheduleFirstWarning();
        }
    }

    /**
     * Starts the task, exactly as {@link #start()} does, unless it was already started, in which case this method is a
     * no-op instead of throwing.
     */
    public void startIfNotStarted() {
        if (startTimeMs != -1) {
            // Lock-free fast path for the common case: every invocation after the first.
            return;
        }
        synchronized (lock) {
            if (startTimeMs != -1) {
                return;
            }
            start();
        }
    }

    /**
     * Registers the current {@link Thread} as one that is about to run work guarded by this task.
     * <p>
     * Call this from the {@code Thread} that will actually perform the work, immediately before doing so, so a fired
     * timeout interrupts every thread genuinely executing it. Pair with {@link #unbind(Thread)}, passing the same
     * {@code Thread}, once that work completes.
     */
    void bindToCurrentThread() {
        activeThreads.add(Thread.currentThread());
    }

    /**
     * Unregisters the given {@code thread} as no longer executing work guarded by this task.
     * <p>
     * Takes an explicit {@code thread} rather than defaulting to {@link Thread#currentThread()} because completion may
     * be observed on a different thread than the one that was bound to do the work.
     *
     * @param thread the thread to unregister, as previously passed to {@link #bindToCurrentThread()}
     */
    void unbind(Thread thread) {
        activeThreads.remove(thread);
    }

    /**
     * Registers a {@code listener} that is invoked when the {@code timeout} is reached, after every bound thread was
     * interrupted. When the {@code timeout} was reached already, the {@code listener} is invoked right away, on the
     * calling thread.
     * <p>
     * An interrupt only reaches work that holds a {@link Thread}. Work that returned a result that is still pending
     * holds none, so this is the only way to end it at the timeout. At the timeout the {@code listener} is invoked on
     * the thread of the {@code scheduledExecutorService}, which fires the timeout of every other task as well, so it
     * must return quickly.
     * <p>
     * A {@code listener} should not throw. An exception it does throw is logged and otherwise ignored, so that the
     * other listeners are still invoked.
     *
     * @param listener the listener to invoke when the timeout is reached
     */
    void onTimeout(Runnable listener) {
        synchronized (lock) {
            if (!timeoutReached) {
                timeoutListeners.add(listener);
                return;
            }
        }
        invokeTimeoutListener(listener);
    }

    private void invokeTimeoutListener(Runnable listener) {
        try {
            listener.run();
        } catch (Exception e) {
            logger.warn("{} failed to invoke a timeout listener. Continuing with the next one.", taskName, e);
        }
    }

    /**
     * Marks the task as completed. Cancels the current future warning or interrupt if any exists.
     * <p>
     * If the scheduled interrupt lambda won a race against this call -- i.e., it already set the interrupt flag on the
     * task thread before {@code complete()} could cancel it -- the interrupt is cleared here so it does not leak into
     * the caller's subsequent code. An interrupt {@link #ensureNoInterruptionWasSwallowed() detected as external} is
     * left untouched: it was not raised by this task's own scheduled interrupt, so it must survive for the caller to
     * observe instead of being silently swallowed here.
     */
    public void complete() {
        synchronized (lock) {
            completed = true;
            if (currentScheduledFuture != null) {
                currentScheduledFuture.cancel(false);
                currentScheduledFuture = null;
            }
            if (interrupted && !interruptedExternally) {
                interrupted = false;
                Thread.interrupted(); // clear the spurious flag set by the racing lambda
            }
        }
        if (logger.isTraceEnabled()) {
            logger.trace("{} completed", taskName);
        }
    }

    /**
     * Even though the task was processed successfully, it might have been interrupted while processing, and the
     * exception might have been caught and swallowed by a lower component.
     * <p>
     * This happens, for example, by the {@code LoggingErrorHandler} , which is the default in event processors.
     * <p>
     * This function checks if the task was interrupted, and if so, it throws an {@link AxonTimeoutException} to
     * indicate that the processing was aborted due to a timeout. If the task was not interrupted, it checks if the
     * thread was interrupted. If it was, it throws an {@link InterruptedException} to indicate that the processing was
     * aborted due to an interrupt. This effectively restores the proper error status, so upper components can handle
     * it.
     *
     * @throws InterruptedException when the thread was interrupted
     */
    public void ensureNoInterruptionWasSwallowed() throws InterruptedException {
        if (isInterrupted()) {
            AxonTaskJanitor.LOGGER.info(
                    "Task [{}] was completed successfully, but was interrupted by the janitor because it was processing for too long. "
                            + "The exception was swallowed by a lower component. Throwing TimeoutException.",
                    getTaskName()
            );
            //noinspection ResultOfMethodCallIgnored
            Thread.interrupted(); // Clear the interrupt status
            throw new AxonTimeoutException(String.format("%s has timed out", getTaskName()));
        } else if (Thread.interrupted()) {
            // Something was interrupted while processing the task, so we don't need to interrupt it ourselves anymore.
            this.interrupted = true;
            this.interruptedExternally = true;
            Thread.currentThread().interrupt();
            throw new InterruptedException(String.format("%s was interrupted", getTaskName()));
        }
    }

    /**
     * If an exception is thrown during the handling of the message, and it bubbles up, we check if the thread was
     * interrupted.
     * <p>
     * If it was, we check if the task was interrupted as well. If both hold true, that must mean the exception was
     * caused by the interruption of the task, and a {@link AxonTimeoutException} is returned to indicate that the
     * processing was aborted due to a timeout. If the thread was not interrupted, the original exception is returned.
     * <p>
     * This might happen if someone catches the {@link InterruptedException} and wraps it using a different exception,
     * or throws a different exception altogether.
     * <p>
     * Creators of this task should use this method in their catch block to ensure that the exception is properly
     * handled and the interrupt status is restored.
     *
     * @param e the exception that was thrown during the handling of the message
     * @return the exception that should be thrown instead
     */
    public Exception detectInterruptionInsteadOfException(Exception e) {
        if (interruptedExternally) {
            // Keep the interruption status of the thread intact, as it was interrupted by the ensureNoInterruptionWasSwallowed function
            Thread.currentThread().interrupt();
            return e;
        }
        if (!Thread.interrupted() && !(e instanceof InterruptedException) && !isInterrupted()) {
            return e;
        }
        if (isInterrupted()) {
            return new AxonTimeoutException(String.format("%s has timed out.", getTaskName()));
        } else {
            // If the task was interrupted, we restore the interrupt status and rethrow the exception
            Thread.currentThread().interrupt();
            return new InterruptedException(String.format("%s was interrupted.", getTaskName()));
        }
    }

    /**
     * When a warning has not been configured, this method schedules an interrupt immediately for the timeout.
     */
    private void scheduleImmediateInterrupt() {
        if (logger.isTraceEnabled()) {
            logger.trace("{} will be interrupted after [{}ms]", taskName, timeout);
        }
        scheduleInterrupt(timeout);
    }

    /**
     * Schedules the first warning for the task. This warning will be issued after the configured
     * {@code warningThreshold}
     */
    private void scheduleFirstWarning() {
        if (logger.isTraceEnabled()) {
            logger.trace("{} will be interrupted in [{}ms]. First warning will be issued in [{}ms].",
                         taskName, timeout, warningThreshold);
        }
        scheduleWarning(warningThreshold);
    }

    /**
     * Schedule a subsequent warning for the task after the configured {@code timeout}. Once the warning time is
     * reached, it will log a warning (if the task is not completed yet) and schedule the next warning or the timeout
     * interrupt.
     * <p>
     * If the underlying {@code scheduledExecutorService} rejects the scheduling attempt (for example, because it has
     * been shut down), this task's timeout is not enforced: a warning is logged and the exception is not propagated, so
     * a dead executor never breaks message handling.
     *
     * @param timeout The time in milliseconds before the warning should be scheduled
     */
    private void scheduleWarning(long timeout) {
        try {
            currentScheduledFuture = scheduledExecutorService.schedule(
                    () -> {
                        if (!completed) {
                            scheduleWarningOrInterrupt();
                        }
                    },
                    timeout,
                    TimeUnit.MILLISECONDS
            );
        } catch (RejectedExecutionException e) {
            logger.warn("{} could not schedule a warning because its executor is no longer accepting tasks. "
                                + "The timeout for this task will not be enforced.", taskName, e);
        }
    }

    /**
     * Schedules either a warning or interrupt, after the first warning has been issued.
     * <p>
     * Which of the two is scheduled depends on the time taken so far. If the remaining time is less than the warning
     * interval, an interrupt is scheduled. Otherwise, a warning is scheduled.
     */
    private void scheduleWarningOrInterrupt() {
        long takenTime = System.currentTimeMillis() - startTimeMs;
        List<Thread> threads = List.copyOf(activeThreads);
        String outcome = threads.isEmpty() ? "Will time out in" : "Will be interrupted in";
        logger.warn("""
                            {} is taking a long time to process. Current time: [{}ms]. {} [{}ms].
                            {}""",
                    taskName, takenTime, outcome, timeout - takenTime, describeThreads(threads));
        if (takenTime + warningInterval < timeout) {
            scheduleWarning(warningInterval);
        } else {
            scheduleInterrupt(timeout - takenTime);
        }
    }

    /**
     * Schedules an interrupt to the thread handling the message.
     * <p>
     * If the underlying {@code scheduledExecutorService} rejects the scheduling attempt (for example, because it has
     * been shut down), this task's timeout is not enforced: a warning is logged and the exception is not propagated, so
     * a dead executor never breaks message handling.
     *
     * @param remainingTimeout the time in milliseconds before the interrupt should be scheduled
     */
    private void scheduleInterrupt(long remainingTimeout) {
        try {
            currentScheduledFuture = scheduledExecutorService.schedule(() -> {
                List<Runnable> listeners = List.of();
                synchronized (lock) {
                    if (!completed && !timeoutReached) {
                        // An external interrupt detected by ensureNoInterruptionWasSwallowed() sets interrupted as
                        // well. The listeners still run then, since no interrupt reaches a pending result.
                        if (!interrupted) {
                            List<Thread> threads = List.copyOf(activeThreads);
                            if (threads.isEmpty()) {
                                logger.error("{} has exceeded its timeout of [{}ms]. No thread is processing it, as "
                                                     + "it is waiting for an asynchronous result. It fails with a "
                                                     + "timeout without waiting for that result.",
                                             taskName, timeout);
                            } else {
                                logger.error("{} has exceeded its timeout of [{}ms]. Interrupting thread(s).\n{}",
                                             taskName, timeout, describeThreads(threads));
                            }
                            interrupted = true;
                            activeThreads.forEach(Thread::interrupt);
                        }
                        timeoutReached = true;
                        listeners = List.copyOf(timeoutListeners);
                    }
                }
                // Outside the lock: a listener may end up calling complete(), from any thread.
                listeners.forEach(this::invokeTimeoutListener);
            }, remainingTimeout, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            logger.warn("{} could not schedule an interrupt because its executor is no longer accepting tasks. "
                                + "The timeout for this task will not be enforced.", taskName, e);
        }
    }

    private String describeThreads(List<Thread> threads) {
        if (threads.isEmpty()) {
            return "No thread is processing it, as it is waiting for an asynchronous result.";
        }
        StringBuilder sb = new StringBuilder();
        for (Thread thread : threads) {
            sb.append("Stacktrace of thread [").append(thread.getName()).append("]:\n");
            for (StackTraceElement element : thread.getStackTrace()) {
                sb.append(element).append("\n");
                if (element.getClassName().equals(callerClassName)) {
                    break;
                }
            }
        }
        return sb.toString();
    }

    /**
     * Returns whether the task has been completed. If the task was still running, or was interrupted, this will return
     * {@code false}.
     *
     * @return {@code true} if the task has been completed successfully, {@code false} otherwise
     */
    public boolean isCompleted() {
        return completed;
    }

    /**
     * Returns whether the task has been interrupted. If the task was still running, or was completed, this will return
     * {@code false}.
     *
     * @return {@code true} if the task has been interrupted, {@code false} otherwise
     */
    public boolean isInterrupted() {
        return interrupted;
    }

    /**
     * Returns the name of the task. This is used in logging to identify the task.
     *
     * @return the name of the task
     */
    public String getTaskName() {
        return taskName;
    }
}
