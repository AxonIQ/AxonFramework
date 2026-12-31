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

package org.axonframework.extension.springboot;

import org.axonframework.common.annotation.Internal;
import org.axonframework.extension.spring.config.EventProcessorSettings;
import org.axonframework.messaging.core.sequencing.SequencingPolicy;
import org.axonframework.messaging.core.sequencing.SequentialPerAggregatePolicy;
import org.axonframework.messaging.eventhandling.EventBus;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.core.env.Environment;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Properties describing the settings for Event Processors.
 *
 * @author Allard Buijze
 * @since 3.0
 */
@ConfigurationProperties("axon.eventhandling")
public class EventProcessorProperties {

    private static final String PROCESSORS_PREFIX = "axon.eventhandling.processors";

    /**
     * Provides ProcessorSettings per processor name via Environment.
     * <p>
     * Each processor starts from the {@link Defaults defaults} of its {@link Mode}, and only the properties explicitly
     * set for that processor override them. A processor without a {@code mode} property is {@link Mode#POOLED}.
     * <p>
     * <i>This is required due to changes on how Spring Boot 4 loads configurations properties.
     * If the application configures WebMvc we get cyclic application context. By using {@link Environment} and
     * {@link Binder} to manually create the processors map we avoid this problem. See <a
     * href="https://github.com/AxonFramework/AxonFramework/issues/4010">issue #4010</a> for details.</i>
     *
     * @param environment the Spring Boot environment
     * @return the map of {@link ProcessorSettings} per processor name
     */
    @Internal
    public static Map<String, EventProcessorSettings> getProcessors(Environment environment) {
        Binder binder = Binder.get(environment);

        // Bind the same structure that EventProcessorProperties would expose, to learn the names and modes.
        Map<String, ProcessorSettings> raw =
                binder.bind(
                              "axon.eventhandling.processors",
                              Bindable.mapOf(String.class, EventProcessorProperties.ProcessorSettings.class)
                      )
                      .orElseGet(java.util.HashMap::new);

        Map<String, EventProcessorSettings> result = new HashMap<>();
        raw.forEach((name, settings) -> result.put(name, bindProcessor(binder, name, settings.getMode())));
        return result;
    }

    /**
     * Provides the {@link ProcessorSettings} of the processor with the given {@code name}, starting from the
     * {@link Defaults defaults} of the given {@code mode} instead of the mode the properties of the processor imply.
     * <p>
     * Only the properties explicitly set for that processor override these defaults. This allows the mode of an
     * {@link org.axonframework.extension.spring.config.EventProcessorDefinition} to decide the defaults of a processor,
     * as that is the most specific mode.
     *
     * @param environment the Spring Boot environment
     * @param name        the name of the processor to provide the settings for
     * @param mode        the mode to select the defaults of the processor with
     * @return the {@link ProcessorSettings} of the processor with the given {@code name}
     * @since 5.5.0
     */
    @Internal
    public static ProcessorSettings getProcessor(Environment environment, String name, Mode mode) {
        return bindProcessor(Binder.get(environment), name, mode);
    }

    private static ProcessorSettings bindProcessor(Binder binder, String name, Mode mode) {
        ProcessorSettings merged = defaultsFor(binder, mode);
        // Bind both the dotted (processors.my-processor.x) and the indexed (processors[my-processor].x) form
        Bindable<ProcessorSettings> target = Bindable.ofInstance(merged);
        binder.bind(ConfigurationPropertyName.adapt(PROCESSORS_PREFIX + "." + name, '.'), target);
        binder.bind(ConfigurationPropertyName.adapt(PROCESSORS_PREFIX + "[" + name + "]", '.'), target);
        return merged;
    }

