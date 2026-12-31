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

import org.axonframework.common.Assert;
import org.axonframework.common.ClockUtils;
import org.axonframework.messaging.core.Context;
import org.axonframework.messaging.core.EmptyApplicationContext;
import org.axonframework.messaging.core.LegacyResources;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.TransactionalUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.UnitOfWork;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventHandlingComponent;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.processing.ProcessorEventHandlingComponents;
import org.axonframework.messaging.eventhandling.processing.streaming.progress.SegmentProgressContext;
import org.axonframework.messaging.eventhandling.processing.streaming.progress.SegmentProgressStrategy;
import org.axonframework.messaging.eventhandling.processing.streaming.progress.SegmentProgressStrategyFactory;
import org.axonframework.messaging.eventhandling.processing.streaming.segmenting.Segment;
import org.axonframework.messaging.eventhandling.processing.streaming.segmenting.TrackerStatus;
import org.axonframework.messaging.eventhandling.processing.streaming.token.MergedTrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingTokenUtils;
import org.axonframework.messaging.eventhandling.processing.streaming.token.WrappedToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventstreaming.StreamableEventSource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static org.axonframework.common.FutureUtils.emptyCompletedFuture;
import static org.axonframework.common.ProcessUtils.safeguard;

/**
 * Defines the process of handling {@link EventMessage}s for a specific {@link Segment}. This entails validating if the
 * event can be handled through a {@link EventFilter} and after that processing a collection of events in the
 * {@link BatchProcessor}.
 * <p>
 * Events are received through the {@link #scheduleEvent(MessageStream.Entry)} operation, delegated by a
 * {@link Coordinator}. Receiving event(s) means this {@link WorkPackage} will be scheduled to process these events
 * through an {@link ExecutorService}. As there are local threads and outside threads invoking methods on the
 * {@code WorkPackage}, several methods have threading notes describing what can invoke them safely.
 * <p>
 * Since the {@code WorkPackage} is in charge of a {@code Segment}, it maintains the claim on the matching
 * {@link TrackingToken}. In absence of new events, it will also
 * {@link TokenStore#extendClaim(String, int, ProcessingContext)} on the {@code TrackingToken}.
 *
 * @author Allard Buijze
 * @author Steven van Beelen
 * @see PooledStreamingEventProcessor
 * @see Coordinator
 * @since 4.5
 */
class WorkPackage implements SegmentProgressContext {

    private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    static final int BUFFER_SIZE = 1024;

    private final String name;
    private final TokenStore tokenStore;
    private final UnitOfWorkFactory unitOfWorkFactory;
    private final ExecutorService executorService;
    private final EventFilter eventFilter;
    private final BatchProcessor batchProcessor;
    private final Segment segment;
    private final int batchSize;
    private final long claimExtensionThreshold;
    private final Consumer<UnaryOperator<TrackerStatus>> segmentStatusUpdater;
    private final Supplier<ProcessingContext> schedulingProcessingContextProvider;
    @Deprecated(forRemoval = true, since = "5.2.0")
    private final Clock clock;
    private final SegmentProgressStrategy progressStrategy;

    private @Nullable TrackingToken lastDeliveredToken; // For use only by event delivery threads, like Coordinator
    private volatile @Nullable TrackingToken lastStoredToken;
    private final Context.ResourceKey<Boolean> storedTokenRestoreKey =
            Context.ResourceKey.withLabel("storedTokenRestore");
    private final AtomicLong nextClaimExtension;

    private final Queue<ProcessingEntry> processingQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final AtomicReference<@Nullable CompletableFuture<Throwable>> abortFlag = new AtomicReference<>();
    private final AtomicReference<@Nullable Throwable> abortException = new AtomicReference<>();
    private @Nullable Runnable batchProcessedCallback;
    private volatile @Nullable TrackingToken lastConsumedToken;
    private volatile @Nullable TrackingToken lastHandledToken;

    /**
     * Instantiate a Builder to be able to create a {@code WorkPackage}. This builder <b>does not</b> validate the
     * fields. Hence, any fields provided should be validated by the user of the {@link WorkPackage.Builder}.
     *
     * @return a Builder to be able to create a {@code WorkPackage}
     */
    protected static Builder builder() {
        return new Builder();
    }

    private WorkPackage(Builder builder) {
        this.name = builder.name;
        this.tokenStore = builder.tokenStore;
        this.unitOfWorkFactory = builder.unitOfWorkFactory;
        this.executorService = builder.executorService;
        this.eventFilter = builder.eventFilter;
        this.batchProcessor = builder.batchProcessor;
        this.segment = builder.segment;
        this.lastDeliveredToken = builder.initialToken;
        this.batchSize = builder.batchSize;
        this.claimExtensionThreshold = builder.claimExtensionThreshold;
        this.segmentStatusUpdater = builder.segmentStatusUpdater;
        this.clock = builder.clock;
        this.lastConsumedToken = builder.initialToken;
        this.lastHandledToken = builder.initialToken;
        // The claimed token is by definition the last position the token store accepted for this segment, so it is the
        // reference the monotonicity guard in storeIfAdvanced must start from. Leaving it null would skip the guard on
        // the first store of every claim cycle.
        this.lastStoredToken = builder.initialToken;
        this.nextClaimExtension = new AtomicLong(now() + claimExtensionThreshold);
        this.schedulingProcessingContextProvider = builder.schedulingProcessingContextProvider;
        // Created last: the factory only retains this context (as SegmentProgressContext); it must be fully initialized.
        this.progressStrategy = builder.progressStrategyFactory.create(this);
    }

    private long now() {
        return clock.instant().toEpochMilli();
    }

