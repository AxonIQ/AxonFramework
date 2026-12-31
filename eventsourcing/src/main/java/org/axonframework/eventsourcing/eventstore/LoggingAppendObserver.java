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

import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * An {@link AppendObserver} that logs every append outcome at {@code DEBUG} level.
 * <p>
 * Register it as the {@link AppendObserver} component to use it:
 * <pre>{@code
 * registry.registerComponent(AppendObserver.class, config -> new LoggingAppendObserver());
 * }</pre>
 * <p>
 * Events are logged by their {@link EventMessage#type() type}, {@link EventMessage#identifier() identifier} and
 * {@link TaggedEventMessage#tags() tags}, without their payload and metadata. Tags, the {@link AppendCondition}, the
 * consistency marker and exceptions are logged as is, so check these for sensitive data before enabling {@code DEBUG}.
 *
 * @author Alexey Afanasyev
 * @since 5.6.0
 */
public final class LoggingAppendObserver implements AppendObserver {

    private static final Logger logger = LoggerFactory.getLogger(LoggingAppendObserver.class);

    @Override
    public void observe(AppendObservation observation) {
        if (!logger.isDebugEnabled()) {
            return;
        }
        AppendCondition condition = observation.condition();
        String events = describe(observation.events());
        switch (observation.outcome()) {
            case AppendObservation.Outcome.Committed committed -> logger.debug(
                    "Append committed: consistency marker [{}], condition [{}], events [{}].",
                    committed.consistencyMarker(), condition, events
            );
            case AppendObservation.Outcome.Rejected rejected -> rejected.exception().conflictingEvent().ifPresentOrElse(
                    conflictingEvent -> logger.debug(
                            "Append rejected: [{}], conflicting event [{}], condition [{}], events [{}].",
                            rejected.exception().getMessage(), describe(conflictingEvent), condition, events
                    ),
                    () -> logger.debug(
                            "Append rejected: [{}], condition [{}], events [{}].",
                            rejected.exception().getMessage(), condition, events
                    )
            );
            case AppendObservation.Outcome.Failed failed -> logger.debug(
                    "Append failed: condition [{}], events [{}].",
                    condition, events, failed.cause()
            );
            case AppendObservation.Outcome.RolledBack ignored -> logger.debug(
                    "Append rolled back: condition [{}], events [{}].",
                    condition, events
            );
        }
    }

    private static String describe(List<TaggedEventMessage<?>> events) {
        return events.stream()
                     .map(tagged -> describe(tagged.event()) + " " + describe(tagged.tags()))
                     .collect(Collectors.joining(", "));
    }

    private static String describe(Set<Tag> tags) {
        return tags.stream()
                   .map(tag -> tag.key() + "=" + tag.value())
                   .sorted()
                   .collect(Collectors.joining(", ", "{", "}"));
    }

    private static String describe(EventMessage event) {
        return event.type() + " (" + event.identifier() + ")";
    }
}
