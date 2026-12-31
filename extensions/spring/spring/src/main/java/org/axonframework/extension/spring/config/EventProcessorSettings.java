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

package org.axonframework.extension.spring.config;

import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessor;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;

/**
 * Event processor settings.
 * <p>
 * Subclasses are segregating settings for the different processors.
 *
 * @author Simon Zambrovski
 * @since 5.0.0
 */
public sealed interface EventProcessorSettings {

    /**
     * Key for default settings. Intentionally contains <code>..</code> to avoid potential package name clashing.
     */
    String DEFAULT = "..default";

    /**
     * Key for the default settings specific to {@link ProcessorMode#POOLED pooled streaming} processors.
     * <p>
     * These are the settings every {@link PooledStreamingEventProcessor pooled streaming processor} starts from, as
     * opposed to the {@link #DEFAULT} settings that apply to processors without settings of their own, regardless of
     * their mode. Intentionally contains
     * <code>..</code> to avoid potential package name clashing.
     */
    String DEFAULT_POOLED = "..default.pooled";

    /**
     * Key for the default settings specific to {@link ProcessorMode#SUBSCRIBING subscribing} processors.
     * <p>
     * These are the settings every {@link SubscribingEventProcessor subscribing processor} starts from, as opposed to
     * the {@link #DEFAULT} settings that apply to processors without settings of their own, regardless of their mode.
     * Intentionally contains
     * <code>..</code> to avoid potential package name clashing.
     */
    String DEFAULT_SUBSCRIBING = "..default.subscribing";

    /**
     * Holder class to be able to retrieve a map of those by a single non-parameterized class.
     *
     * @param settings setting to wrap.
     */
    record MapWrapper(Map<String, EventProcessorSettings> settings) {

    }

    /**
     * The processing modes of an {@link EventProcessor}.
     */
    enum ProcessorMode {
        /**
         * Indicates a {@link SubscribingEventProcessor} should be used.
         */
        SUBSCRIBING,
        /**
         * Indicates a {@link PooledStreamingEventProcessor} should be used.
         */
        POOLED
    }

    /**
     * Retrieves the processor mode.
     *
     * @return processor mode.
     */
    ProcessorMode processorMode();

    /**
     * Name of the bean acting as source for this processor.
     *
     * @return only used if non-null.
     */
    @Nullable
    String source();

    /**
     * Settings for subscribing event processor.
     */
    non-sealed interface SubscribingEventProcessorSettings extends EventProcessorSettings {

        @Override
        default ProcessorMode processorMode() {
            return ProcessorMode.SUBSCRIBING;
        }
    }