    /**
     * Schedule a collection of {@link MessageStream.Entry MessageStream.Entries} for processing by this work package.
     * <p>
     * Only use this method if the {@link TrackingToken TrackingTokens} of every event are equal, as those events should
     * be handled within a single transaction. This scenario presents itself whenever an event is upcasted into
     * <em>several instances</em>. When tokens differ between events please use
     * {@link #scheduleEvent(MessageStream.Entry)}.
     * <p>
     * Will disregard the given {@code eventEntries} if their {@code TrackingTokens} are covered by the previously
     * scheduled event.
     * <p>
     * <b>Threading note:</b> This method is and should only to be called by the {@link Coordinator} thread of a {@link
     * PooledStreamingEventProcessor}.
     *
     * @param eventEntries The event entries to schedule for work in this work package.
     * @return {@code True} if this {@code WorkPackage} scheduled one of the events for execution, otherwise
     * {@code false}.
     */
    public boolean scheduleEvents(List<MessageStream.Entry<? extends EventMessage>> eventEntries) {
        if (eventEntries.isEmpty()) {
            // cannot schedule an empty events list
            return false;
        }
        assertEqualTokens(eventEntries);

        if (eventEntries.stream().allMatch(this::shouldNotSchedule)) {
            if (logger.isTraceEnabled()) {
                eventEntries.forEach(eventEntry -> {
                    TrackingToken eventToken = TrackingToken.fromContext(eventEntry).orElse(null);
                    logger.trace(
                            "Ignoring event [{}] with position [{}] for work package [{}]. "
                                    + "The last token [{}] covers event's token [{}].",
                            eventEntry.message().identifier(),
                            eventToken != null ? eventToken.position().orElse(-1) : -1,
                            segment.getSegmentId(),
                            lastDeliveredToken,
                            eventToken
                    );
                });
            }
            return false;
        }

        // All entries share one TrackingToken (asserted above), so the token is advanced once per batch.
        TrackingToken eventToken = TrackingToken.fromContext(eventEntries.getFirst()).orElse(null);
        Segment handlingSegment = advanceLastDeliveredToken(eventToken);

        BatchProcessingEntry batchProcessingEntry = new BatchProcessingEntry();
        boolean canHandleAny = eventEntries.stream()
                                           .map(eventEntry -> {
                                               boolean canHandle = canHandleMessage(eventEntry, handlingSegment);
                                               batchProcessingEntry.add(new DefaultProcessingEntry(
                                                       eventEntry, canHandle, handlingSegment));
                                               return canHandle;
                                           })
                                           .reduce(Boolean::logicalOr)
                                           .orElse(false);

        processingQueue.add(batchProcessingEntry);
        // the worker must always be scheduled to ensure claims are extended
        scheduleWorker();

        return canHandleAny;
    }

    private void assertEqualTokens(List<MessageStream.Entry<? extends EventMessage>> eventEntries) {
        TrackingToken expectedToken = TrackingToken.fromContext(eventEntries.getFirst()).orElse(null);
        Assert.isTrue(
                eventEntries.stream()
                            .map(entry -> TrackingToken.fromContext(entry).orElse(null))
                            .allMatch(token -> Objects.equals(expectedToken, token)),
                () -> "All tokens should match when scheduling multiple events in one go."
        );
    }

    /**
     * Schedule a {@link MessageStream.Entry} for processing by this work package. Will immediately disregard the given
     * {@code eventEntry} if its {@link TrackingToken} is covered by the previously scheduled event.
     * <p>
     * <b>Threading note:</b> This method is and should only to be called by the {@link Coordinator} thread of a {@link
     * PooledStreamingEventProcessor}.
     *
     * @param eventEntry The event entry to schedule for work in this work package.
     * @return {@code True} if this {@code WorkPackage} scheduled the event for execution, otherwise {@code false}.
     */
    public boolean scheduleEvent(MessageStream.Entry<? extends EventMessage> eventEntry) {
        TrackingToken eventToken = TrackingToken.fromContext(eventEntry).orElse(null);
        EventMessage message = eventEntry.message();
        if (shouldNotSchedule(eventEntry)) {
            logger.trace("Ignoring event [{}] with position [{}] for work package [{}]. "
                                 + "The last token [{}] covers event's token [{}].",
                         message.identifier(),
                         eventToken != null ? eventToken.position().orElse(-1) : -1,
                         segment.getSegmentId(),
                         lastDeliveredToken,
                         eventToken);
            return false;
        }

        logger.debug("Assigned event [{}] with position [{}] to work package [{}].",
                     message.identifier(),
                     eventToken != null ? eventToken.position().orElse(-1) : -1,
                     segment.getSegmentId());

        Segment handlingSegment = advanceLastDeliveredToken(eventToken);
        var canHandle = canHandleMessage(eventEntry, handlingSegment);

        processingQueue.add(new DefaultProcessingEntry(eventEntry, canHandle, handlingSegment));
        // the worker must always be scheduled to ensure claims are extended
        scheduleWorker();

        return canHandle;
    }

    /**
     * The given {@code eventEntry} should not be scheduled if the {@link TrackingToken} extracted from its context
     * {@link TrackingToken#covers(TrackingToken)} is the last delivered token.
     * <p>
     * This validation ensures events that this work package already covered are ignored.
     *
     * @param eventEntry The event entry to validate whether it should be scheduled yes or no.
     * @return {@code true} if the given {@code eventEntry} should not be scheduled, {@code false} otherwise.
     */
    private boolean shouldNotSchedule(MessageStream.Entry<? extends EventMessage> eventEntry) {
        TrackingToken eventToken = TrackingToken.fromContext(eventEntry).orElse(null);
        // Null check is done to solve potential NullPointerException.
        return lastDeliveredToken != null && eventToken != null && lastDeliveredToken.covers(eventToken);
    }

