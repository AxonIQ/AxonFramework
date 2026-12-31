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

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.test.appender.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating the {@link MultiAppendObserver}.
 *
 * @author Alexey Afanasyev
 */
class MultiAppendObserverTest {

    private static final AppendObservation OBSERVATION = new AppendObservation(
            AppendCondition.none(), List.of(), null, new AppendObservation.Outcome.RolledBack()
    );

    private final List<String> invoked = new ArrayList<>();
    private final AppendObserver first = observation -> invoked.add("first");
    private final AppendObserver second = observation -> invoked.add("second");

    private ListAppender observerLog;

    @BeforeEach
    void attachAppender() {
        observerLog = new ListAppender("MultiAppendObserverLog");
        observerLog.start();
        ((Logger) LogManager.getLogger(MultiAppendObserver.class)).addAppender(observerLog);
    }

    @AfterEach
    void detachAppender() {
        ((Logger) LogManager.getLogger(MultiAppendObserver.class)).removeAppender(observerLog);
        observerLog.stop();
    }

    @Test
    void observePassesTheObservationOnToEveryObserver() {
        // given
        List<AppendObservation> observations = new ArrayList<>();
        MultiAppendObserver testSubject = new MultiAppendObserver(List.of(observations::add, observations::add));

        // when
        testSubject.observe(OBSERVATION);

        // then
        assertThat(observations).containsExactly(OBSERVATION, OBSERVATION);
    }

    @Test
    void observeInvokesTheObserversInTheGivenOrder() {
        // given
        MultiAppendObserver testSubject = new MultiAppendObserver(second, first);

        // when
        testSubject.observe(OBSERVATION);

        // then
        assertThat(invoked).containsExactly("second", "first");
    }

    @Test
    void observeLogsTheFailureOfAnObserverAndInvokesTheOthers() {
        // given
        IllegalStateException failure = new IllegalStateException("observer failed");
        AppendObserver failing = observation -> {
            throw failure;
        };
        MultiAppendObserver testSubject = new MultiAppendObserver(List.of(first, failing, second));

        // when
        testSubject.observe(OBSERVATION);

        // then
        assertThat(invoked).containsExactly("first", "second");
        assertThat(observerLog.getEvents()).extracting(LogEvent::getLevel).containsExactly(Level.WARN);
        assertThat(observerLog.getEvents().getFirst().getThrown()).isSameAs(failure);
    }
}
