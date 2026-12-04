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

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.messaging.core.MessageType
import org.axonframework.messaging.eventhandling.GenericEventMessage
import org.axonframework.messaging.eventstreaming.Tag
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Validates that the [AnnotationBasedTagResolver] tags an event with the `toString()` of a Kotlin value class, rather
 * than with the underlying value held by the property's backing field, when the Kotlin extension is on the classpath.
 * It also pins how other Kotlin properties are read in that case: through the property itself.
 */
internal class EventTagValueClassTest {

    @JvmInline
    value class CourseId(val value: UUID) {
        override fun toString(): String = "course_$value"
    }

    data class CourseCreated(@EventTag val courseId: CourseId, @EventTag val name: String)

    data class CourseRenamed(@EventTag(key = "course") private val courseId: CourseId)

    data class CourseArchived(@EventTag val courseId: CourseId?)

    @JvmInline
    value class SectionId(val courseId: CourseId)

    data class SectionClosed(@EventTag val sectionId: SectionId?)

    data class CoursesMerged(@EventTag val courseIds: List<CourseId>)

    @JvmInline
    value class StudentId private constructor(val value: UUID) {
        override fun toString(): String = "student_$value"

        companion object {
            fun of(value: UUID) = StudentId(value)
        }
    }

    @JvmInline
    value class EnrollmentId private constructor(val studentId: StudentId) {
        override fun toString(): String = "enrollment_$studentId"

        companion object {
            fun of(studentId: StudentId) = EnrollmentId(studentId)
        }
    }

    data class StudentEnrolled(@EventTag val studentId: StudentId?, @EventTag val enrollmentId: EnrollmentId?)

    open class CourseEvent(@EventTag private val courseId: CourseId)

    class CourseOpened(courseId: CourseId) : CourseEvent(courseId)

    class CourseLabelled(@EventTag private val label: String) {
        @Suppress("unused")
        fun getLabel(): String = "getterValue"
    }

    class CourseDrafted {
        @EventTag
        lateinit var name: String
    }

    class CoursePlanned {
        @EventTag
        private lateinit var name: String
    }

    open class LessonEvent(@EventTag private val id: String)

    class LessonScheduled(@Suppress("unused") val id: String) : LessonEvent("baseValue")

    class LessonBooked(value: String?) {
        @JvmInline
        private value class LessonId(val value: String) {
            override fun toString(): String = "lesson_$value"
        }

        @EventTag
        private val lessonId: LessonId = LessonId(value ?: "absent")

        @EventTag
        private val optionalLessonId: LessonId? = value?.let { LessonId(it) }
    }

    class RoomBooked(value: String) {
        @EventTag
        private val roomId: RoomId = RoomId(value)
    }

    private data class SecretCourseCreated(@EventTag val courseId: CourseId)

    @JvmInline
    value class SeatId(val value: String?) {
        override fun toString(): String = value ?: "unassigned"
    }

    data class SeatReserved(@EventTag val seatId: SeatId)

    private val tagResolver = AnnotationBasedTagResolver()
    private val uuid = UUID.randomUUID()

    @Test
    fun `value class property is tagged with the toString of the value class`() {
        val tags = tagResolver.resolve(eventOf(CourseCreated(CourseId(uuid), "Kotlin")))

        assertThat(tags).containsExactlyInAnyOrder(Tag("courseId", "course_$uuid"), Tag("name", "Kotlin"))
    }

    @Test
    fun `private value class property is tagged with the toString of the value class`() {
        val tags = tagResolver.resolve(eventOf(CourseRenamed(CourseId(uuid))))

        assertThat(tags).containsExactly(Tag("course", "course_$uuid"))
    }

    @Test
    fun `nullable value class properties with private constructors are tagged with their toString`() {
        // a regression guard: boxing must not depend on the visibility of the primary constructor
        val studentId = StudentId.of(uuid)

        val tags = tagResolver.resolve(eventOf(StudentEnrolled(studentId, EnrollmentId.of(studentId))))

        assertThat(tags).containsExactlyInAnyOrder(
            Tag("studentId", "student_$uuid"),
            Tag("enrollmentId", "enrollment_student_$uuid"),
        )
    }

    @Test
    fun `null value class properties with private constructors are not tagged`() {
        // a regression guard: boxing must not depend on the visibility of the primary constructor
        val tags = tagResolver.resolve(eventOf(StudentEnrolled(null, null)))

        assertThat(tags).isEmpty()
    }

