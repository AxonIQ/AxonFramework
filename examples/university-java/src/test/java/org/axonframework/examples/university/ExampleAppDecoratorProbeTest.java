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

package org.axonframework.examples.university;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.examples.university.DecoratorProbeSupport.RecordingSpanFactory;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.tracing.SpanFactory;
import org.junit.jupiter.api.*;

/**
 * Probe for PR 5305 on the configurer-based example: starts the application with its default wiring (Axon Server on
 * localhost:8124, started before the run), prints the decorator chains with tracing off and on, and
 * the span trees of a command flow and an automation flow with tracing on.
 */
class ExampleAppDecoratorProbeTest {

    @Test
    void tracingOff() {
        AxonConfiguration configuration = start(null);
        try {
            DecoratorProbeSupport.printChains("java/tracing-off", configuration);
        } finally {
            configuration.shutdown();
        }
    }

    @Test
    void tracingOn() throws Exception {
        RecordingSpanFactory spanFactory = new RecordingSpanFactory();
        AxonConfiguration configuration = start(spanFactory);
        try {
            DecoratorProbeSupport.printChains("java/tracing-on", configuration);
            DecoratorProbeSupport.runFlows("java/tracing-on",
                                           configuration.getComponent(CommandGateway.class),
                                           configuration.getComponent(EventGateway.class),
                                           spanFactory);
        } finally {
            configuration.shutdown();
        }
    }

    private static AxonConfiguration start(SpanFactory spanFactory) {
        var configurer = new UniversityExampleApplication().configurer(ConfigurationProperties.load(),
                                                                       FacultyModuleConfiguration::configure);
        if (spanFactory != null) {
            configurer.componentRegistry(r -> r.registerComponent(SpanFactory.class, c -> spanFactory));
        }
        return configurer.start();
    }
}
