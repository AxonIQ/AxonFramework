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

package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.eventsourcing.annotation.EventTag
import java.util.UUID

// Event payloads shared by AnnotationBasedKotlinTagResolverTest and the Java fixtures that extend Kotlin classes.

@JvmInline
value class CourseId(val uuid: UUID) {
    override fun toString() = "course_$uuid"
}

@JvmInline
value class Seats(val count: Int) {
    override fun toString() = "seats_$count"
}

@JvmInline
value class Section(val courseId: CourseId) {
    override fun toString() = "section_$courseId"
}

@JvmInline
value class Comment(val text: String?) {
    override fun toString() = "comment_$text"
}

/** The hash in the JVM name of a getter that returns it holds a dash itself: `getLesson--UnUBnA`. */
@JvmInline
value class LessonId(val value: String)

@JvmInline
value class CourseIds(val ids: List<String>) : Iterable<String> {
    override fun iterator(): Iterator<String> = ids.map { "course_$it" }.iterator()
}

@JvmInline
value class Box<T>(val content: T) {
    override fun toString() = "box_$content"
}

@JvmInline
value class LazyId(val raw: Lazy<String>) {
    override fun toString() = "lazy_${raw.value}"
}

/** A full value class, which Kotlin does not inline. */
value class Semester(val year: Int, val term: Int) {
    override fun toString() = "semester_$year-$term"
}

/** A Kotlin class whose tagged property is of a value class type, extended by a Java payload. */
open class KotlinValueClassHolder(@field:EventTag(key = "course") val courseId: CourseId) {
    constructor(courseId: String) : this(CourseId(UUID.fromString(courseId)))
}

/** An interface with a tagged default getter, for which kotlinc adds a bridge to every implementing class. */
interface HasDefaultCourse {
    @get:EventTag
    val defaultCourse: CourseId
        get() = DEFAULT_COURSE

    companion object {
        val DEFAULT_COURSE = CourseId(UUID.fromString("00000000-0000-0000-0000-000000000001"))
    }
}

interface Identified<T> {
    val id: T
}
