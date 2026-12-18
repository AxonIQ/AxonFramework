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

package org.axonframework.messaging.core;

import org.axonframework.messaging.core.MessageStream.Entry;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Utility methods to work with Project Reactor's {@link Flux fluxes}.
 *
 * @author John Hendrikx
 * @since 5.0.0
 */
public final class FluxUtils {

    private FluxUtils() {
    }

    /**
     * Creates a Flux containing the {@link MessageStream.Entry entries} provided by the given {@code source}. Note that
     * multiple invocations of this method on the same {@code source}, or otherwise any components consuming entries
     * from the given {@code source} will cause entries to be consumed by only one of the fluxes or competing
     * consumers.
     * <p>
     * Entries are read from the {@code source} on the thread that requests them, or on a thread of
     * {@link Schedulers#boundedElastic()} when the {@code source} reports later that entries became available.
     *
     * @param source the {@code MessageStream} providing the elements
     * @param <M>    the type of {@code Message} returned by the source
     * @return a {@code Flux} with the elements provided by the source
     */
    public static <M extends Message> Flux<MessageStream.Entry<M>> of(MessageStream<? extends M> source) {
        return of(source, Schedulers.boundedElastic());
    }

    /**
     * Creates a Flux containing the {@link MessageStream.Entry entries} provided by the given {@code source}, as
     * {@link #of(MessageStream)} does, but reading entries that the {@code source} reports to be available later on a
     * thread of the given {@code scheduler}.
     * <p>
     * The thread on which the {@code source} reports this is usually shared with other streams, and is only used to
     * schedule the read. The given {@code scheduler} must therefore not run tasks on the scheduling thread, as
     * {@link Schedulers#immediate()} does. Downstream operators and the subscriber receive the entries on the thread
     * that read them.
     *
     * @param source    the {@code MessageStream} providing the elements
     * @param scheduler the {@link Scheduler} on which to read entries that become available after the subscription,
     *                  for example a single thread scheduler for a source that must be read from one specific thread
     * @param <M>       the type of {@code Message} returned by the source
     * @return a {@code Flux} with the elements provided by the source
     */
    public static <M extends Message> Flux<MessageStream.Entry<M>> of(MessageStream<? extends M> source,
                                                                      Scheduler scheduler) {
        return Flux.create(emitter -> {
            FluxStreamAdapter<M> fluxTask = new FluxStreamAdapter<>(source, emitter);
            AtomicBoolean scheduled = new AtomicBoolean();

            emitter.onRequest(i -> fluxTask.process());
            emitter.onDispose(source::close);
            source.setCallback(() -> {
                if (scheduled.compareAndSet(false, true)) {  // signals that arrive before the read starts share one read
                    try {
                        scheduler.schedule(() -> {
                            scheduled.set(false);
                            fluxTask.process();
                        });
                    }
                    catch (RejectedExecutionException e) {
                        emitter.error(e);
                    }
                }
            });
        });
    }

    /**
     * Create a stream that provides the {@link Message Messages} returned by the given {@code flux}, automatically
     * wrapped in an {@link Entry}.
     *
     * @param flux The {@link Flux} providing the {@link Message Messages} to stream.
     * @param <M>  The type of {@link Message} contained in the {@link Entry entries} of this stream.
     * @return A stream of {@link Entry entries} that returns the {@link Message Messages} provided by the given
     * {@code flux}.
     */
    public static <M extends Message> MessageStream<M> asMessageStream(Flux<M> flux) {
        return asMessageStream(flux, message -> Context.empty());
    }

