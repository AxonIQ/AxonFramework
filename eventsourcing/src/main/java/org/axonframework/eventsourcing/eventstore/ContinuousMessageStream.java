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

package org.axonframework.eventsourcing.eventstore;

import org.axonframework.common.FutureUtils;
import org.axonframework.common.Registration;
import org.axonframework.common.annotation.Internal;
import org.axonframework.messaging.core.AbstractMessageStream;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A {@link MessageStream} implementation that continuously fetches event messages from a configurable data source. This
 * stream has no defined end and will continue retrieving new batches of data as they become available.
 * <p>
 * The stream relies on externally provided functional strategies to control its behavior:
 * <ul>
 *     <li>A {@code fetcher} to obtain a {@link CompletableFuture} for the next batch of elements. The fetcher owns all
 *          cursor/position state internally and is simply called each time more data is needed.</li>
 *     <li>A {@code converter} to transform fetched elements into {@link Entry} instances.</li>
 *     <li>A {@code callbackTracker} to manage callback registration for new data availability.</li>
 * </ul>
 * The stream supports lifecycle management through {@link #close()} and
 * callback registration via {@link #setCallback(Runnable)}.
 *
 * @param <E> the type of the raw elements returned by the fetcher before conversion to {@link EventMessage}s
 * @author John Hendrikx
 * @since 5.0.0
 */
@Internal
public final class ContinuousMessageStream<E> extends AbstractMessageStream<EventMessage> {

    private final Supplier<CompletableFuture<List<E>>> fetcher;
    private final BiFunction<ContinuousMessageStream<?>, Runnable, Registration> callbackTracker;
    private final Function<E, Entry<EventMessage>> converter;

    private List<E> data = List.of();
    private @Nullable Throwable error;
    private int position;  // position within data
    private @Nullable Registration callbackRegistration;
    private boolean sealed;
    private @Nullable CompletableFuture<List<E>> inFlightFetch;
    private boolean refetchRequested;

    /**
     * Creates a new {@code ContinuousMessageStream} instance configured with the given synchronous {@code fetcher}.
     * <p>
     * For non-blocking asynchronous fetching, prefer {@link #async(Supplier, Function, BiFunction)}.
     *
     * @param fetcher         a supplier that returns the next batch of elements to emit. The fetcher is responsible
     *                        for tracking its own position; it is called repeatedly whenever the stream needs more
     *                        data. Must not return {@code null}, but may return an empty list to indicate no new data
     *                        is currently available
     * @param converter       a function converting each fetched element into an {@link Entry} containing an
     *                        {@link EventMessage}
     * @param callbackTracker a function that, given this stream and a callback {@link Runnable}, registers a listener
     *                        and returns a {@link Registration} allowing it to be canceled
     */
    public ContinuousMessageStream(
            Supplier<List<E>> fetcher,
            Function<E, Entry<EventMessage>> converter,
            BiFunction<ContinuousMessageStream<?>, Runnable, Registration> callbackTracker
    ) {
        this(wrapSyncFetcher(fetcher), converter, callbackTracker, true);
    }

    /**
     * Creates a new {@code ContinuousMessageStream} instance configured with the given asynchronous {@code fetcher}.
     *
     * @param fetcher         a supplier returning a {@link CompletableFuture} for the next batch of elements to emit.
     *                        The fetcher is responsible for tracking its own position; it is called whenever the stream
     *                        needs more data and no fetch is currently in flight. Must not return {@code null}, and may
     *                        complete with an empty list to indicate no new data is currently available
     * @param converter       a function converting each fetched element into an {@link Entry} containing an
     *                        {@link EventMessage}
     * @param callbackTracker a function that, given this stream and a callback {@link Runnable}, registers a listener
     *                        and returns a {@link Registration} allowing it to be canceled
     * @param <E>             the type of the raw elements returned by the fetcher before conversion to
     *                        {@link EventMessage}s
     * @return a new {@code ContinuousMessageStream} backed by the given asynchronous {@code fetcher}
     */
    public static <E> ContinuousMessageStream<E> async(
            Supplier<CompletableFuture<List<E>>> fetcher,
            Function<E, Entry<EventMessage>> converter,
            BiFunction<ContinuousMessageStream<?>, Runnable, Registration> callbackTracker
    ) {
        return new ContinuousMessageStream<>(fetcher, converter, callbackTracker, true);
    }

    private ContinuousMessageStream(
            Supplier<CompletableFuture<List<E>>> fetcher,
            Function<E, Entry<EventMessage>> converter,
            BiFunction<ContinuousMessageStream<?>, Runnable, Registration> callbackTracker,
            boolean ignored
    ) {
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.converter = Objects.requireNonNull(converter, "converter");
        this.callbackTracker = Objects.requireNonNull(callbackTracker, "callbackTracker");
    }

    private static <E> Supplier<CompletableFuture<List<E>>> wrapSyncFetcher(Supplier<List<E>> fetcher) {
        Objects.requireNonNull(fetcher, "fetcher");
        return () -> CompletableFuture.completedFuture(fetcher.get());
    }

    @Override
    protected void onCompleted() {
        seal();
    }

    @Override
    protected FetchResult.NoValue<Entry<EventMessage>> terminalState() {
        if (sealed && position >= data.size()) {
            return error == null ? FetchResult.completed() : FetchResult.error(error);
        }
        return FetchResult.notReady();
    }

    @Override
    protected FetchResult<Entry<EventMessage>> fetchNext() {
        CompletableFuture<List<E>> reservation = null;
        synchronized (this) {
            if (callbackRegistration == null) {
                this.callbackRegistration = callbackTracker.apply(this, this::onExternalSignal);
            }

            if (position >= data.size() && !sealed && inFlightFetch == null) {
                reservation = new CompletableFuture<>();
                this.inFlightFetch = reservation;
            }
        }

        if (reservation != null) {
            fetchMore(reservation);
        }

        E element;
        synchronized (this) {
            if (position >= data.size()) {
                if (inFlightFetch != null) {
                    return FetchResult.notReady();
                }

                if (sealed) {  // can happen if closed explicitely or because there was an error
                    return error == null ? FetchResult.completed() : FetchResult.error(error);
                }

                return FetchResult.notReady();
            }

            element = data.get(position++);
        }

        Entry<EventMessage> nextEntry = converter.apply(element);

        return FetchResult.of(nextEntry);
    }

    private void fetchMore(CompletableFuture<List<E>> reservation) {
        CompletableFuture<List<E>> future;
        try {
            future = Objects.requireNonNull(fetcher.get(), "fetcher must not return null");
        } catch (Exception e) {
            synchronized (this) {
                if (this.inFlightFetch == reservation) {
                    this.inFlightFetch = null;
                    if (!sealed) {
                        error = e;
                        seal();
                    }
                }
            }
            return;
        }

        synchronized (this) {
            if (sealed || this.inFlightFetch != reservation) {
                future.cancel(false);
                return;
            }
            this.inFlightFetch = future;
        }

        future.whenComplete((result, throwable) -> onFetchComplete(future, result, throwable));
    }

    private void onFetchComplete(CompletableFuture<List<E>> future,
                                 @Nullable List<E> result,
                                 @Nullable Throwable throwable) {
        boolean shouldSignal = false;

        synchronized (this) {
            if (sealed || this.inFlightFetch != future) {
                return;
            }
            this.inFlightFetch = null;

            if (throwable != null) {
                error = FutureUtils.unwrap(throwable);
                seal();
                shouldSignal = true;
            } else {
                this.data = result != null ? result : List.of();
                this.position = 0;

                if (!this.data.isEmpty() || this.refetchRequested) {
                    this.refetchRequested = false;
                    shouldSignal = true;
                }
            }
        }

        if (shouldSignal) {
            signalProgress();
        }
    }

    private void onExternalSignal() {
        synchronized (this) {
            if (sealed) {
                return;
            }
            if (inFlightFetch != null) {
                refetchRequested = true;
                return;
            }
        }

        signalProgress();
    }

    private synchronized void seal() {
        if (!sealed) {
            sealed = true;

            if (callbackRegistration != null) {
                callbackRegistration.cancel();
            }
            if (inFlightFetch != null) {
                inFlightFetch.cancel(false);
                inFlightFetch = null;
            }
        }
    }
}