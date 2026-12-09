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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Probe for PR 5305 on the Spring Boot 4 example: starts the application with its default wiring (Axon Server on
 * localhost:8124, started before the run, so Spring's own compose support is off),
 * prints the decorator chains with tracing off and on, and the span trees of a command flow and an automation flow
 * with tracing on.
 * <p>
 * The example's {@code FacultyInitializer} is replaced by a no-op runner: it queries at startup, and
 * axon-server-connector 5.4.1 fails on that query against this branch's messaging module with
 * {@code NoSuchMethodError: AbstractMessageStream$FetchResult.notReady()} on both the base and the PR head.
 */
class ExampleAppDecoratorProbeTest {

    @TestConfiguration
    static class NoFacultyInitializer {

        @Bean(name = "facultyInitializer")
        ApplicationRunner facultyInitializer() {
            return args -> {
            };
        }
    }

    @Nested
    @SpringBootTest(classes = UniversityExampleApplication.class, properties = {
            "spring.docker.compose.enabled=false", "spring.main.web-application-type=none",
            "spring.main.allow-bean-definition-overriding=true"
    })
    @Import(NoFacultyInitializer.class)
    class TracingOff {

        @Autowired
        AxonConfiguration configuration;

        @Test
        void printChains() {
            DecoratorProbeSupport.printChains("boot4/tracing-off", configuration);
        }
    }

    @Nested
    @SpringBootTest(classes = UniversityExampleApplication.class, properties = {
            "spring.docker.compose.enabled=false", "spring.main.web-application-type=none",
            "spring.main.allow-bean-definition-overriding=true"
    })
    @Import({NoFacultyInitializer.class, TracingOn.SpanFactoryConfig.class})
    class TracingOn {

        @Autowired
        AxonConfiguration configuration;

        @Autowired
        RecordingSpanFactory spanFactory;

        @Test
        void printChainsAndSpans() throws Exception {
            DecoratorProbeSupport.printChains("boot4/tracing-on", configuration);
            DecoratorProbeSupport.runFlows("boot4/tracing-on",
                                           configuration.getComponent(CommandGateway.class),
                                           configuration.getComponent(EventGateway.class),
                                           spanFactory);
        }

        @TestConfiguration
        static class SpanFactoryConfig {

            @Bean
            RecordingSpanFactory spanFactory() {
                return new RecordingSpanFactory();
            }
        }
    }
}