    @Test
    fun `properties typed as private value class are tagged with its toString`() {
        val tags = tagResolver.resolve(eventOf(LessonBooked("x")))

        assertThat(tags).containsExactlyInAnyOrder(Tag("lessonId", "lesson_x"), Tag("optionalLessonId", "lesson_x"))
    }

    @Test
    fun `null property typed as private value class is not tagged`() {
        val tags = tagResolver.resolve(eventOf(LessonBooked(null)))

        assertThat(tags).containsExactly(Tag("lessonId", "lesson_absent"))
    }

    @Test
    fun `property typed as file-private value class is tagged with its toString`() {
        val tags = tagResolver.resolve(eventOf(RoomBooked("x")))

        assertThat(tags).containsExactly(Tag("roomId", "room_x"))
    }

    @Test
    fun `value class property of private class is tagged with the toString of the value class`() {
        val tags = tagResolver.resolve(eventOf(SecretCourseCreated(CourseId(uuid))))

        assertThat(tags).containsExactly(Tag("courseId", "course_$uuid"))
    }

    @Test
    fun `value class over nullable type wrapping null is tagged with its toString`() {
        val tags = tagResolver.resolve(eventOf(SeatReserved(SeatId(null))))

        assertThat(tags).containsExactly(Tag("seatId", "unassigned"))
    }

    @Test
    fun `inherited private value class property is tagged with the toString of the value class`() {
        val tags = tagResolver.resolve(eventOf(CourseOpened(CourseId(uuid))))

        assertThat(tags).containsExactly(Tag("courseId", "course_$uuid"))
    }

    @Test
    fun `nullable value class property is tagged with the toString of the value class`() {
        val tags = tagResolver.resolve(eventOf(CourseArchived(CourseId(uuid))))

        assertThat(tags).containsExactly(Tag("courseId", "course_$uuid"))
    }

    @Test
    fun `null value class property is not tagged`() {
        val tags = tagResolver.resolve(eventOf(CourseArchived(null)))

        assertThat(tags).isEmpty()
    }

    @Test
    fun `null nested value class property is not tagged`() {
        val tags = tagResolver.resolve(eventOf(SectionClosed(null)))

        assertThat(tags).isEmpty()
    }

    @Test
    fun `nested value class property is tagged with the toString of the outer value class`() {
        val sectionId = SectionId(CourseId(uuid))

        val tags = tagResolver.resolve(eventOf(SectionClosed(sectionId)))

        assertThat(tags).containsExactly(Tag("sectionId", sectionId.toString()))
    }

    @Test
    fun `every value class in a collection property is tagged with its toString, as before`() {
        // a collection holds boxed value classes, so this already worked before reading through the property; this
        // guards that behaviour rather than covering the fix
        val otherUuid = UUID.randomUUID()

        val tags = tagResolver.resolve(eventOf(CoursesMerged(listOf(CourseId(uuid), CourseId(otherUuid)))))

        assertThat(tags).containsExactlyInAnyOrder(
            Tag("courseIds", "course_$uuid"),
            Tag("courseIds", "course_$otherUuid"),
        )
    }

    @Test
    fun `private property is read through the property rather than a public getter function`() {
        // the Kotlin strategy has priority over the JavaBean getter strategy
        val tags = tagResolver.resolve(eventOf(CourseLabelled("propertyValue")))

        assertThat(tags).containsExactly(Tag("label", "propertyValue"))
    }

    @Test
    fun `unset private lateinit property results in no tag`() {
        // a private property has no getter that checks initialization, so its backing field is read
        val tags = tagResolver.resolve(eventOf(CoursePlanned()))

        assertThat(tags).isEmpty()
    }

    @Test
    fun `private property of superclass is not read through same-named property of subclass`() {
        val tags = tagResolver.resolve(eventOf(LessonScheduled("subValue")))

        assertThat(tags).containsExactly(Tag("id", "baseValue"))
    }

    @Test
    fun `unset public lateinit property fails tag resolution`() {
        assertThatThrownBy { tagResolver.resolve(eventOf(CourseDrafted())) }
            .isInstanceOf(AnnotationBasedTagResolver.TagResolutionException::class.java)
    }

    private fun eventOf(payload: Any) = GenericEventMessage(MessageType("event"), payload)
}

@JvmInline
private value class RoomId(val value: String) {
    override fun toString(): String = "room_$value"
}
