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

package org.axonframework.extension.springboot.autoconfig;

import org.axonframework.messaging.commandhandling.DuplicateCommandHandlerSubscriptionException;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating that an application context does not start when two command handling beans in one package
 * support the same command.
 *
 * @author Mateusz Nowak
 */
class DuplicateCommandHandlerAutoConfigurationTest {

    @Test
    void rejectsABeanForOneSubtypeNextToABeanForTheSealedType() {
        // given
        var runner = new ApplicationContextRunner().withUserConfiguration(Context.class)
                                                   .withPropertyValues("axon.axonserver.enabled=false");

        // when / then
        runner.run(context -> assertThat(context)
                .getFailure()
                .hasStackTraceContaining(DuplicateCommandHandlerSubscriptionException.class.getName())
                .hasStackTraceContaining("DrawCircle"));
    }

    sealed interface ShapeCommand permits DrawCircle, DrawSquare {

    }

    record DrawCircle(int radius) implements ShapeCommand {

    }

    record DrawSquare(int side) implements ShapeCommand {

    }

    static class ShapeHandler {

        @CommandHandler
        void handle(ShapeCommand command) {
        }
    }

    static class CircleHandler {

        @CommandHandler
        void handle(DrawCircle command) {
        }
    }

    @Configuration
    @EnableAutoConfiguration
    static class Context {

        @Bean
        ShapeHandler shapeHandler() {
            return new ShapeHandler();
        }

        @Bean
        CircleHandler circleHandler() {
            return new CircleHandler();
        }
    }
}
