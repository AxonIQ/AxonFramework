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

package org.axonframework.examples.university.faculty.write.create_course

import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.examples.university.shared.ids.CourseId
import org.axonframework.extension.kotlin.eventsourcing.EventSourcedEntityModuleExt.autodetected
import org.axonframework.messaging.commandhandling.annotation.CommandHandler
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule
import org.axonframework.messaging.eventhandling.gateway.EventAppender
import org.axonframework.modelling.annotation.DefaultState
import org.axonframework.modelling.annotation.InjectEntity

class CreateCourseCommandHandler {

    /**
     * With the default state enabled, the injected state is a new `CreateCourseState()` until the course exists,
     * rather than the command failing with an `EntityNotFoundException`. See `EnrollStudentCommandHandler` for the
     * alternative of a nullable state.
     */
    @CommandHandler
    internal fun handle(
        command: CreateCourse,
        @InjectEntity(idProperty = CreateCourse.ID, defaultState = DefaultState.ENABLED) state: CreateCourseState,
        eventAppender: EventAppender
    ) {
        eventAppender.append(state.decide(command))
    }

}

fun EventSourcingConfigurer.registerCreateCourse() = apply {
    registerEntity(
        autodetected<CourseId, CreateCourseState>()
    )
    registerCommandHandlingModule(
        CommandHandlingModule
            .named("CreateCourse")
            .commandHandlers()
            .autodetectedCommandHandlingComponent { CreateCourseCommandHandler() })
}