    /**
     * Determines whether this {@code WorkPackage} can handle the given {@link MessageStream.Entry}. This method creates
     * a specialized {@link ProcessingContext} from the event entry to evaluate if the event should be processed by this
     * work package's {@link Segment}.
     * <p>
     * The method extracts resources from the {@code eventEntry} that were set by the {@link StreamableEventSource} to
     * make filtering decisions. Example: These resources include data like
     * {@link LegacyResources#AGGREGATE_IDENTIFIER_KEY}, which might be essential (while using the Aggreate based
     * approach) for event sequencing since Axon Framework 5.0.0 no longer embeds aggregate identifiers directly in
     * event messages.
     * <p>
     * The temporary {@link EventSchedulingProcessingContext} created here has limitations - it cannot access
     * configuration components or register lifecycle hooks. Its sole purpose is to provide resource access during event
     * filtering evaluation.
     * <p>
     * This method is called during event scheduling in {@link #scheduleEvent(MessageStream.Entry)} and
     * {@link #scheduleEvents(List)} to determine if events should be added to the processing queue.
     *
     * @param eventEntry      The event entry containing the message and associated resources to evaluate.
     * @param handlingSegment The (possibly merge-narrowed) segment to evaluate the event against, as resolved by
     *                        {@link #advanceLastDeliveredToken(TrackingToken)}.
     * @return {@code true} if this {@code WorkPackage} can handle the event for processing, {@code false} otherwise
     * @see #canHandle(EventMessage, ProcessingContext, Segment)
     * @see EventSchedulingProcessingContext
     */
    private boolean canHandleMessage(MessageStream.Entry<? extends EventMessage> eventEntry, Segment handlingSegment) {
        var processingContext =
                Message.addToContext(
                        copyResources(eventEntry, schedulingProcessingContextProvider.get()),
                        eventEntry.message()
                );
        return canHandle(eventEntry.message(), processingContext, handlingSegment);
    }

    private static ProcessingContext copyResources(Context from, ProcessingContext to) {
        //noinspection unchecked
        from.resources().forEach((k, v) -> to.putResource((Context.ResourceKey<Object>) k, v));
        return to;
    }

    private boolean canHandle(EventMessage eventMessage, ProcessingContext processingContext, Segment handlingSegment) {
        try {
            return eventFilter.canHandle(eventMessage, processingContext, handlingSegment);
        } catch (Throwable e) {
            logger.warn("Error while detecting whether event can be handled in Work Package [{}]-[{}]. "
                                + "Aborting Work Package...",
                        segment.getSegmentId(), name, e);
            abort(e);
            return false;
        }
    }

    /**
     * Advances the {@link #lastDeliveredToken} to the given {@code eventToken} and returns the part of this package's
     * {@link #segment} that the event at that position is relevant to. Leaves the {@link #lastDeliveredToken}
     * untouched when the given {@code eventToken} is {@code null}.
     * <p>
     * Ordinarily the returned segment is simply {@link #segment}. When this {@code WorkPackage}'s segment resulted from
     * a merge and only one of the two pre-merge halves has not yet reached the event's position, the event is only
     * relevant to that half: the returned {@link Segment} is then narrowed to that half's original (pre-merge)
     * sub-segment, obtained via {@link Segment#split()}, so the caller's {@link EventFilter} is evaluated against the
     * correct hash range instead of the merged, and therefore too wide, one.
     *
     * @param eventToken the tracking token of the event being scheduled, or {@code null} when unavailable
     * @return the assigned {@link #segment}, or a pre-merge sub-segment of it
     */
    private Segment advanceLastDeliveredToken(@Nullable TrackingToken eventToken) {
        if (eventToken != null) {
            lastDeliveredToken = WrappedToken.advance(lastDeliveredToken, eventToken);
        }
        return narrowSegment(lastDeliveredToken, segment);
    }

    private static Segment narrowSegment(@Nullable TrackingToken progressToken, Segment candidateSegment) {
        Optional<MergedTrackingToken> merged = WrappedToken.unwrap(progressToken, MergedTrackingToken.class);
        if (merged.isEmpty()) {
            return candidateSegment;
        }
        MergedTrackingToken mergedToken = merged.get();
        boolean lowerNeedsIt = mergedToken.isLowerSegmentAdvanced();
        boolean upperNeedsIt = mergedToken.isUpperSegmentAdvanced();
        if (lowerNeedsIt == upperNeedsIt) {
            // Both halves still need it, or (not expected once shouldNotSchedule has run) neither does: don't
            // discriminate further at this level.
            return candidateSegment;
        }
        Segment[] splitSegments = candidateSegment.split();
        return lowerNeedsIt
                ? narrowSegment(mergedToken.lowerSegmentToken(), splitSegments[0])
                : narrowSegment(mergedToken.upperSegmentToken(), splitSegments[1]);
    }

    /**
     * Schedule this {@code WorkPackage} to process its batch of scheduled events in a dedicated thread.
     * <p>
     * <b>Threading note:</b> This method is safe to be called by both the {@link Coordinator} threads and {@link
     * WorkPackage} threads of a {@link PooledStreamingEventProcessor}.
     */
    public void scheduleWorker() {
        if (!scheduled.compareAndSet(false, true)) {
            return;
        }
        logger.debug("Scheduling Work Package [{}]-[{}] to process events.", segment.getSegmentId(), name);
        executorService.submit(safeguard(
                this::runWorker,
                "Work Package [" + segment.getSegmentId() + "]-[" + name + "]. "
                        + "Unexpected error escaped the worker task. "
                        + "This Work Package may no longer be scheduled for further processing."
        ));
    }

