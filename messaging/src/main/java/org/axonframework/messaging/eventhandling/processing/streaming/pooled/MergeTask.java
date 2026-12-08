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

import org.axonframework.common.ClockUtils;
import org.axonframework.common.FutureUtils;
import org.axonframework.messaging.core.unitofwork.UnitOfWork;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.processing.streaming.segmenting.Segment;
import org.axonframework.messaging.eventhandling.processing.streaming.token.MergedTrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;


/**
 * A {@link CoordinatorTask} implementation dedicated to merging two {@link Segment}s.
 * <p>
 * If the {@link Coordinator} owning this instruction is currently in charge of the {@code segmentId} or the segment to
 * merge it with, it releases those segments before running this task, as with any release: their {@link WorkPackage}s
 * are aborted, their final progress is stored and the segment release listeners are notified, but their claims are kept
 * for this task. The task then claims both segments' {@link TrackingToken}s and merges them.
 * <p>
 * This operation deletes both segments and leaves the merged segment unclaimed, so that any processor instance can
 * proceed with processing it.
 *
 * @author Steven van Beelen
 * @see Coordinator
 * @since 4.5
 */
class MergeTask extends CoordinatorTask {

    private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    private final String name;
    private final int segmentId;
    private final Map<Integer, WorkPackage> workPackages;
    private final TokenStore tokenStore;
    private final UnitOfWorkFactory unitOfWorkFactory;
    private final Map<Integer, Instant> releasesDeadlines;
    private volatile @Nullable Segment processedSegment;
    @Deprecated(forRemoval = true, since = "5.2.0")
    private final Clock clock;

    /**
     * Constructs a {@code MergeTask}.
     *
     * @param result            The {@link CompletableFuture} to {@link #complete(Boolean, Throwable)} once
     *                          {@link #run()} has finalized.
     * @param name              The name of the {@link Coordinator} this instruction will run in. Used to correctly deal
     *                          with the {@code tokenStore}.
     * @param segmentId         The identifier of the {@link Segment} this instruction should merge.
     * @param workPackages      The collection of {@link WorkPackage}s controlled by the {@link Coordinator}. Will be
     *                          queried for the presence of the given {@code segmentId} and the segment to merge it
     *                          with, to have them released first.
     * @param releasesDeadlines  the map of segments that are blocked from claiming until a specified time
     * @param tokenStore        The storage solution for {@link TrackingToken}s. Used to claim the {@code segmentId} if
     *                          it is not present in the {@code workPackages}, to remove one of the segments and merge
     *                          the merged token.
     * @param unitOfWorkFactory The {@link UnitOfWorkFactory} that spawns {@link UnitOfWork UnitOfWorks} used to invoke
     *                          all {@link TokenStore} operations inside a unit of work.
     * @param clock             the clock used for time-based operations, deprecated in favor of {@link ClockUtils#get()}
     */
    MergeTask(CompletableFuture<Boolean> result,
              String name,
              int segmentId,
              Map<Integer, WorkPackage> workPackages,
              Map<Integer, Instant> releasesDeadlines,
              TokenStore tokenStore,
              UnitOfWorkFactory unitOfWorkFactory,
              @Deprecated(forRemoval = true, since = "5.2.0")
              Clock clock) {
        super(result, name);
        this.name = name;
        this.segmentId = segmentId;
        this.workPackages = workPackages;
        this.releasesDeadlines = releasesDeadlines;
        this.unitOfWorkFactory = unitOfWorkFactory;
        this.tokenStore = tokenStore;
        this.clock = clock;
    }