    /**
     * Settings for pooled event processor.
     */
    non-sealed interface PooledEventProcessorSettings extends EventProcessorSettings {

        /**
         * Retrieves the processor mode.
         *
         * @return processor mode.
         */
        default ProcessorMode processorMode() {
            return ProcessorMode.POOLED;
        }

        /**
         * Initial segment count.
         * <p>
         * Only applied when set, so a value that is not set leaves the initial segment count of the processor
         * configuration untouched.
         *
         * @return the initial segment count, or {@code null} when unset
         */
        @Nullable
        Integer initialSegmentCount();

        /**
         * Retrieves token claim interval.
         * <p>
         * Only applied when set, so a value that is not set leaves the token claim interval of the processor
         * configuration untouched.
         *
         * @return interval in milliseconds, or {@code null} when unset
         */
        @Nullable
        Long tokenClaimIntervalInMillis();

        /**
         * Thread count for pooled processor.
         * <p>
         * Only applied when set, so a value that is not set leaves the worker executor of the processor configuration
         * untouched.
         *
         * @return a positive integer describing the size of the thread pool, or {@code null} when unset
         */
        @Nullable
        Integer threadCount();

        /**
         * Batch size for the pooled processor.
         * <p>
         * Only applied when set, so a value that is not set leaves the batch size of the processor configuration
         * untouched.
         *
         * @return a positive integer describing the size of the batch, or {@code null} when unset
         */
        @Nullable
        Integer batchSize();

        /**
         * Threshold, in milliseconds, after which a work package extends the claim on its {@code TrackingToken} in the
         * absence of event handling.
         * <p>
         * Only applied when set, so a value that is not set leaves the claim extension threshold of the processor
         * configuration untouched.
         *
         * @return the claim extension threshold in milliseconds, or {@code null} when unset
         */
        @Nullable
        default Long claimExtensionThresholdInMillis() {
            return null;
        }

        /**
         * Whether the coordinator extends the claims of its work packages, rather than leaving that to the work
         * packages themselves.
         * <p>
         * Enable this when event handling regularly takes longer than the claim timeout of the {@code TokenStore}: a
         * work package cannot extend its own claim while it is handling a batch, nor while it waits for a thread of the
         * worker executor that lengthy handling on other segments occupies. Defaults to {@code false}.
         *
         * @return {@code true} if the coordinator extends the claims of its work packages, {@code false} otherwise
         */
        default boolean coordinatorClaimExtension() {
            return false;
        }

        /**
         * Name of the bean acting as token store for this pooled streaming processor.
         *
         * @return only used if non-null.
         */
        @Nullable
        String tokenStore();

        /**
         * Name of the bean acting as the {@link org.axonframework.messaging.core.sequencing.SequencingPolicy} this
         * pooled streaming processor applies to its assigned event handling components that do not define a more
         * specific one.
         * <p>
         * A {@link org.axonframework.messaging.core.annotation.SequencingPolicy} on an event handler method or class,
         * and a policy given when an event handling component was created manually, take precedence over this policy.
         * <p>
         * Defaults to {@code null}, in which case no processor-wide policy applies and each assigned event handling
         * component keeps deciding its own sequencing. Without a more specific policy, that is a
         * {@link org.axonframework.messaging.core.sequencing.HierarchicalSequencingPolicy} pairing a
         * {@link org.axonframework.messaging.core.sequencing.SequentialPerAggregatePolicy} with a
         * {@link org.axonframework.messaging.core.sequencing.SequentialPolicy}.
         *
         * @return only used if non-null
         * @since 5.5.0
         */
        @Nullable
        default String sequencingPolicy() {
            return null;
        }

        /**
         * The position this pooled streaming processor starts streaming from when it has no token yet.
         * <p>
         * Defaults to {@link InitialToken.Named#DEFAULT}, which keeps the initial token of the processor
         * configuration.
         *
         * @return the initial token position
         * @since 5.5.0
         */
        default InitialToken initialToken() {
            return InitialToken.Named.DEFAULT;
        }

        /**
         * The position a {@link PooledStreamingEventProcessor} starts streaming from when it has no token yet.
         * <p>
         * Either one of the {@link Named named values}, or a point in time as an {@link AtTimestamp}. The textual
         * form used by the Spring Boot properties is parsed through {@link #parse(String)}.
         *
         * @since 5.5.0
         */
        sealed interface InitialToken {

            /**
             * Parses the textual form of an initial token.
             * <p>
             * The values {@code default}, {@code first} and {@code latest} select the matching {@link Named} value,
             * ignoring case. Any other value is read as an ISO-8601 instant, such as {@code 2026-01-01T00:00:00Z}, and
             * selects an {@link AtTimestamp}.
             *
             * @param value the textual form of the initial token
             * @return the initial token the given {@code value} describes
             * @throws IllegalArgumentException if the {@code value} is neither a named value nor an ISO-8601
             *                                  instant
             */
            static InitialToken parse(String value) {
                Objects.requireNonNull(value, "The initial token cannot be null");
                String trimmed = value.trim();
                for (Named named : Named.values()) {
                    if (named.name().equalsIgnoreCase(trimmed)) {
                        return named;
                    }
                }
                try {
                    return new AtTimestamp(Instant.parse(trimmed));
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException(
                            "Invalid initial token [" + value + "]. Expected 'default', 'first', 'latest', "
                                    + "or an ISO-8601 instant such as 2026-01-01T00:00:00Z.", e
                    );
                }
            }

            /**
             * The named values a {@link PooledStreamingEventProcessor} can start from, each written as a keyword.
             */
            enum Named implements InitialToken {
                /**
                 * Keeps the initial token of the processor configuration, which is the first position of the event
                 * stream.
                 */
                DEFAULT,
                /**
                 * Starts at the first (tail) position of the event stream, handling every event the source holds.
                 */
                FIRST,
                /**
                 * Starts at the latest (head) position of the event stream, handling only events appended from then
                 * on.
                 */
                LATEST
            }

            /**
             * Starts at the position of the event stream at the given {@code timestamp}.
             *
             * @param timestamp the point in time to start streaming from
             */
            record AtTimestamp(Instant timestamp) implements InitialToken {

                /**
                 * Constructs an {@code AtTimestamp} initial token.
                 *
                 * @param timestamp the point in time to start streaming from
                 */
                public AtTimestamp {
                    Objects.requireNonNull(timestamp, "The timestamp cannot be null");
                }
            }
        }
    }
}
