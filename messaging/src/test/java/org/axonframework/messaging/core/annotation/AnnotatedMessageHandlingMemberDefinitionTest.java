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

package org.axonframework.messaging.core.annotation;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.test.appender.ListAppender;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.junit.jupiter.api.*;

import java.lang.reflect.Method;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating {@link AnnotatedMessageHandlingMemberDefinition#createHandler}, which can return a single
 * member only.
 *
 * @author Mateusz Nowak
 */
class AnnotatedMessageHandlingMemberDefinitionTest {

    private final AnnotatedMessageHandlingMemberDefinition testSubject =
            new AnnotatedMessageHandlingMemberDefinition();

    private ListAppender appender;
    private Logger logger;
    private boolean previousAdditive;

    @BeforeEach
    void attachAppender() {
        appender = new ListAppender("CreateHandlerTestAppender");
        appender.start();
        logger = (Logger) LogManager.getLogger(AnnotatedMessageHandlingMemberDefinition.class);
        previousAdditive = logger.isAdditive();
        logger.setAdditive(false);
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.removeAppender(appender);
        logger.setAdditive(previousAdditive);
        appender.stop();
    }

    @Test
    void createHandlerReturnsTheFirstOfSeveralMembersAndWarns() throws NoSuchMethodException {
        // given
        Method method = Handlers.class.getDeclaredMethod("repeated", String.class);

        // when
        Optional<MessageHandlingMember<Handlers>> result = createHandler(method);

        // then
        assertThat(result.flatMap(member -> member.<String>attribute(HandlerAttributes.EVENT_NAMESPACE)))
                .contains("first");
        assertThat(appender.getEvents()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getMessage().getFormattedMessage())
                    .contains(method.toGenericString(), "2 members", "createHandlers(...)");
        });
    }

    @Test
    void createHandlerReturnsTheOnlyMemberWithoutAWarning() throws NoSuchMethodException {
        // given
        Method method = Handlers.class.getDeclaredMethod("single", String.class);

        // when
        Optional<MessageHandlingMember<Handlers>> result = createHandler(method);

        // then
        assertThat(result).map(MessageHandlingMember::payloadType).contains(String.class);
        assertThat(appender.getEvents()).isEmpty();
    }

    private Optional<MessageHandlingMember<Handlers>> createHandler(Method method) {
        return testSubject.createHandler(Handlers.class,
                                         method,
                                         ClasspathParameterResolverFactory.forClass(Handlers.class),
                                         result -> MessageStream.empty());
    }

    @SuppressWarnings("unused")
    private static class Handlers {

        @EventHandler
        void single(String event) {
            // Unimportant
        }

        @EventHandler(namespace = "first")
        @EventHandler(namespace = "second")
        void repeated(String event) {
            // Unimportant
        }
    }
}