    /**
     * {@inheritDoc}
     * <p>
     * Performs a {@link Segment} merge. Will succeed if the {@link TrackingToken}s for both segments can be claimed,
     * which they can when the {@link Coordinator} kept their claims for this task.
     */
    @Override
    protected CompletableFuture<Boolean> task() {
        logger.debug("Processor [{}] will perform merge instruction for segment {}.", name, segmentId);

        return unitOfWorkFactory.create().executeWithResult(
                context -> tokenStore.fetchSegment(name, segmentId, context)
        ).thenCompose(thisSegment -> {
            if (segmentId == thisSegment.mergeableSegmentId()) {
                logger.debug("Processor [{}] cannot merge segment {}. "
                                     + "A merge request can only be fulfilled if there is more than one segment.",
                             name, segmentId);
                return CompletableFuture.completedFuture(false);
            }

            return unitOfWorkFactory.create().executeWithResult(
                    context -> tokenStore.fetchSegment(name, thisSegment.mergeableSegmentId(), context)
            ).thenCompose(thatSegment -> FutureUtils.runFailing(() -> {
                // runFailing turns a synchronous throw into a failed future, so the handler below observes it too
                // rather than being skipped along with the rest of the chain -- leaking whichever blocks tokenFor
                // already installed.
                CompletableFuture<TrackingToken> thisTokenFuture = tokenFor(thisSegment.getSegmentId());
                CompletableFuture<TrackingToken> thatTokenFuture = tokenFor(thatSegment.getSegmentId());
                return thisTokenFuture
                        .thenCombine(thatTokenFuture,
                                     (thisToken, thatToken) -> mergeSegments(thisSegment, thisToken, thatSegment, thatToken))
                        .thenCompose(Function.identity());
            })
            // Lift the block on both segments however the merge ends. Clearing it only on the paths that reach the
            // token rewrite would leave a failed token fetch of either half blocking re-claim of both until the
            // ceiling expires.
            .whenComplete((result, throwable) -> {
                releasesDeadlines.remove(thisSegment.getSegmentId());
                releasesDeadlines.remove(thatSegment.getSegmentId());
            }));
        });
    }

    private CompletableFuture<TrackingToken> tokenFor(int segmentId) {
        // Block the segment from being claimed by the Coordinator while we perform the merge.
        // This prevents a race condition where the Coordinator might claim a segment that's being merged.
        releasesDeadlines.put(segmentId, clock.instant().plus(RECLAIM_BLOCK_TIMEOUT));

        return unitOfWorkFactory.create().executeWithResult(
                context -> tokenStore.fetchToken(name, segmentId, context)
        );
    }

    private CompletableFuture<Boolean> mergeSegments(Segment thisSegment, TrackingToken thisToken,
                                                     Segment thatSegment, TrackingToken thatToken) {
        return unitOfWorkFactory.create().executeWithResult(context -> {
            Segment mergedSegment = thisSegment.mergedWith(thatSegment);
            TrackingToken mergedToken = thatSegment.getSegmentId() < thisSegment.getSegmentId()
                    ? MergedTrackingToken.merged(thatToken, thisToken)
                    : MergedTrackingToken.merged(thisToken, thatToken);
            return tokenStore.deleteToken(name, thisSegment.getSegmentId(), context)
                             .thenCompose(result -> tokenStore.deleteToken(name, thatSegment.getSegmentId(), context))
                             .thenCompose(result -> tokenStore.initializeSegment(mergedToken, name, mergedSegment, context))
                             .thenApply(unused -> {
                                 logger.info("Processor [{}] successfully merged {} with {} into {}.",
                                             name, thisSegment, thatSegment, mergedSegment);
                                 return true;
                             });
        });
    }

    /**
     * {@inheritDoc}
     * <p>
     * Returns the work package of the given {@code segmentId} and of the segment it merges with, if present. The
     * segment of the given {@code segmentId} is remembered from the first look that finds its work package, also once
     * that work package is released. Without that, its mask is unknown, so the work package of any segment that merges
     * with it is returned.
     */
    @Override
    List<WorkPackage> workPackagesToRelease() {
        WorkPackage workPackage = workPackages.get(segmentId);
        if (workPackage != null) {
            processedSegment = workPackage.segment();
        }
        Segment segment = processedSegment;
        if (segment == null) {
            return workPackages.values()
                               .stream()
                               .filter(other -> other.segment().mergeableSegmentId() == segmentId)
                               .toList();
        }
        if (segment.mergeableSegmentId() == segmentId) {
            // A segment covering all events cannot be merged, which the task reports.
            return List.of();
        }
        WorkPackage other = workPackages.get(segment.mergeableSegmentId());
        List<WorkPackage> toRelease = new ArrayList<>();
        if (workPackage != null) {
            toRelease.add(workPackage);
        }
        if (other != null && other.segment().isMergeableWith(segment)) {
            toRelease.add(other);
        }
        return toRelease;
    }

