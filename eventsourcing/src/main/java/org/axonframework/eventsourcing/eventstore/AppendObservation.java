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

import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * The terminal outcome of a single append, as reported to an {@link AppendObserver} by the
 * {@link AppendObservingEventStorageEngine}.
 * <p>
 * The {@link #context()} may already be committing or completed when the observation is made, so use it to read
 * resources only.
 *
 * @param condition the {@link AppendCondition} the append was validated against
 * @param events    the {@link TaggedEventMessage events} offered for the append, as an unmodifiable list
 * @param context   the {@link ProcessingContext} the append took place in, or {@code null} if there was none
 * @param outcome   the terminal {@link Outcome} of the append
 * @author Alexey Afanasyev
 * @see AppendObserver
 * @since 5.5.0
 */
public record AppendObservation(AppendCondition condition,
                                List<TaggedEventMessage<?>> events,
                                @Nullable ProcessingContext context,
                                Outcome outcome) {

    /**
     * Compact constructor validating that the {@code condition}, {@code events} and {@code outcome} are not
     * {@code null}, and taking an unmodifiable copy of the given {@code events}.
     */
    public AppendObservation {
        Objects.requireNonNull(condition, "The condition parameter cannot be null.");
        Objects.requireNonNull(events, "The events parameter cannot be null.");
        events = List.copyOf(events);
        Objects.requireNonNull(outcome, "The outcome parameter cannot be null.");
    }

    /**
     * The terminal outcome of an append: exactly one of {@link Committed}, {@link Rejected}, {@link Failed} or
     * {@link RolledBack}.
     */
    public sealed interface Outcome {

        /**
         * The append was committed, making its events visible to consumers.
         *
         * @param consistencyMarker the {@link ConsistencyMarker} the {@link EventStorageEngine} returned for the
         *                          committed append
         */
        record Committed(ConsistencyMarker consistencyMarker) implements Outcome {

            /**
             * Compact constructor validating that the {@code consistencyMarker} is not {@code null}.
             */
            public Committed {
                Objects.requireNonNull(consistencyMarker, "The consistencyMarker parameter cannot be null.");
            }
        }

        /**
         * The append was rejected because events matching the {@link AppendCondition#criteria() criteria} of its
         * {@link AppendCondition} were appended beyond its
         * {@link AppendCondition#consistencyMarker() consistency marker}.
         *
         * @param exception the {@link AppendEventsTransactionRejectedException} describing the rejection
         */
        record Rejected(AppendEventsTransactionRejectedException exception) implements Outcome {

            /**
             * Compact constructor validating that the {@code exception} is not {@code null}.
             */
            public Rejected {
                Objects.requireNonNull(exception, "The exception parameter cannot be null.");
            }
        }

        /**
         * The append failed for a reason other than a violated {@link AppendCondition}, for example because the
         * underlying storage was unavailable.
         * <p>
         * The events may still be stored, for example when the storage did not confirm the commit.
         *
         * @param cause the failure
         */
        record Failed(Throwable cause) implements Outcome {

            /**
             * Compact constructor validating that the {@code cause} is not {@code null}.
             */
            public Failed {
                Objects.requireNonNull(cause, "The cause parameter cannot be null.");
            }
        }

        /**
         * The append was rolled back, typically because another step of the {@link ProcessingContext} failed.
         * <p>
         * The events may still be stored when that step failed after the append was committed, depending on whether the
         * {@link EventStorageEngine} writes within the surrounding transaction.
         */
        record RolledBack() implements Outcome {

        }
    }
}
