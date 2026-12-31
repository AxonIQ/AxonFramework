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

package org.axonframework.messaging.eventhandling.processing.streaming.progress;

import org.axonframework.common.annotation.Internal;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.processing.streaming.segmenting.Segment;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

/**
 * The handle a {@link SegmentProgressStrategy} uses to observe and persist the progress of the single {@link Segment} it
 * is bound to, provided to the strategy on
 * {@link SegmentProgressStrategyFactory#create(SegmentProgressContext) creation}.
 * <p>
 * The context owns token persistence and claim extension: a strategy decides <em>which</em> {@link TrackingToken} is safe
 * and calls {@link #persistProgress(TrackingToken, ProcessingContext)}, which performs the monotonic store and resets
 * the claim-extension deadline, or calls {@link #extendClaim(ProcessingContext)} to verify ownership and refresh the
 * claim without storing a token. The strategy never touches the
 * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore} directly. This keeps the
 * store decision (and the claim-extension timing coupled to it) behind the context, so a strategy carries only the
 * decision logic.
 * <p>
 * Three tokens describe the progress of the segment. The {@link #lastConsumedToken()} is the furthest position read,
 * including events the segment skipped. The {@link #lastHandledToken()} is the last event handed to the handler. The
 * {@link #lastStoredToken()} is the last position persisted. When the stored token covers the last handled event, every
 * event after the last handled one, up to the consumed token, was skipped, so a strategy can store the consumed token
 * without waiting for any handler.
 * <p>
 * <b>Internal API.</b> This interface is marked {@link Internal}: it is the contract between a streaming processor and a
 * progress strategy, consumed by advanced (and out-of-module) strategies rather than by end users, and its shape may
 * change in a minor or patch release.
 *
 * @author Allard Buijze
 * @see SegmentProgressStrategy
 * @since 5.3.0
 */
@Internal
public interface SegmentProgressContext {

    /**
     * Returns the {@link Segment} this strategy is responsible for.
     *
     * @return the segment this strategy is bound to
     */
    Segment segment();

    /**
     * Returns the highest {@link TrackingToken} consumed so far for this segment, or {@code null} if nothing has been
     * consumed yet. This includes events the segment skipped, for example because they belong to another segment.
     * <p>
     * This is the position a strategy treats as "safe up to here" when deciding what to persist.
     *
     * @return the last consumed token, or {@code null} if nothing has been consumed yet
     */
    @Nullable
    TrackingToken lastConsumedToken();

    /**
     * Returns the {@link TrackingToken} of the last event handed to the handler for this segment, or the token the
     * segment was claimed at when no event has been handed to it since. Unlike {@link #lastConsumedToken()}, skipped
     * events do not move it.
     * <p>
     * Events between this token and the {@link #lastConsumedToken()} were skipped, so storing the consumed position
     * instead of this one changes nothing for the handler: on a restart, the skipped events would be skipped again.
     * <p>
     * This token and the {@link #lastStoredToken()} can be wrapped, for example in a merged or replay token, and
     * {@link TrackingToken#covers(TrackingToken)} fails for some combinations of wrapped tokens. Compare them with
     * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingTokenUtils#coversWhenUnwrapped(TrackingToken, TrackingToken)}
     * instead.
     * <p>
     * Defaults to the {@link #lastConsumedToken()}, treating every consumed event as handled. That is the safe answer
     * for a context that does not tell skipped events apart.
     *
     * @return the token of the last handled event, or {@code null} if nothing has been handled and the segment was
     * claimed at the start of the stream
     */
    @Nullable
    default TrackingToken lastHandledToken() {
        return lastConsumedToken();
    }

    /**
     * Returns the {@link TrackingToken} last stored for this segment, either at claim time or through
     * {@link #persistProgress(TrackingToken, ProcessingContext)}.
     * <p>
     * Like the {@link #lastHandledToken()}, this token can be wrapped, so compare it with
     * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingTokenUtils#coversWhenUnwrapped(TrackingToken, TrackingToken)}
     * instead of {@link TrackingToken#covers(TrackingToken)}.
     * <p>
     * Defaults to {@code null}, for a context that does not track its stored token.
     *
     * @return the last stored token, or {@code null} when no token is stored yet (the segment starts at the beginning
     * of the stream) or the context does not track it
     */
    @Nullable
    default TrackingToken lastStoredToken() {
        return null;
    }

    /**
     * Wakes the segment's worker so a commit cycle runs. The lever a strategy uses to act on out-of-band work (such as
     * an asynchronous checkpoint request) recorded between worker cycles; safe to call from any thread.
     */
    void scheduleWorker();

    /**
     * Persists {@code candidate} as this segment's progress within the given {@code context}, keeping the stored
     * {@link TrackingToken} monotonic. A {@code null}, already-stored, or non-advancing token is ignored; a successful
     * store also resets the claim-extension deadline. The store runs as part of {@code context} so it commits atomically
     * with the surrounding batch (or release) transaction.
     *
     * @param candidate the token the strategy decided is safe, or {@code null} for nothing to persist
     * @param context   the processing context whose transaction the store participates in
     * @return a {@link CompletableFuture} completing when the store (if any) has been applied
     */
    CompletableFuture<Void> persistProgress(@Nullable TrackingToken candidate, ProcessingContext context);

    /**
     * Extends the token-store claim on this segment within the given {@code context}, verifying that this node still
     * owns the segment without advancing the stored {@link TrackingToken}.
     * <p>
     * A strategy that holds a token back can call this to verify ownership and refresh the claim-extension deadline
     * directly, without holding a reference to the
     * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore} or processor name.
     * The returned future completes exceptionally (typically with
     * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.store.UnableToClaimTokenException})
     * when the token does not exist or is claimed by another node.
     * <p>
     * Defaults to throwing {@link UnsupportedOperationException} so existing implementations remain compatible without
     * silently skipping the ownership check.
     *
     * @param context the processing context whose transaction the claim extension participates in
     * @return a {@link CompletableFuture} completing when the claim has been extended
     * @throws UnsupportedOperationException if this context does not support extending claims
     * @since 5.5.0
     */
    default CompletableFuture<Void> extendClaim(ProcessingContext context) {
        throw new UnsupportedOperationException("Claim extension is not supported by this SegmentProgressContext.");
    }
}