    /**
     * Create a stream that provides the {@link Message Messages} returned by the given {@code flux}, automatically
     * wrapped in an {@link Entry} with the resulting {@link Context} from the {@code contextSupplier}.
     * <p>
     * The given {@code flux} is subscribed with {@link Flux#contextCapture() ThreadLocal context capture}: the
     * resulting stream subscribes the flux with a plain, context-less subscriber, so without an explicit capture the
     * flux's Reactor {@code Context} would always be empty, and thread-bound state present at subscription -- such as
     * the tracing span and observation a message handler runs under -- could never reach the flux's operators or
     * context-reading instrumentation (for example Spring Boot's R2DBC observation) downstream.
     *
     * @param flux            The {@link Flux} providing the {@link Message Messages} to stream.
     * @param contextSupplier A {@link Function} ingesting each {@link Message} from the given {@code flux} returning
     *                        the {@link Context} to set for the {@link Entry} the {@code Message} is wrapped in.
     * @param <M>             The type of {@link Message} contained in the {@link Entry entries} of this stream.
     * @return A stream of {@link Entry entries} that returns the {@link Message Messages} provided by the given
     * {@code flux} with a {@link Context} provided by the {@code contextSupplier}.
     */
    public static <M extends Message> MessageStream<M> asMessageStream(Flux<M> flux,
                                                                       Function<M, Context> contextSupplier) {
        return new FluxMessageStream<>(flux.<MessageStream.Entry<M>>map(
                                                   message -> new SimpleEntry<>(
                                                           message,
                                                           contextSupplier.apply(message)
                                                   ))
                                           .contextCapture());
    }

    /**
     * Converts a {@link Supplier} of {@link MessageStream} into a reactor-core {@link Publisher}. The provided
     * {@code stream} will supply the {@code MessageStream}, and its entries will be transformed into a reactive stream
     * of messages.
     *
     * @param <M>    The type of {@link Message} contained in the {@link MessageStream}.
     * @param stream A {@link Supplier} that provides a {@link MessageStream} of messages to be published as a reactive
     *               stream.
     * @return A {@link Publisher} emitting the messages from the provided {@link MessageStream}.
     */
    public static <M extends Message> Publisher<M> streamToPublisher(Supplier<MessageStream<M>> stream) {
        return Mono.fromSupplier(stream)
                   .flatMapMany(FluxUtils::of)
                   .map(MessageStream.Entry::message);
    }

    static class FluxStreamAdapter<M extends Message> {

        private final AtomicInteger pendingSignals = new AtomicInteger();
        private final MessageStream<M> source;
        private final FluxSink<MessageStream.Entry<M>> emitter;

        @SuppressWarnings("unchecked")
        public FluxStreamAdapter(MessageStream<? extends M> source, FluxSink<MessageStream.Entry<M>> emitter) {
            this.source = (MessageStream<M>) source;
            this.emitter = emitter;
        }

        /**
         * Emits the entries the {@link MessageStream} has available, as far as downstream demand allows. Invoked on
         * every new demand and on every progress signal of the source.
         * <p>
         * A signal that arrives while another invocation is emitting, such as a subscriber requesting more from within
         * {@code onNext}, is not dropped: the emitting invocation drains again until no signal is left unhandled.
         * Dropping it would stall the stream, as the source only signals progress again after it was found empty.
         */
        public void process() {
            if (pendingSignals.getAndIncrement() != 0) {
                return;
            }
            int missed = 1;
            do {
                try {
                    long remaining = emitter.requestedFromDownstream();

                    /*
                     * Read the availability after every entry, also when the demand is used up. That read lets the
                     * source observe an end it already reached, and otherwise keeps it waiting for the signal that
                     * announces the end, which a source that was not read after its last entry ignores. Ask once per
                     * decision and reuse the answer, as a second read can take an entry that arrived in between and
                     * leave it without a signal to wake this loop.
                     */

                    boolean available = source.hasNextAvailable();

                    while (available && remaining-- > 0 && !emitter.isCancelled()) {
                        source.next().ifPresent(emitter::next);
                        available = source.hasNextAvailable();
                    }

                    if (!available && source.isCompleted()) {
                        source.error().ifPresentOrElse(emitter::error, emitter::complete);
                    }
                } catch (Exception e) {
                    // The emitter's onDispose(source::close) closes the source once the error terminates the
                    // sink, so no explicit close() is needed here (avoids a duplicate close).
                    emitter.error(e);
                    return;
                }
                missed = pendingSignals.addAndGet(-missed);
            } while (missed != 0);
        }
    }
}
