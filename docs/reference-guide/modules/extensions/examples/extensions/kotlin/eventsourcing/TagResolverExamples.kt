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

package extensions.kotlin.eventsourcing

import org.axonframework.eventsourcing.annotation.EventCriteriaBuilder
import org.axonframework.eventsourcing.annotation.EventSourcedEntity
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.extension.kotlin.eventsourcing.AnnotationBasedKotlinTagResolver
import org.axonframework.messaging.eventstreaming.EventCriteria
import org.axonframework.messaging.eventstreaming.Tag
import java.util.UUID

@JvmInline
value class CourseId(val uuid: UUID) {
    override fun toString() = "course-$uuid"
}

data class CourseCreated(@EventTag(key = "course") val courseId: CourseId)

// tag::register-kotlin-tag-resolver[]
val configurer: EventSourcingConfigurer = EventSourcingConfigurer.create()
    .registerTagResolver { AnnotationBasedKotlinTagResolver() }
// end::register-kotlin-tag-resolver[]

// tag::migration-criteria[]
@EventSourcedEntity(tagKey = "course")
class Course {

    companion object {

        // Any, because Kotlin compiles a parameter of type CourseId to UUID, which does not accept a CourseId
        @JvmStatic
        @EventCriteriaBuilder
        fun criteria(id: Any): EventCriteria {
            val courseId = id as CourseId
            return EventCriteria.either(
                EventCriteria.havingTags(Tag.of("course", courseId.toString())),
                EventCriteria.havingTags(Tag.of("course", courseId.uuid.toString())),
            )
        }
    }
}
// end::migration-criteria[]