    private void runWorker() {
        CompletableFuture<Throwable> aborting = abortFlag.get();
        if (aborting != null) {
            logger.debug("Work Package [{}]-[{}] should be aborted. Will shutdown this work package.",
                         segment.getSegmentId(), name);
            segmentStatusUpdater.accept(previousStatus -> null);
            aborting.complete(abortException.get());
            return;
        }
        processEvents().whenCompleteAsync((unused, e) -> onProcessingComplete(e), executorService);
    }

    private CompletableFuture<Void> processEvents() {
        List<MessageStream.Entry<? extends EventMessage>> eventBatch = new ArrayList<>();
        while (!isAbortTriggered() && eventBatch.size() < batchSize && !processingQueue.isEmpty()) {
            ProcessingEntry entry = processingQueue.poll();
            lastConsumedToken = WrappedToken.advance(lastConsumedToken, entry.trackingToken());
            if (entry.addToBatch(eventBatch, lastConsumedToken)) {
                lastHandledToken = lastConsumedToken;
            }
        }

        // Make sure all subsequent events with the same token (if non-null) as the last are added as well.
        // These are the result of upcasting and should always be processed in the same batch.

        if (eventBatch.isEmpty()) {
            // Nothing to handle. Either the strategy has out-of-band work to commit (e.g. a pending checkpoint request),
            // in which case run a commit cycle in its own transaction; or perform periodic upkeep (catch-up store of an
            // advanced-but-unstored token, then claim extension).
            segmentStatusUpdater.accept(status -> status.advancedTo(lastConsumedToken));
            return progressStrategy.hasPendingWork()
                    ? unitOfWorkFactory.create().executeWithResult(progressStrategy::onBatchCommit)
                    : upkeepIfThresholdIsMet();
        }

        logger.debug("Work Package [{}]-[{}] is processing a batch of {} events.",
                     segment.getSegmentId(), name, eventBatch.size());
        var unitOfWork = unitOfWorkFactory.create();
        unitOfWork.runOnPreInvocation(ctx -> {
            ctx.putResource(Segment.RESOURCE_KEY, segment);
            ctx.putResource(TrackingToken.BATCH_END_RESOURCE_KEY, lastConsumedToken);
            progressStrategy.contributeBatchResources(ctx);
        });
        unitOfWork.onInvocation(ctx -> batchProcessor.process(eventBatch, ctx).asCompletableFuture());
        // One transaction handles the batch, persists this cycle's progress (if any) AND extends the claim when the
        // threshold is met and that progress did not refresh it.
        unitOfWork.onPrepareCommit(ctx -> progressStrategy.onBatchCommit(ctx)
                                                          .thenCompose(unused -> extendClaimIfThresholdIsMet(ctx)));
        unitOfWork.runOnAfterCommit(ctx -> {
            segmentStatusUpdater.accept(status -> status.advancedTo(lastConsumedToken));
            if (batchProcessedCallback != null) {
                batchProcessedCallback.run();
            }
        });
        CompletableFuture<Void> result;
        try {
            result = unitOfWork.execute();
        } catch (Throwable e) {
            result = CompletableFuture.failedFuture(e);
        }
        return result;
    }

    private void onProcessingComplete(@Nullable Throwable e) {
        if (e != null) {
            Throwable cause = e instanceof CompletionException ce ? ce.getCause() : e;
            logger.warn("Error while processing batch in Work Package [{}]-[{}]. Aborting Work Package...",
                        segment.getSegmentId(), name, cause);
            abort(cause);
        }
        scheduled.set(false);
        // Re-check ALL outstanding state AFTER releasing the flag, including the strategy's pending out-of-band work
        // (e.g. a checkpoint request). This closes the race where such a request arrives (and its scheduleWorker CAS
        // loses) in the window after the worker consumed the previous one but before it cleared the scheduled flag.
        if (!processingQueue.isEmpty() || abortFlag.get() != null || progressStrategy.hasPendingWork()) {
            logger.debug("Rescheduling Work Package [{}]-[{}] since there are events or pending progress work left.",
                         segment.getSegmentId(), name);
            scheduleWorker();
        }
    }

    /**
     * Delegates to the {@link SegmentProgressStrategy} so it can act when this package's {@link Segment} is claimed (for
     * example, hand a checkpoint trigger to self-checkpointing participants). Invoked by the {@link Coordinator} once the
     * segment is claimed; an exception from the strategy fails the claim cycle.
     */
    void onSegmentClaimed() {
        progressStrategy.onSegmentClaimed();
    }

    /**
     * Delegates to the {@link SegmentProgressStrategy} to persist the final progress for a segment being released,
     * within the given {@code ctx}. Invoked by the {@link Coordinator} (and the split/merge tasks) while the token-store
     * claim is still held, before the claim is released. The default {@link TokenStoringProgressStrategy} is a no-op (the
     * per-batch store already covered progress); a self-checkpointing strategy performs its final reconcile-and-store.
     *
     * @param ctx the processing context whose transaction the final store participates in
     * @return a {@link CompletableFuture} completing when the final persistence (if any) has been applied
     */
    CompletableFuture<Void> onSegmentReleased(ProcessingContext ctx) {
        return progressStrategy.onSegmentReleased(ctx);
    }

    /**
     * Performs periodic idle upkeep when there is nothing to handle and the strategy has no out-of-band work: on the
     * claim-extension beat, opens one transaction that lets the strategy persist any advanced-but-unstored progress (the
     * default token-storing catch-up; a deferred strategy no-ops without a request), then extends the claim if it was
     * not already refreshed by that store. When nothing is unstored the strategy is not invoked at all and only the
     * claim is extended, so an idle segment never drives a strategy (and its participants) with an unchanged position.
     * Off the beat it is a no-op, keeping the claim.
     */
    private CompletableFuture<Void> upkeepIfThresholdIsMet() {
        if (now() <= nextClaimExtension.get()) {
            return emptyCompletedFuture();
        }
        if (Objects.equals(lastConsumedToken, lastStoredToken)) {
            return unitOfWorkFactory.create().executeWithResult(this::extendClaimIfThresholdIsMet);
        }
        return unitOfWorkFactory.create().executeWithResult(
                ctx -> progressStrategy.onBatchCommit(ctx)
                                       .thenCompose(unused -> extendClaimIfThresholdIsMet(ctx))
        );
    }

