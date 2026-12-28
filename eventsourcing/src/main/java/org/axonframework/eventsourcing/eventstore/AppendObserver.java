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

/**
 * Callback receiving the final outcome of every append that passes through an
 * {@link AppendObservingEventStorageEngine}.
 * <p>
 * The observer is invoked as part of the append, on any thread, so implementations should be fast and non-blocking, and
 * must be thread-safe. An {@link Exception} thrown by an observer is logged and does not affect the append. An
 * {@link Error} is not caught, and can make the append look failed although the events are stored.
 * <p>
 * Register an observer as a component, so that {@link AppendObservingEventStorageEngine#decoratorDefinition()} picks it
 * up:
 * <pre>{@code
 * AppendObserver observer = observation -> {
 *     switch (observation.outcome()) {
 *         case AppendObservation.Outcome.Committed committed -> committedAppends.increment();
 *         case AppendObservation.Outcome.Rejected rejected -> rejectedAppends.increment();
 *         case AppendObservation.Outcome.Failed failed -> failedAppends.increment();
 *         case AppendObservation.Outcome.RolledBack rolledBack -> rolledBackAppends.increment();
 *     }
 * };
 * EventSourcingConfigurer.create()
 *                        .componentRegistry(registry -> registry
 *                                .registerComponent(AppendObserver.class, config -> observer)
 *                                .registerDecorator(AppendObservingEventStorageEngine.decoratorDefinition()));
 * }</pre>
 * To use several observers, see {@link MultiAppendObserver}.
 *
 * @author Alexey Afanasyev
 * @see AppendObservingEventStorageEngine
 * @see LoggingAppendObserver
 * @since 5.5.0
 */
@FunctionalInterface
public interface AppendObserver {

    /**
     * Observes the final outcome of a single append. Invoked at most once per append, and not at all if the transaction
     * ends without a commit or rollback.
     *
     * @param observation the outcome of an append, together with the events offered for it
     */
    void observe(AppendObservation observation);
}