    /**
     * Provides the {@link ProcessorSettings} for processors of the given {@code mode} that have no settings of their
     * own, being the {@link Defaults defaults} of that {@link Mode}.
     *
     * @param environment the Spring Boot environment
     * @param mode        the mode of the processor to provide the settings for
     * @return the {@link ProcessorSettings} to use for processors of the given {@code mode} without settings of their
     * own
     */
    @Internal
    public static ProcessorSettings getDefaultProcessor(Environment environment, Mode mode) {
        return defaultsFor(Binder.get(environment), mode);
    }

    private static ProcessorSettings defaultsFor(Binder binder, Mode mode) {
        ProcessorSettings defaults = new ProcessorSettings();
        binder.bind("axon.eventhandling.defaults." + mode.name().toLowerCase(java.util.Locale.ROOT),
                    Bindable.ofInstance(defaults));
        // A mode is never a default, as it is what selects the defaults to start from.
        defaults.setMode(mode);
        return defaults;
    }

    /**
     * The defaults every processor starts from, per {@link Mode}.
     */
    private final Defaults defaults = new Defaults();

    /**
     * The configuration of each of the processors. The key is the name of the processor, the value represents the
     * settings to use for the processor with that name.
     */
    private final Map<String, ProcessorSettings> processors = new HashMap<>();

    /**
     * Returns the defaults every processor starts from, per {@link Mode}.
     * <p>
     * Settings of a specific processor override these defaults, property by property.
     *
     * @return the defaults every processor starts from, per {@link Mode}
     * @since 5.5.0
     */
    public Defaults getDefaults() {
        return defaults;
    }

    /**
     * Returns the settings for each of the configured processors, by name.
     *
     * @return the settings for each of the configured processors, by name.
     */
    public Map<String, ProcessorSettings> getProcessors() {
        return processors;
    }

    /**
     * The {@link ProcessorSettings} every processor starts from, per {@link Mode}.
     * <p>
     * Configured through {@code axon.eventhandling.defaults.pooled.*} and
     * {@code axon.eventhandling.defaults.subscribing.*}.
     *
     * @since 5.5.0
     */
    public static class Defaults {

        private final ProcessorSettings pooled = new ProcessorSettings();
        private final ProcessorSettings subscribing = new ProcessorSettings();

        /**
         * Returns the settings every {@link Mode#POOLED} processor starts from.
         *
         * @return the settings every {@link Mode#POOLED} processor starts from
         */
        public ProcessorSettings getPooled() {
            return pooled;
        }

        /**
         * Returns the settings every {@link Mode#SUBSCRIBING} processor starts from.
         *
         * @return the settings every {@link Mode#SUBSCRIBING} processor starts from
         */
        public ProcessorSettings getSubscribing() {
            return subscribing;
        }
    }