    /**
     * Extend the claim of the {@link TrackingToken} owned by this {@code WorkPackage}, if the configurable
     * {@link PooledStreamingEventProcessorConfiguration#claimExtensionThreshold(long) claim extension threshold} is
     * met. Opens its own {@link UnitOfWork}; used by the {@link Coordinator} when it extends claims on behalf of its
     * packages.
     */
    public CompletableFuture<Void> extendClaimIfThresholdIsMet() {
        if (now() > nextClaimExtension.get()) {
            return unitOfWorkFactory.create().executeWithResult(this::extendClaimIfThresholdIsMet);
        }
        return emptyCompletedFuture();
    }

    /**
     * Extends the claim within the given {@code context} if the claim-extension threshold is met. Skipped when a store
     * in the same cycle already refreshed the deadline (the threshold is no longer met), so the idle upkeep cycle never
     * both stores and extends.
     */
    private CompletableFuture<Void> extendClaimIfThresholdIsMet(ProcessingContext context) {
        if (now() <= nextClaimExtension.get()) {
            return emptyCompletedFuture();
        }
        return extendClaim(context);
    }

    @Override
    public CompletableFuture<Void> extendClaim(ProcessingContext context) {
        Objects.requireNonNull(context, "The ProcessingContext may not be null.");
        logger.debug("Work Package [{}]-[{}] will extend its token claim.", name, segment.getSegmentId());
        return tokenStore.extendClaim(name, segment.getSegmentId(), context)
                         .thenRun(() -> nextClaimExtension.set(now() + claimExtensionThreshold));
    }

    @Override
    public @Nullable TrackingToken lastConsumedToken() {
        return lastConsumedToken;
    }

    @Override
    public @Nullable TrackingToken lastHandledToken() {
        return lastHandledToken;
    }

    @Override
    public @Nullable TrackingToken lastStoredToken() {
        return lastStoredToken;
    }

    @Override
    public CompletableFuture<Void> persistProgress(@Nullable TrackingToken candidate, ProcessingContext context) {
        return storeIfAdvanced(candidate, context);
    }

    /**
     * Stores {@code safe}, keeping the stored {@link TrackingToken} monotonic. A {@code null} or already-stored token
     * is ignored. A token that does not
     * {@link TrackingTokenUtils#coversWhenUnwrapped(TrackingToken, TrackingToken) cover} the last stored token on both
     * ends of its range is ignored with a warning rather than persisted, so a misbehaving component can never rewind
     * progress on any source, nor rewind the position streaming resumes from.
     */
    private CompletableFuture<Void> storeIfAdvanced(@Nullable TrackingToken safe, ProcessingContext ctx) {
        if (safe == null || safe.equals(lastStoredToken)) {
            return emptyCompletedFuture();
        }
        if (lastStoredToken != null && !TrackingTokenUtils.coversWhenUnwrapped(safe, lastStoredToken)) {
            logger.warn(
                    "Work Package [{}]-[{}] ignoring safe token [{}]; it does not advance beyond the stored token [{}].",
                    name,
                    segment.getSegmentId(),
                    safe,
                    lastStoredToken);
            return emptyCompletedFuture();
        }
        return storeToken(safe, ctx);
    }

    private CompletableFuture<Void> storeToken(TrackingToken token, ProcessingContext processingContext) {
        logger.debug("Work Package [{}]-[{}] will store token [{}].", name, segment.getSegmentId(), token);
        restoreStoredTokenOnError(processingContext);
        return tokenStore.storeToken(token, name, segment.getSegmentId(), processingContext)
                         .thenRun(() -> {
                             lastStoredToken = token;
                             nextClaimExtension.set(now() + claimExtensionThreshold);
                         });
    }

    /**
     * Sets the {@code lastStoredToken} back when the given {@code processingContext} fails, as the store completes
     * before the transaction commits. Registered on the first store in a context only, so the token from before that
     * store comes back.
     */
    private void restoreStoredTokenOnError(ProcessingContext processingContext) {
        if (processingContext.containsResource(storedTokenRestoreKey)) {
            return;
        }
        processingContext.putResource(storedTokenRestoreKey, Boolean.TRUE);
        TrackingToken previous = lastStoredToken;
        processingContext.onError((ctx, phase, error) -> lastStoredToken = previous);
    }

    /**
     * Indicates whether this {@code WorkPackage} has any processing capacity remaining, or whether it has reached its
     * soft limit. Note that one can still deliver events for processing in this {@code WorkPackage}.
     *
     * @return {@code true} if the {@code WorkPackage} has remaining capacity, or {@code false} if the soft limit has
     * been reached
     */
    public boolean hasRemainingCapacity() {
        return this.processingQueue.size() < BUFFER_SIZE;
    }

    /**
     * Indicates whether this {@code WorkPackage} has any work in the queue or scheduled.
     *
     * @return {@code true} if the {@code processingQueue} is empty and there is nothing scheduled, or {@code false}
     * otherwise.
     */
    public boolean isDone() {
        return this.processingQueue.isEmpty() && !this.scheduled.get();
    }

    /**
     * Returns the {@link Segment} that this {@code WorkPackage} is processing events for.
     *
     * @return the {@link Segment} that this {@code WorkPackage} is processing events for
     */
    public Segment segment() {
        return segment;
    }

