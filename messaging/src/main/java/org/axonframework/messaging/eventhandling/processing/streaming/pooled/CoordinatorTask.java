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

package org.axonframework.messaging.eventhandling.processing.streaming.pooled;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * A task to be consumed by a {@link Coordinator} during its main coordination task.
 *
 * @author Steven van Beelen
 * @see Coordinator
 * @since 4.5
 */
abstract class CoordinatorTask {

    /**
     * Ceiling on the re-claim block of the segment(s) whose
     * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken} a {@link SplitTask}
     * or {@link MergeTask} is about to rewrite, both the block the {@link Coordinator} puts on the segments it releases
     * for the task and the block the task puts on them itself.
     * <p>
     * The block stops the {@code Coordinator} running the task from claiming a segment while that segment's token is
     * being deleted and re-initialized. Both blocks are cleared once the task's {@link #task()} completes, whether it
     * succeeded, failed, or threw before its completion handler was attached, and the {@code Coordinator} also clears
     * its block when it abandons the task on shutdown.
     * <p>
     * The ceiling is reached in two cases: by a task whose future never completes at all, and by the block the
     * {@code Coordinator} put on a segment it released for a task that still waits for the release of another segment
     * once the ceiling has passed. Neither is permanent, as the {@code Coordinator} ignores a block whose deadline has
     * passed. In the second case it may claim the segment again, and releases it once more before the task runs.
     * <p>
     * The block is scoped to a single {@code Coordinator}: it stops <em>this</em> processor instance from re-claiming
     * the segment, and does not stop another instance from claiming it mid-split or mid-merge.
     */
    static final Duration RECLAIM_BLOCK_TIMEOUT = Duration.ofSeconds(60);

    private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    private final CompletableFuture<Boolean> result;
    private final String name;

    /**
     * Construct a {@link CoordinatorTask}. The given {@code result} will be completed exceptionally or successfully
     * through the {@link #complete(Boolean, Throwable)} method.
     *
     * @param result the {@link CompletableFuture} to complete exceptionally or successfully
     * @param name   the name of the {@link Coordinator} this instruction will be ran in
     */
    protected CoordinatorTask(CompletableFuture<Boolean> result, String name) {
        this.result = result;
        this.name = name;
    }

    /**
     * Runs the {@link #task()} of this {@link CoordinatorTask}. Ensures the outcome is correctly reflected through
     * invoking the {@link #complete(Boolean, Throwable)}.
     *
     * @return the {@link CompletableFuture} provided in the constructor, to attach tasks to be performed after
     * completion
     */
    CompletableFuture<Boolean> run() {
        try {
            task().whenComplete(this::complete);
        } catch (Exception e) {
            complete(null, e);
        }
        return result;
    }

    /**
     * The task this {@link CoordinatorTask} should perform.
     *
     * @return a {@link CompletableFuture} of {@link Boolean}, marking success or failure of the instruction with {@code
     * true} and {@code false} respectively
     */
    protected abstract CompletableFuture<Boolean> task();

    /**
     * Completes this {@link CoordinatorTask}'s {@link CompletableFuture}. If the given {@code throwable} is not null,
     * {@link CompletableFuture#completeExceptionally(Throwable)} will be invoked on the {@code result}. Otherwise
     * {@link CompletableFuture#complete(Object)} will be invoked with the given {@code outcome}.
     * <p>
     * This method should be invoked as a follow up of a {@link #run()}.
     *
     * @param outcome   a {@link Boolean} defining whether the {@link #run()} ran successfully yes or no
     * @param throwable a {@link Throwable} defining the error scenario the {@link #run()} ran into
     */
    void complete(Boolean outcome, Throwable throwable) {
        if (throwable != null) {
            logger.warn("Processor [{}] failed to run instruction - {}.", name, getDescription(), throwable);
            result.completeExceptionally(throwable);
        } else {
            result.complete(outcome);
        }
    }

    /**
     * Returns the work packages of the segments this {@link Coordinator} processes that this task gives up, as it
     * rewrites their tokens. The {@code Coordinator} releases these segments, storing their final progress and
     * notifying the segment release listeners, before it runs this task. It keeps their claims for this task to take
     * over.
     *
     * @return the work packages of the segments this task gives up, empty by default
     */
    List<WorkPackage> workPackagesToRelease() {
        return List.of();
    }

    /**
     * Indicates whether this task touches the claim or token of any of the given segments. The {@link Coordinator}
     * does not run a task touching a segment it is still releasing.
     *
     * @param segmentIds the identifiers of the segments being released
     * @return {@code true} if this task touches any of the given segments, {@code false} otherwise
     */
    abstract boolean touchesAnyOf(Set<Integer> segmentIds);

    /**
     * Returns the identifier of the segment this task was instructed for.
     *
     * @return the identifier of the segment this task was instructed for
     */
    abstract int segmentId();

    /**
     * Indicates whether this task and the given {@code other} task may touch the same segment, in which case they run
     * in the order they were given.
     *
     * @param other the task to compare with
     * @return {@code true} if both tasks may touch the same segment, {@code false} otherwise
     */
    boolean conflictsWith(CoordinatorTask other) {
        return touchesAnyOf(Set.of(other.segmentId())) || other.touchesAnyOf(Set.of(segmentId()));
    }

    /**
     * Shortly describes this {@link CoordinatorTask}.
     *
     * @return a short description of this {@link CoordinatorTask}
     */
    abstract String getDescription();
}
