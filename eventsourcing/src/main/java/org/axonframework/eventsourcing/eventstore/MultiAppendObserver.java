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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * An {@link AppendObserver} that passes every observation on to multiple other append observers, in the given order.
 * <p>
 * An {@link Exception} thrown by one of the observers is logged and does not keep the others from being invoked. An
 * {@link Error} is not caught.
 * <p>
 * Register it as the {@link AppendObserver} component to use several observers:
 * <pre>{@code
 * registry.registerComponent(AppendObserver.class,
 *                            config -> new MultiAppendObserver(firstObserver, secondObserver));
 * }</pre>
 *
 * @author Alexey Afanasyev
 * @see AppendObservingEventStorageEngine
 * @since 5.5.0
 */
public class MultiAppendObserver implements AppendObserver {

    private static final Logger logger = LoggerFactory.getLogger(MultiAppendObserver.class);

    private final List<? extends AppendObserver> delegates;

    /**
     * Initializes an instance that delegates to the given {@code appendObservers}, in the order provided.
     *
     * @param appendObservers the observers to delegate to
     */
    public MultiAppendObserver(List<? extends AppendObserver> appendObservers) {
        Objects.requireNonNull(appendObservers, "The appendObservers parameter cannot be null.");
        this.delegates = List.copyOf(appendObservers);
    }

    /**
     * Initializes an instance that delegates to the given {@code appendObservers}, in the order provided.
     *
     * @param appendObservers the observers to delegate to
     */
    public MultiAppendObserver(AppendObserver... appendObservers) {
        this(Arrays.asList(appendObservers));
    }

    @Override
    public void observe(AppendObservation observation) {
        for (AppendObserver delegate : delegates) {
            try {
                delegate.observe(observation);
            } catch (Exception observerFailure) {
                logger.warn("AppendObserver [{}] failed.", delegate, observerFailure);
            }
        }
    }
}