    /**
     * Returns the {@link TrackingToken} representing the position up to which events have been delivered to this
     * {@code WorkPackage}, through either {@link #scheduleEvent(MessageStream.Entry)} or {@link #scheduleEvents(List)}.
     * This is the initial token advanced with the token of every delivered event, so it may be a wrapped token, like a
     * {@link MergedTrackingToken}.
     * <p>
     * <b>Threading note:</b> This method is only safe to call from {@link Coordinator} threads. The {@link
     * WorkPackage} threads must not rely on this method.
     *
     * @return the position up to which events have been delivered to this {@code WorkPackage}, or {@code null} when
     * no events have been delivered and no initial token was given
     */
    public @Nullable TrackingToken lastDeliveredToken() {
        return lastDeliveredToken;
    }

    /**
     * Indicates whether an abort has been triggered for this {@code WorkPackage}. When {@code true}, any events
     * scheduled for processing by this {@code WorkPackage} are likely to be ignored.
     * <p>
     * Use {@link WorkPackage#abort(Throwable)} (possibly with a {@code null} reason) to obtain a
     * {@link CompletableFuture} with a reference to the abort reason.
     *
     * @return {@code true} if an abort was scheduled, otherwise {@code false}
     */
    public boolean isAbortTriggered() {
        return abortFlag.get() != null;
    }

    /**
     * Marks this {@code WorkPackage} as <em>aborted</em>. The returned {@link CompletableFuture} is completed with the
     * abort reason once the {@code WorkPackage} has finished any processing that may had been started already.
     * <p>
     * If this {@code WorkPackage} was already aborted in another request, the returned {@code CompletableFuture} will
     * complete with the first abort reason.
     * <p>
     * An aborted {@code WorkPackage} cannot be restarted.
     *
     * @param abortReason the reason to request the {@code WorkPackage} to abort, may be {@code null}
     * @return a {@link CompletableFuture} that completes with the first reason once the {@code WorkPackage} has stopped
     * processing
     */
    public CompletableFuture<Throwable> abort(@Nullable Throwable abortReason) {
        // Let the strategy deactivate any out-of-band trigger before the release sequence runs (e.g. a late
        // requestCheckpoint becomes a no-op). The final safe token is taken solely from onSegmentReleased.
        progressStrategy.onAbort();
        if (abortReason != null) {
            logger.debug("Abort request received for Work Package [{}]-[{}].",
                         name, segment.getSegmentId(), abortReason);
            segmentStatusUpdater.accept(
                    status -> {
                        if (status != null) {
                            return status.isErrorState() ? status : status.markError(abortReason);
                        }
                        return null;
                    }
            );
        }

        CompletableFuture<Throwable> abortTask = Objects.requireNonNull(abortFlag.updateAndGet(
                currentFlag -> {
                    if (currentFlag == null) {
                        abortException.set(abortReason);
                        return new CompletableFuture<>();
                    } else {
                        abortException.updateAndGet(
                                currentReason -> currentReason == null ? abortReason : currentReason
                        );
                        return currentFlag;
                    }
                }
        ));
        // Reschedule the worker to ensure the abort flag is processed
        scheduleWorker();
        return abortTask;
    }

    /**
     * Lambda to be invoked whenever the event batch of this package's {@code segment} processed.
     *
     * @param batchProcessedCallback lambda to be invoked whenever the event batch of this package's {@code segment}
     *                               processed
     */
    void onBatchProcessed(Runnable batchProcessedCallback) {
        this.batchProcessedCallback = batchProcessedCallback;
    }

    /**
     * Indicates whether a worker is scheduled for this {@code WorkPackage}, either processing a batch or waiting for a
     * thread of the worker executor to become available.
     * <p>
     * This {@code WorkPackage} refreshes its claim on its {@link TrackingToken} from its worker only. As long as one is
     * outstanding it thus cannot do so itself, regardless of whether that worker is handling events or is still queued
     * behind work on other segments.
     *
     * @return {@code true} if a worker is processing a batch or waiting for a thread, {@code false} otherwise
     */
    public boolean isWorkerScheduled() {
        return scheduled.get();
    }

    /**
     * Functional interface defining a validation if a given {@link EventMessage} can be handled within the given
     * {@link Segment}.
     */
    @FunctionalInterface
    interface EventFilter {

        /**
         * Indicates whether the work package can handle the given {@code eventMessage} for the given {@code segment}.
         *
         * @param eventMessage the message for which to identify if the work package can handle it
         * @param context      the {@link ProcessingContext} to use
         * @param segment      the segment for which the event can be processed
         * @return {@code true} if the event message can be handled, otherwise {@code false}
         * @throws Exception when validating of the given {@code eventMessage} fails
         */
        boolean canHandle(EventMessage eventMessage, ProcessingContext context, Segment segment) throws Exception;
    }

    /**
     * Functional interface defining the processing of a batch of {@link EventMessage}s within a
     * {@link ProcessingContext}.
     */
    @FunctionalInterface
    interface BatchProcessor {

        /**
         * Processes a batch of entries in the processing context.
         *
         * @param entries  The batch of event messages to be processed.
         * @param context The processing context in which the event messages are processed.
         * @return A stream of messages resulting from the processing of the event messages.
         */
        MessageStream.Empty<Message> process(List<MessageStream.Entry<? extends EventMessage>> entries,
                                             ProcessingContext context);
    }

    /**
     * Package private builder class to construct a {@code WorkPackage}. Not used for validation of the fields as is the
     * case with most builders, but purely to clarify the construction of a {@code WorkPackage}.
     */
    static class Builder {

