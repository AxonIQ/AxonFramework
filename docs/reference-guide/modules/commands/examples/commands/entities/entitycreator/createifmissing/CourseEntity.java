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
package commands.entities.entitycreator.createifmissing;

import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.CreateIfMissing;

// tag::create-if-missing[]
@EventSourcedEntity(tagKey = "courseId")
public class CourseEntity {

    private boolean imported;

    @EntityCreator
    protected CourseEntity() {
    }

    @CommandHandler
    @CreateIfMissing // <1>
    public void handle(ImportCourse command, EventAppender appender) {
        if (!imported) { // <2>
            appender.append(new CourseImported(command.courseId(), command.capacity()));
        }
    }

    @EventSourcingHandler
    public void on(CourseImported event) {
        imported = true;
    }
}
// end::create-if-missing[]
