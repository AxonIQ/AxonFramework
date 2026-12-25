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

package org.axonframework.extension.kotlin.common

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.axonframework.common.property.PropertyAccessStrategy
import org.axonframework.extension.kotlin.common.fixture.hiddenLesson
import org.axonframework.messaging.core.sequencing.PropertySequencingPolicy
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.reflect.full.IllegalCallableAccessException

class KotlinReflectPropertyAccessStrategyTest {

    @JvmInline
    value class PersonId(val value: Int)

    @JvmInline
    value class CourseId(val value: UUID)

    @JvmInline
    value class Nickname(val value: String?)

    @Test
    fun `access property from data class`() {
        data class Person(val id: Int, val name: String)

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "id")

        assertThat(property?.getValue<Int>(Person(42, "Douglas"))).isEqualTo(42)
    }

    @Test
    fun `access property from data class with value id`() {
        data class Person(val id: PersonId, val name: String)

        val person = Person(PersonId(42), "Douglas")

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "id")

        assertThat(property?.getValue<PersonId>(person)).isEqualTo(PersonId(42))
    }

    @Test
    fun `falls through to another strategy for a non-kotlin class`() {
        // RuntimeException is not a Kotlin class, so this strategy cannot resolve the property.
        // It must yield (return null) so a lower-priority strategy can resolve "message" via getMessage().
        val property = PropertyAccessStrategy.getProperty(RuntimeException::class.java, "message")

        assertThat(property?.getValue<String>(RuntimeException("boom"))).isEqualTo("boom")
    }

    @Test
    fun `returns null when the kotlin class has no such property`() {
        data class Person(val id: Int, val name: String)

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "nonExisting")

        assertThat(property).isNull()
    }

    @Test
    fun `property sequencing policy can be created for a java payload`() {
        // given
        // RuntimeException is a Java class, as an event or command defined in a Java module would be
        val payloadType = RuntimeException::class.java

        // when / then
        assertThatCode { PropertySequencingPolicy<RuntimeException, String>(payloadType, "message") }
            .doesNotThrowAnyException()
    }

    @Test
    fun `returns null when the kotlin property holds null`() {
        // given
        data class Enrollment(val studentName: String?)

        // when
        val property = PropertyAccessStrategy.getProperty(Enrollment::class.java, "studentName")

        // then
        assertThat(property?.getValue<String>(Enrollment(null))).isNull()
    }

    @Test
    fun `returns null when a nullable value class property holds null`() {
        // given
        data class Enrollment(val courseId: CourseId?)

        // when
        val property = PropertyAccessStrategy.getProperty(Enrollment::class.java, "courseId")

        // then
        // read as Any, as Java callers such as PropertyBasedEntityIdResolver do: a CourseId wrapping null would
        // otherwise be unboxed back to null by the Kotlin call site
        assertThat(property?.getValue<Any>(Enrollment(null))).isNull()
    }

    @Test
    fun `returns null when a nullable value class property without backing field returns null`() {
        // given
        val enrollment = DraftEnrollment()

        // when
        val property = PropertyAccessStrategy.getProperty(DraftEnrollment::class.java, "courseId")

        // then
        assertThat(property?.getValue<Any>(enrollment)).isNull()
    }

    @Test
    fun `returns the value class when a nullable value class property holds a value`() {
        // given
        data class Enrollment(val courseId: CourseId?)
        val courseId = CourseId(UUID.randomUUID())

        // when
        val property = PropertyAccessStrategy.getProperty(Enrollment::class.java, "courseId")

        // then
        assertThat(property?.getValue<Any>(Enrollment(courseId))).isEqualTo(courseId)
    }

    @Test
    fun `reads a nullable value class property through its getter only once`() {
        // given
        class CountingEnrollment(private val courseId: CourseId) {
            var reads = 0
            val currentCourse: CourseId?
                get() {
                    reads++
                    return courseId
                }
        }
        val courseId = CourseId(UUID.randomUUID())
        val enrollment = CountingEnrollment(courseId)
        val property = PropertyAccessStrategy.getProperty(CountingEnrollment::class.java, "currentCourse")

        // when
        val value = property?.getValue<Any>(enrollment)

        // then
        // the value and its nullness come from one read, so a getter returning different results cannot mix them
        assertThat(value).isEqualTo(courseId)
        assertThat(enrollment.reads).isEqualTo(1)
    }

    object SharedEnrollment {
        @JvmStatic
        val courseId: CourseId? = CourseId(UUID.fromString("00000000-0000-0000-0000-000000000042"))
    }

    object EmptyEnrollment {
        @JvmStatic
        val courseId: CourseId? = null
    }

    @Test
    fun `reads a nullable value class property of an object through its static getter`() {
        // given
        val shared = PropertyAccessStrategy.getProperty(SharedEnrollment::class.java, "courseId")
        val empty = PropertyAccessStrategy.getProperty(EmptyEnrollment::class.java, "courseId")

        // when
        val sharedValue = shared?.getValue<Any>(SharedEnrollment)
        val emptyValue = empty?.getValue<Any>(EmptyEnrollment)

        // then
        assertThat(sharedValue).isEqualTo(CourseId(UUID.fromString("00000000-0000-0000-0000-000000000042")))
        assertThat(emptyValue).isNull()
    }

    @Test
    fun `returns the value class when it wraps null in a nullable property`() {
        // given
        data class Student(val nickname: Nickname?)

        // when
        val property = PropertyAccessStrategy.getProperty(Student::class.java, "nickname")

        // then
        // a value class over a nullable type is stored boxed, so Nickname(null) is a value, not a null property
        assertThat(property?.getValue<Any>(Student(Nickname(null)))).isEqualTo(Nickname(null))
    }

    @Test
    fun `fails as kotlin-reflect does for a nullable value class property of an inaccessible class`() {
        // given
        val hidden = hiddenLesson()

        // when
        val property = PropertyAccessStrategy.getProperty(hidden.javaClass, "lessonId")

        // then
        assertThatThrownBy { property?.getValue<Any>(hidden) }
            .isInstanceOf(IllegalCallableAccessException::class.java)
    }

    interface Enrolled {
        val courseId: CourseId?
            get() = null
    }

    class DraftEnrollment : Enrolled
}