        private @Nullable String name;
        private @Nullable TokenStore tokenStore;
        private @Nullable UnitOfWorkFactory unitOfWorkFactory;
        private @Nullable ExecutorService executorService;
        private @Nullable EventFilter eventFilter;
        private @Nullable BatchProcessor batchProcessor;
        private @Nullable Segment segment;
        private @Nullable TrackingToken initialToken;
        private int batchSize = 1;
        private long claimExtensionThreshold = 5000;
        private SegmentProgressStrategyFactory progressStrategyFactory = SegmentProgressStrategyFactory.tokenStoring();
        private @Nullable Consumer<UnaryOperator<TrackerStatus>> segmentStatusUpdater;
        @Deprecated(forRemoval = true, since = "5.2.0")
        private Clock clock = ClockUtils.get();
        private Supplier<ProcessingContext> schedulingProcessingContextProvider = () ->
                new EventSchedulingProcessingContext(EmptyApplicationContext.INSTANCE);

        /**
         * The {@code name} of the processor this {@code WorkPackage} processes events for.
         *
         * @param name the name of the processor this {@code WorkPackage} processes events for
         * @return the current Builder instance, for fluent interfacing
         */
        Builder name(String name) {
            this.name = name;
            return this;
        }

        /**
         * The storage solution of {@link TrackingToken}s. Used to extend claims on and update the
         * {@code initialToken}.
         *
         * @param tokenStore the storage solution of {@link TrackingToken}s
         * @return the current Builder instance, for fluent interfacing
         */
        Builder tokenStore(TokenStore tokenStore) {
            this.tokenStore = tokenStore;
            return this;
        }

        /**
         * A {@link UnitOfWorkFactory} used to invoke {@link TokenStore} operations and event processing inside a
         * {@link UnitOfWork} (you may use
         * {@link TransactionalUnitOfWorkFactory to execute those operations transactionally}.
         *
         * @param unitOfWorkFactory a factory for {@link UnitOfWork} used to invoke {@link TokenStore} operations and
         *                          event processing
         * @return the current Builder instance, for fluent interfacing
         */
        Builder unitOfWorkFactory(UnitOfWorkFactory unitOfWorkFactory) {
            this.unitOfWorkFactory = unitOfWorkFactory;
            return this;
        }

        /**
         * A {@link ExecutorService} used to run this work package's tasks in.
         *
         * @param executorService a {@link ExecutorService} used to run this work package's tasks in
         * @return the current Builder instance, for fluent interfacing
         */
        Builder executorService(ExecutorService executorService) {
            this.executorService = executorService;
            return this;
        }

        /**
         * Checks whether a buffered event can be handled by this package's {@code segment}.
         *
         * @param eventFilter checks whether a buffered event can be handled by this package's {@code segment}
         * @return the current Builder instance, for fluent interfacing
         */
        Builder eventFilter(EventFilter eventFilter) {
            this.eventFilter = eventFilter;
            return this;
        }

        /**
         * A processor of a batch of events.
         *
         * @param batchProcessor processes a batch of events
         * @return the current Builder instance, for fluent interfacing
         */
        Builder batchProcessor(BatchProcessor batchProcessor) {
            this.batchProcessor = batchProcessor;
            return this;
        }

        /**
         * The {@link Segment} this work package is in charge of.
         *
         * @param segment the {@link Segment} this work package is in charge of
         * @return the current Builder instance, for fluent interfacing
         */
        Builder segment(Segment segment) {
            this.segment = segment;
            return this;
        }

        /**
         * The initial {@link TrackingToken} when this package starts processing events.
         *
         * @param initialToken the initial {@link TrackingToken} when this package starts processing events
         * @return the current Builder instance, for fluent interfacing
         */
        Builder initialToken(TrackingToken initialToken) {
            this.initialToken = initialToken;
            return this;
        }

        /**
         * The amount of events to be processed in a single batch. Defaults to {@code 1};
         *
         * @param batchSize the amount of events to be processed in a single batch
         * @return the current Builder instance, for fluent interfacing
         */
        Builder batchSize(int batchSize) {
            this.batchSize = batchSize;
            return this;
        }

        /**
         * The time in milliseconds after which the claim of the {@link TrackingToken} will be extended. Will only be
         * used in absence of regular token update through event processing. Defaults to {@code 5000};
         *
         * @param claimExtensionThreshold the time in milliseconds after which the claim of the {@link TrackingToken}
         *                                will be extended
         * @return the current Builder instance, for fluent interfacing
         */
        Builder claimExtensionThreshold(long claimExtensionThreshold) {
            this.claimExtensionThreshold = claimExtensionThreshold;
            return this;
        }

        /**
         * The {@link SegmentProgressStrategyFactory} that creates this package's {@link SegmentProgressStrategy},
         * deciding how the segment's progress is persisted. Defaults to
         * {@link SegmentProgressStrategyFactory#tokenStoring()} (store the batch-end token every batch).
         *
         * @param progressStrategyFactory the factory creating this package's progress strategy
         * @return the current Builder instance, for fluent interfacing
         */
        Builder progressStrategyFactory(SegmentProgressStrategyFactory progressStrategyFactory) {
            this.progressStrategyFactory = progressStrategyFactory;
            return this;
        }

        /**
         * Lambda to be invoked whenever the status of this package's {@code segment} changes.
         *
         * @param segmentStatusUpdater lambda to be invoked whenever the status of this package's {@code segment}
         *                             changes
         * @return the current Builder instance, for fluent interfacing
         */
        Builder segmentStatusUpdater(Consumer<UnaryOperator<TrackerStatus>> segmentStatusUpdater) {
            this.segmentStatusUpdater = segmentStatusUpdater;
            return this;
        }

