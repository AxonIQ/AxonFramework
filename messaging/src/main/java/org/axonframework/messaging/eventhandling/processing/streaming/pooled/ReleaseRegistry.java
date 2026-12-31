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

import org.axonframework.common.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The release state of the segments of a {@link Coordinator}: which segments are being released right now, and which
 * are blocked from being claimed again and until when.
 * <p>
 * A segment is blocked from being claimed again by:
 * <ul>
 *     <li>a deadline, set through {@link #releaseUntil(int, Instant)} on request of a user, or through
 *     {@link #backOff(int)} when its {@link WorkPackage} was aborted,</li>
 *     <li>a {@link CoordinatorTask} it was released for, see {@link #blockForTask(CoordinatorTask, List)}.</li>
 * </ul>
 * These are kept apart, so that clearing the block of a task never clears a deadline a user asked for.
 * <p>
 * The {@link Coordinator} creates a single instance, to keep its release bookkeeping in one place.
 * <p>
 * This class is thread-safe. Every method is a single atomic operation on a {@link ConcurrentHashMap}, or a read that
 * tolerates concurrent changes.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@Internal
class ReleaseRegistry {

    private final Map<Integer, Instant> deadlines = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> lastBackOffSeconds = new ConcurrentHashMap<>();
    private final Map<Integer, CompletableFuture<Void>> inProgress = new ConcurrentHashMap<>();
    private final Map<CoordinatorTask, Map<Integer, Instant>> blockedUntilPerTask = new ConcurrentHashMap<>();
    private final Clock clock;

    /**
     * Constructs a {@code ReleaseRegistry} without any released segment.
     *
     * @param clock the {@link Clock} deadlines are compared with
     */
    ReleaseRegistry(Clock clock) {
        this.clock = clock;
    }

    /**
     * Blocks the segment with the given {@code segmentId} from being claimed until the given {@code deadline},
     * replacing an earlier deadline.
     *
     * @param segmentId the identifier of the segment to block
     * @param deadline  the moment until which the segment is not claimed
     */
    void releaseUntil(int segmentId, Instant deadline) {
        deadlines.put(segmentId, deadline);
    }

    /**
     * Returns the live deadlines per segment identifier. Handed to the {@link CoordinatorTask tasks}, which block the
     * segments whose tokens they rewrite and remove a deadline themselves.
     *
     * @return the live deadlines per segment identifier
     */
    Map<Integer, Instant> deadlines() {
        return deadlines;
    }

    /**
     * Doubles the back-off of the segment with the given {@code segmentId}, starting at 1 second and limited to 60
     * seconds, and blocks the segment from being claimed for that long. A deadline further away is kept.
     *
     * @param segmentId the identifier of the segment to back off from
     * @return the back-off applied and the resulting deadline
     */
    BackOff backOff(int segmentId) {
        int seconds = lastBackOffSeconds.compute(
                segmentId,
                (i, current) -> current == null ? 1 : Math.min(current * 2, 60)
        );
        Instant deadline = deadlines.compute(
                segmentId,
                (i, current) -> {
                    Instant nextBackOffRetry = clock.instant().plusSeconds(seconds);
                    return current != null && current.isAfter(nextBackOffRetry) ? current : nextBackOffRetry;
                }
        );
        return new BackOff(seconds, deadline);
    }

    /**
     * Forgets the back-off of the segment with the given {@code segmentId}, so that the next {@link #backOff(int)}
     * starts at 1 second again.
     *
     * @param segmentId the identifier of the segment to reset the back-off for
     */
    void resetBackOff(int segmentId) {
        lastBackOffSeconds.compute(segmentId, (i, current) -> null);
    }

    /**
     * Marks the segment with the given {@code segmentId} as being released, unless a release of it is in progress.
     *
     * @param segmentId the identifier of the segment being released
     * @param release   the {@link CompletableFuture} completing once the release has ended
     * @return the release in progress, or {@code null} if the given {@code release} is now the one in progress
     */
    @Nullable CompletableFuture<Void> startRelease(int segmentId, CompletableFuture<Void> release) {
        return inProgress.putIfAbsent(segmentId, release);
    }

    /**
     * Marks the given {@code release} of the segment with the given {@code segmentId} as ended. Does nothing if
     * another release of the segment is in progress.
     *
     * @param segmentId the identifier of the released segment
     * @param release   the release that ended, as given to {@link #startRelease(int, CompletableFuture)}
     */
    void releaseFinished(int segmentId, CompletableFuture<Void> release) {
        inProgress.remove(segmentId, release);
    }

    /**
     * Whether the segment with the given {@code segmentId} is being released.
     *
     * @param segmentId the identifier of the segment to check
     * @return {@code true} if a release of the segment is in progress, {@code false} otherwise
     */
    boolean isBeingReleased(int segmentId) {
        return inProgress.containsKey(segmentId);
    }

    /**
     * Returns a live view of the identifiers of the segments being released.
     *
     * @return a live view of the identifiers of the segments being released
     */
    Set<Integer> segmentsBeingReleased() {
        return inProgress.keySet();
    }

    /**
     * Returns a {@link CompletableFuture} completing once all releases in progress at the time of invocation have
     * ended, whether they succeeded or not.
     *
     * @return a {@link CompletableFuture} completing once the releases in progress have ended
     */
    CompletableFuture<Void> awaitInProgress() {
        return CompletableFuture.allOf(inProgress.values()
                                                 .stream()
                                                 .map(release -> release.exceptionally(failure -> null))
                                                 .toArray(CompletableFuture[]::new));
    }

    /**
     * Blocks the segments with the given {@code segmentIds} from being claimed for the given {@code task}, for at most
     * the {@link CoordinatorTask#RECLAIM_BLOCK_TIMEOUT}. The claims of these segments are kept for the task, which is
     * remembered until {@link #clearBlocksOf(CoordinatorTask)} or {@link #drainSegmentsKeptForTasks()}, also once the
     * block has expired.
     *
     * @param task       the task the segments are released for
     * @param segmentIds the identifiers of the segments released for the task
     */
    void blockForTask(CoordinatorTask task, List<Integer> segmentIds) {
        Instant blockedUntil = clock.instant().plus(CoordinatorTask.RECLAIM_BLOCK_TIMEOUT);
        Map<Integer, Instant> released = blockedUntilPerTask.computeIfAbsent(task, t -> new ConcurrentHashMap<>());
        segmentIds.forEach(segmentId -> released.put(segmentId, blockedUntil));
    }

    /**
     * Clears the blocks of the segments released for the given {@code task}. Deadlines set through
     * {@link #releaseUntil(int, Instant)} or {@link #backOff(int)} stay.
     *
     * @param task the task that took over its segments
     */
    void clearBlocksOf(CoordinatorTask task) {
        blockedUntilPerTask.remove(task);
    }

    /**
     * Clears the blocks of all {@link CoordinatorTask tasks} and returns the segments released for them, including
     * those whose block has expired, as their claims are still kept.
     *
     * @return the identifiers of the segments whose claims were kept for a task
     */
    List<Integer> drainSegmentsKeptForTasks() {
        List<Integer> segmentIds =
                blockedUntilPerTask.values().stream().flatMap(released -> released.keySet().stream()).toList();
        blockedUntilPerTask.clear();
        return segmentIds;
    }

    /**
     * Whether the segment with the given {@code segmentId} may not be claimed right now. Removes the deadline of the
     * segment if it has passed. An expired block of a task is ignored and stays.
     *
     * @param segmentId the identifier of the segment to check
     * @return {@code true} if a deadline or a task blocks the segment, {@code false} otherwise
     */
    boolean isBlockedFromClaim(int segmentId) {
        Instant deadline = deadlines.compute(
                segmentId,
                (i, current) -> current == null || clock.instant().isAfter(current) ? null : current
        );
        return deadline != null || blockedUntilForTask(segmentId) != null;
    }

    /**
     * Returns the moment until which the segment with the given {@code segmentId} is blocked from being claimed. The
     * deadline of the segment when there is one, otherwise the block of a task that has not expired.
     *
     * @param segmentId the identifier of the segment to check
     * @return the moment until which the segment is blocked, or {@code null} if it is not blocked
     */
    @Nullable Instant blockedUntil(int segmentId) {
        Instant blockedUntilForTask = blockedUntilForTask(segmentId);
        return deadlines.getOrDefault(segmentId, blockedUntilForTask);
    }

    private @Nullable Instant blockedUntilForTask(int segmentId) {
        Instant now = clock.instant();
        return blockedUntilPerTask.values()
                                  .stream()
                                  .map(released -> released.get(segmentId))
                                  .filter(blockedUntil -> blockedUntil != null && !now.isAfter(blockedUntil))
                                  .findFirst()
                                  .orElse(null);
    }

    /**
     * The outcome of a {@link #backOff(int)}.
     *
     * @param seconds  the back-off applied, in seconds
     * @param deadline the moment until which the segment is not claimed
     */
    record BackOff(int seconds, Instant deadline) {

    }
}
