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

package org.axonframework.messaging.core.configuration;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.junit.jupiter.api.*;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probe for PR 5305: a user {@link CommandGateway} decorator registered at {@code Integer.MIN_VALUE + 120} (between
 * the old and the new order of the converting gateway decorator) and what it gets as its delegate.
 */
class CommandGatewayDecoratorOrderProbeTest {

    @Test
    void userGatewayDecoratorBetweenOldAndNewConvertingOrder() {
        // given
        AtomicReference<String> seenDelegate = new AtomicReference<>();
        AxonConfiguration configuration =
                MessagingConfigurer.create()
                                   .componentRegistry(r -> r.registerDecorator(
                                           CommandGateway.class,
                                           Integer.MIN_VALUE + 120,
                                           (config, name, delegate) -> {
                                               seenDelegate.set(delegate.getClass().getSimpleName());
                                               return delegate;
                                           }))
                                   .build();

        // when
        String outermost = configuration.getComponent(CommandGateway.class).getClass().getSimpleName();

        // then
        System.out.println("PROBE user decorator delegate = " + seenDelegate.get());
        System.out.println("PROBE outermost CommandGateway = " + outermost);
        configuration.shutdown();
        assertThat(seenDelegate.get()).isEqualTo("ConvertingCommandGateway");
    }
}