        /**
         * Defines the {@link Clock} used for time dependent operations. For example used to update whenever this
         * {@code WorkPackage} updated the {@link TrackingToken} claim last.
         *
         * @param clock the {@link Clock} used for time dependent operations
         * @return the current Builder instance, for fluent interfacing
         * @deprecated Use {@link ClockUtils#set(Clock)} if you have to provide a non-default {@link Clock} instance.
         */
        @Deprecated(forRemoval = true, since = "5.2.0")
        Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        /**
         * Provides a {@link ProcessingContext} used to evaluate whether an event can be scheduled for processing by
         * this {@code WorkPackage}. The provided {@code ProcessingContext} is enriched with resources from the
         * {@link MessageStream.Entry} to evaluate whether the event can be handled by this package's {@link Segment}.
         * Currently, the only usage of the context is for
         * {@link EventHandlingComponent#sequenceIdentifierFor(EventMessage, ProcessingContext)} execution.
         *
         * @param schedulingProcessingContextProvider The {@link ProcessingContext} provider.
         * @return The current Builder instance, for fluent interfacing.
         */
        Builder schedulingProcessingContextProvider(
                Supplier<ProcessingContext> schedulingProcessingContextProvider
        ) {
            Objects.requireNonNull(schedulingProcessingContextProvider,
                                   "schedulingProcessingContextProvider may not be null.");
            this.schedulingProcessingContextProvider = schedulingProcessingContextProvider;
            return this;
        }

        /**
         * Initializes a {@code WorkPackage} as specified through this Builder.
         *
         * @return a {@code WorkPackage} as specified through this Builder
         */
        WorkPackage build() {
            return new WorkPackage(this);
        }
    }

    /**
     * Marker interface defining a unit of work containing one or more event messages to be processed by this work
     * package.
     */
    private interface ProcessingEntry {

        /**
         * Return the position of this processing entry.
         *
         * @return The position of this processing entry.
         */
        TrackingToken trackingToken();

        /**
         * Add this entry's events to the {@code eventBatch}, overriding the raw stream token already present in the
         * entry's context with the given {@code wrappedToken}.
         * <p>
         * The raw token stored in the entry's context is the position as reported by the event source (e.g. a plain
         * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.GlobalSequenceTrackingToken}).
         * That raw value is insufficient for correct per-event processing: {@code wrappedToken} is the result of
         * {@link WrappedToken#advance(TrackingToken, TrackingToken)} applied to the previous batch position and this
         * entry's raw token, so it encodes additional state — most importantly, during a replay it is a
         * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.ReplayToken} wrapping the raw
         * position. Without this override, replay-detection logic such as
         * {@link
         * org.axonframework.messaging.eventhandling.processing.streaming.token.ReplayToken#isReplay(TrackingToken)} and
         * {@link
         * org.axonframework.messaging.eventhandling.processing.streaming.token.ReplayToken#concludesReplay(TrackingToken)}
         * would always see a plain token and never recognise the replay boundary, causing all events in a batch to be
         * mis-classified.
         *
         * @param eventBatch   the list of events to add this entry's events to
         * @param wrappedToken the result of {@link WrappedToken#advance} for this specific event; replaces the raw
         *                     stream token in each event's context
         * @return {@code true} if at least one event of this entry was added to the batch, {@code false} if this
         * package skips all of them
         */
        boolean addToBatch(List<MessageStream.Entry<? extends EventMessage>> eventBatch, TrackingToken wrappedToken);
    }

    /**
     * Container of a {@link MessageStream.Entry}, {@code boolean} whether the given {@code eventMessage} can be
     * handled in this package, and the {@link Segment} that {@link ProcessorEventHandlingComponents} should evaluate
     * per-component eligibility against for this specific event. The combination constitutes to a processing entry
     * the {@code WorkPackage} should ingest.
     * <p>
     * {@code handlingSegment} is ordinarily this package's own {@link #segment}, but may be a narrower, pre-merge
     * sub-segment (see {@link #advanceLastDeliveredToken(TrackingToken)}) while this package's segment resulted from a
     * merge whose two halves have not yet fully converged. It is attached per-event, rather than once for the whole
     * batch, because different events in the same batch can require different sub-segments.
     */
    private record DefaultProcessingEntry(
            MessageStream.Entry<? extends EventMessage> eventEntry, boolean canHandle, Segment handlingSegment
    ) implements ProcessingEntry {

        @Override
        public TrackingToken trackingToken() {
            return TrackingToken.fromContext(eventEntry).orElse(null);
        }

        @Override
        public boolean addToBatch(
                List<MessageStream.Entry<? extends EventMessage>> eventBatch,
                TrackingToken wrappedToken
        ) {
            if (canHandle) {
                eventBatch.add(eventEntry.withResource(TrackingToken.RESOURCE_KEY, wrappedToken)
                                         .withResource(Segment.RESOURCE_KEY, handlingSegment));
            }
            return canHandle;
        }
    }

    /**
     * Container of a batch of {@link ProcessingEntry ProcessingEntries}. These entries are grouped together since they
     * should be handled within a single batch by the work package.
     */
    private static class BatchProcessingEntry implements ProcessingEntry {

        private final List<ProcessingEntry> processingEntries;

        public BatchProcessingEntry() {
            this.processingEntries = new ArrayList<>();
        }

        public void add(ProcessingEntry processingEntry) {
            processingEntries.add(processingEntry);
        }

        @Override
        public TrackingToken trackingToken() {
            return processingEntries.getFirst().trackingToken();
        }

        @Override
        public boolean addToBatch(
                List<MessageStream.Entry<? extends EventMessage>> eventBatch,
                TrackingToken wrappedToken
        ) {
            boolean added = false;
            for (ProcessingEntry entry : processingEntries) {
                added |= entry.addToBatch(eventBatch, wrappedToken);
            }
            return added;
        }
    }
}