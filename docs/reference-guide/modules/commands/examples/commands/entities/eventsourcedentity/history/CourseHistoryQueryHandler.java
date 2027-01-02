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

package commands.entities.eventsourcedentity.history;

import commands.entities.eventsourcedentity.autodetected.CourseEntity;
import org.axonframework.eventsourcing.EntityHistory;
import org.axonframework.messaging.core.annotation.InjectComponent;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

// tag::entity-history[]
class CourseHistoryQueryHandler {

    @QueryHandler
    CompletableFuture<@Nullable CourseEntity> handle(FindCourseAt query,
                                                     @InjectComponent EntityHistory history, // <1>
                                                     ProcessingContext context) {
        return history.loadAt(CourseEntity.class, query.courseId(), query.pointInTime(), context); // <2>
    }
}
// end::entity-history[]