    /**
     * The processing modes of an {@link EventProcessor}.
     */
    public enum Mode {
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
     * Processor settings.
     */
    public static class ProcessorSettings
            implements EventProcessorSettings.PooledEventProcessorSettings,
            EventProcessorSettings.SubscribingEventProcessorSettings {

        /**
         * Sets the source for this processor.
         * <p>
         * Defaults to streaming from the {@link org.axonframework.eventsourcing.eventstore.EventStore} when the
         * {@link #mode} is set to {@link Mode#POOLED}, and to subscribing to the {@link EventBus} when the
         * {@link #mode} is set to {@link Mode#SUBSCRIBING}.
         */
        private String source;

        /**
         * Indicates whether this processor should be Pooled, or Subscribing its source. Defaults to
         * {@link Mode#POOLED}.
         */
        private Mode mode = Mode.POOLED;

        /**
         * Indicates the number of segments that should be created when the processor starts for the first time.
         * <p>
         * Unset by default, which keeps the default of 16 for a {@link PooledStreamingEventProcessor}.
         */
        @Nullable
        private Integer initialSegmentCount;

        /**
         * The interval between attempts to claim tokens by a {@link StreamingEventProcessor}.
         * <p>
         * Unset by default, which keeps the default of 5000 milliseconds.
         */
        @Nullable
        private Long tokenClaimInterval;

        /**
         * The time unit of tokens claim interval.
         * <p>
         * Defaults to {@link TimeUnit#MILLISECONDS}.
         */
        private TimeUnit tokenClaimIntervalTimeUnit = TimeUnit.MILLISECONDS;

        /**
         * The threshold after which a work package of a {@link PooledStreamingEventProcessor} extends the claim on its
         * token, in the absence of event handling that updates the token anyway.
         * <p>
         * Unset by default, which keeps the default of 5000 milliseconds.
         */
        @Nullable
        private Long claimExtensionThreshold;

        /**
         * Indicates whether the coordinator of a {@link PooledStreamingEventProcessor} extends the claims of its work
         * packages, rather than leaving that to the work packages themselves. Enable this when event handling regularly
         * takes longer than the claim timeout of the {@link TokenStore}.
         * <p>
         * Defaults to {@code false}.
         */
        private boolean coordinatorClaimExtension = false;

        /**
         * The maximum number of threads the processor should process events with.
         * <p>
         * Unset by default, which keeps the default of 4 for a {@link PooledStreamingEventProcessor}.
         */
        @Nullable
        private Integer threadCount;

        /**
         * The maximum number of events a processor should process as part of a single batch.
         * <p>
         * Unset by default, which keeps the default of 1.
         */
        @Nullable
        private Integer batchSize;

        /**
         * Name of the {@link TokenStore} bean used for this processor.
         * <p>
         * Defaults to unset, in which case the bean named {@code tokenStore} is used, or otherwise the unique
         * {@link TokenStore} bean of the application.
         */
        @Nullable
        private String tokenStore;

        /**
         * The name of the bean that represents the sequencing policy for processing events.
         * <p>
         * Only applies to pooled streaming processors. A
         * {@link org.axonframework.messaging.core.annotation.SequencingPolicy} annotation on an event handler method or
         * class, and a policy given when an event handling component was created manually, take precedence over this
         * policy.
         * <p>
         * When no name is specified, no processor-wide policy applies. Each event handling component then keeps its own
         * sequencing, which without a more specific policy is a
         * {@link org.axonframework.messaging.core.sequencing.HierarchicalSequencingPolicy} pairing a
         * {@link SequentialPerAggregatePolicy} with a
         * {@link org.axonframework.messaging.core.sequencing.SequentialPolicy}. That keeps per-aggregate sequencing for
         * aggregate-based event stores, and falls back to full sequential processing when no aggregate identifier is
         * present.
         */
        @Nullable
        private String sequencingPolicy;

        /**
         * The position a {@link PooledStreamingEventProcessor} starts streaming from when it has no token yet.
         * <p>
         * Defaults to {@link InitialToken.Named#DEFAULT}, which keeps the first position of the event stream.
         */
        private InitialToken initialToken = InitialToken.Named.DEFAULT;

        /**
         * Returns the name of the bean that should be used as source for Event Messages. If not provided, the
         * {@link EventBus} is used as source.
         *
         * @return the name of the bean that should be used as source for Event Messages.
         */
        @Override
        public String source() {
            return source;
        }

        /**
         * Sets the name of the bean that should be used as source for Event Messages.
         *
         * @param source the name of the bean that should be used as source for Event Messages.
         */
        public void setSource(String source) {
            this.source = source;
        }

        /**
         * Returns the type of processor to configure. Defaults to {@link Mode#POOLED}.
         *
         * @return the type of processor to configure.
         */
        public Mode getMode() {
            return mode;
        }

        /**
         * Retrieves the processor mode.
         *
         * @return pooled-streaming or subscribed mode, falls back to pooled-streaming.
         */
        @Override
        public EventProcessorSettings.ProcessorMode processorMode() {
            if (Mode.SUBSCRIBING.equals(mode)) {
                return ProcessorMode.SUBSCRIBING;
            }
            return ProcessorMode.POOLED;
        }

        /**
         * Sets the type of processor that should be configured. Defaults to {@link Mode#POOLED}.
         *
         * @param mode the type of processor that should be configured.
         */
        public void setMode(Mode mode) {
            this.mode = mode;
        }

        /**
         * Returns the number of initial segments that should be created, if no segments are already present. Defaults
         * to 16 for a {@link PooledStreamingEventProcessor}.
         *
         * @return the number of initial segments that should be created, or {@code null} when unset
         */
        @Override
        @Nullable
        public Integer initialSegmentCount() {
            return initialSegmentCount;
        }

        /**
         * Sets the number of initial segments that should be created, if no segments are already present. Defaults to
         * 16 for a {@link PooledStreamingEventProcessor}.
         *
         * @param initialSegmentCount the number of initial segments that should be created.
         */
        public void setInitialSegmentCount(Integer initialSegmentCount) {
            this.initialSegmentCount = initialSegmentCount;
        }

        /**
         * Returns the interval between attempts to claim tokens by a {@link StreamingEventProcessor}. Defaults to 5000
         * milliseconds.
         *
         * @return the interval between attempts to claim tokens by a {@link StreamingEventProcessor}, or {@code null}
         * when unset
         */
        @Nullable
        public Long getTokenClaimInterval() {
            return tokenClaimInterval;
        }

        /**
         * Sets the time to wait after a failed attempt to claim any token, before making another attempt. Defaults to
         * 5000 milliseconds.
         *
         * @param tokenClaimInterval the interval between attempts to claim tokens by a
         *                           {@link StreamingEventProcessor}.
         */
        public void setTokenClaimInterval(Long tokenClaimInterval) {
            this.tokenClaimInterval = tokenClaimInterval;
        }

        /**
         * Returns the time unit used to define tokens claim interval. Defaults to {@link TimeUnit#MILLISECONDS}.
         *
         * @return the time unit used to defined tokens claim interval.
         */
        public TimeUnit getTokenClaimIntervalTimeUnit() {
            return tokenClaimIntervalTimeUnit;
        }

        @Override
        @Nullable
        public Long tokenClaimIntervalInMillis() {
            return tokenClaimInterval == null ? null : tokenClaimIntervalTimeUnit.toMillis(tokenClaimInterval);
        }

        /**
         * Sets the time unit used to defined tokens claim interval. It must be a valid value of {@link TimeUnit}.
         * Defaults to {@link TimeUnit#MILLISECONDS}.
         *
         * @param tokenClaimIntervalTimeUnit the time unit used to defined tokens claim interval.
         */
        public void setTokenClaimIntervalTimeUnit(TimeUnit tokenClaimIntervalTimeUnit) {
            this.tokenClaimIntervalTimeUnit = tokenClaimIntervalTimeUnit;
        }


        @Override
        @Nullable
        public Long claimExtensionThresholdInMillis() {
            return claimExtensionThreshold;
        }

        /**
         * Sets the threshold, in milliseconds, after which a work package of a {@link PooledStreamingEventProcessor}
         * extends the claim on its token. Defaults to 5000 milliseconds.
         *
         * @param claimExtensionThreshold the claim extension threshold in milliseconds
         */
        public void setClaimExtensionThreshold(Long claimExtensionThreshold) {
            this.claimExtensionThreshold = claimExtensionThreshold;
        }

        @Override
        public boolean coordinatorClaimExtension() {
            return coordinatorClaimExtension;
        }

        /**
         * Sets whether the coordinator of a {@link PooledStreamingEventProcessor} extends the claims of its work
         * packages. Defaults to {@code false}.
         *
         * @param coordinatorClaimExtension whether the coordinator extends the claims of its work packages
         */
        public void setCoordinatorClaimExtension(boolean coordinatorClaimExtension) {
            this.coordinatorClaimExtension = coordinatorClaimExtension;
        }

        /**
         * Returns the number of threads to use to process Events, when using a {@link StreamingEventProcessor}
         * implementation. Defaults to the configured number of initial segments. If this field is not configured, the
         * thread count defaults to 4 for a {@link PooledStreamingEventProcessor}.
         *
         * @return the number of threads to use to process Events, or {@code null} when unset
         */
        @Override
        @Nullable
        public Integer threadCount() {
            return threadCount == null ? null : Math.max(threadCount, 1);
        }

        /**
         * Sets the number of threads to use to process Events. If this field is not configured, the thread count
         * defaults to 4 for a {@link PooledStreamingEventProcessor}.
         * <p>
         *
         * @param threadCount the number of threads to use to process Events.
         */
        public void setThreadCount(Integer threadCount) {
            this.threadCount = threadCount;
        }

        /**
         * Returns the maximum size of a processing batch. This is the number of events that a processor in "tracking"
         * and "pooled" mode will attempt to read and process within a single Unit of Work / Transaction.
         *
         * @return the maximum size of a processing batch, or {@code null} when unset
         */
        @Override
        @Nullable
        public Integer batchSize() {
            return batchSize == null ? null : Math.max(batchSize, 1);
        }

        /**
         * Sets the maximum size of a processing batch. This is the number of events that a processor in "tracking" and
         * "pooled" mode will attempt to read and process within a single Unit of Work / Transaction. Defaults to 1.
         *
         * @param batchSize the maximum size of a processing batch.
         */
        public void setBatchSize(Integer batchSize) {
            this.batchSize = batchSize;
        }

        /**
         * Sets the name of the TokenStore bean.
         *
         * @param tokenStore the name of the Spring Bean used for this processor; omitting the property, rather than
         *                   binding it to {@code null}, is what leaves the name unset
         */
        public void setTokenStore(String tokenStore) {
            this.tokenStore = Objects.requireNonNull(tokenStore, "TokenStore cannot be null");
        }

        /**
         * Retrieves the name of the TokenStore bean.
         *
         * @return name of the token store Spring Bean, or {@code null} when unset
         */
        @Override
        @Nullable
        public String tokenStore() {
            return tokenStore;
        }

        /**
         * Returns the name of the bean that defines the {@link SequencingPolicy} for this processor.
         *
         * @return the name of the bean that defines the {@link SequencingPolicy} for this processor
         */
        @Override
        @Nullable
        public String sequencingPolicy() {
            return sequencingPolicy;
        }

        /**
         * Sets the name of the bean that defines the {@link SequencingPolicy} for this processor.
         * <p>
         * Only applies to pooled streaming processors. A
         * {@link org.axonframework.messaging.core.annotation.SequencingPolicy} on an event handler method or class, and
         * a policy given when an event handling component was created manually, take precedence over this policy.
         * <p>
         * When no name is specified, no processor-wide policy applies. Each event handling component then keeps its own
         * sequencing, which without a more specific policy is a
         * {@link org.axonframework.messaging.core.sequencing.HierarchicalSequencingPolicy} pairing a
         * {@link SequentialPerAggregatePolicy} with a
         * {@link org.axonframework.messaging.core.sequencing.SequentialPolicy}.
         *
         * @param sequencingPolicy the name of the bean that defines the {@link SequencingPolicy} for this processor
         */
        public void setSequencingPolicy(String sequencingPolicy) {
            this.sequencingPolicy = sequencingPolicy;
        }

        @Override
        public InitialToken initialToken() {
            return initialToken;
        }

        /**
         * Sets the position a {@link PooledStreamingEventProcessor} starts streaming from when it has no token yet.
         * <p>
         * Accepts {@code default}, {@code first} or {@code latest}, ignoring case, or an ISO-8601 instant such as
         * {@code 2026-01-01T00:00:00Z}. Defaults to {@code default}.
         *
         * @param initialToken the position to start streaming from, as described above
         * @throws IllegalArgumentException if the {@code initialToken} is neither of the accepted formats
         * @see InitialToken#parse(String)
         */
        public void setInitialToken(String initialToken) {
            this.initialToken = InitialToken.parse(initialToken);
        }
    }
}