    /**
     * {@inheritDoc}
     * <p>
     * A merge touches its own segment and the segment it merges with, so it has to wait while either of them is being
     * released. Which segment it merges with depends on the mask of its own segment:
     * <ul>
     *     <li>When this processor processes the segment, or released it for this merge, the mask is known from its
     *     {@link WorkPackage}, and {@link Segment#mergeableSegmentId()} names the segment to merge with. A merge of
     *     segment 0 with mask 7 only touches segments 0 and 4.</li>
     *     <li>When it does neither, the mask is only read from the token store once the merge runs. Until then, every
     *     segment that {@link #isPossibleMergePartner(int, int) some mask merges it with} counts. This is
     *     conservative: the real partner is always counted, and at worst the merge waits for an unrelated release
     *     until that release ends. A merge of segment 0 then waits for releases of segment 0 and of every power of two
     *     (1, 2, 4, 8, ...), but not of 3 or 5.</li>
     * </ul>
     */
    @Override
    boolean touchesAnyOf(Set<Integer> segmentIds) {
        WorkPackage workPackage = workPackages.get(segmentId);
        Segment segment = workPackage != null ? workPackage.segment() : processedSegment;
        return segmentIds.stream().anyMatch(id -> id == segmentId || (
                segment != null
                        ? id == segment.mergeableSegmentId()
                        : isPossibleMergePartner(segmentId, id)
        ));
    }

    /**
     * Indicates whether some mask merges the given segments: their identifiers differ in a single bit, which is the
     * highest bit of the larger one.
     * <p>
     * The rule is conservative. It counts the real partner whatever the mask is, so a merge never runs while its
     * partner is being released. The cost is that a merge may wait for the release of a segment that is not its
     * partner, at most until that release ends. For a merge of segment 0:
     * <table>
     *     <caption>Releases a merge of segment 0 waits for</caption>
     *     <tr><th>Released segment</th><th>Partner of segment 0 under mask</th><th>Merge waits</th></tr>
     *     <tr><td>1</td><td>mask 1</td><td>yes</td></tr>
     *     <tr><td>2</td><td>mask 3</td><td>yes</td></tr>
     *     <tr><td>3</td><td>none</td><td>no</td></tr>
     *     <tr><td>4</td><td>mask 7</td><td>yes</td></tr>
     *     <tr><td>5</td><td>none</td><td>no</td></tr>
     *     <tr><td>6</td><td>none</td><td>no</td></tr>
     * </table>
     * <p>
     * The exact answer would be {@link Segment#mergeableSegmentId()}, but that needs the mask of the segment to merge,
     * and this node does not know the mask of a segment it does not process. The mask of the released segment is not
     * enough, since after a split the masks differ. Take four segments and split segment 2. That gives 0/3, 1/3, 2/7,
     * 3/3 and 6/7 (identifier/mask). Under mask 3, segment 0 merges with segment 2, while segment 2/7 merges with
     * segment 6. The mask of segment 2 would say that a merge of segment 0 never touches it, and the merge would touch
     * segment 2 while segment 2 is being released.
     *
     * @param segmentId      the identifier of the segment to merge
     * @param otherSegmentId the identifier of the segment that may be merged with it
     * @return {@code true} if some mask merges the two segments, {@code false} otherwise
     */
    private static boolean isPossibleMergePartner(int segmentId, int otherSegmentId) {
        int differingBits = segmentId ^ otherSegmentId;
        return Integer.bitCount(differingBits) == 1 && Math.min(segmentId, otherSegmentId) < differingBits;
    }

    @Override
    int segmentId() {
        return segmentId;
    }

    @Override
    String getDescription() {
        return "Merge Task for segment " + segmentId;
    }
}