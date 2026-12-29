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
import org.axonframework.common.configuration.Configuration
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.eventsourcing.eventstore.EventStore
import org.axonframework.eventsourcing.eventstore.SourcingCondition
import org.axonframework.eventsourcing.eventstore.TagResolver
import org.axonframework.extension.kotlin.eventsourcing.fixture.JavaChildOfKotlinValueClassHolder
import org.axonframework.extension.kotlin.eventsourcing.fixture.PrivateValueClassHolder
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils.aUnitOfWork
import org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage
import org.axonframework.messaging.eventstreaming.EventCriteria
import org.axonframework.messaging.eventstreaming.Tag
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.argumentSet
import org.junit.jupiter.params.provider.MethodSource
import java.util.Optional
import java.util.UUID
import java.util.stream.Stream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Test class validating the [AnnotationBasedKotlinTagResolver].
 */
internal class AnnotationBasedKotlinTagResolverTest {

    private val testSubject = AnnotationBasedKotlinTagResolver()
    private val defaultResolver = AnnotationBasedTagResolver()

    @Nested
    inner class Registration {

        @Test
        fun `events are sourced by the text of their value class identifier when registered through the configurer`() {
            // given
            val configuration = EventSourcingConfigurer.create()
                .registerTagResolver { AnnotationBasedKotlinTagResolver() }
                .build()
            val event = asEventMessage(CourseCreated(courseId()))

            // when
            configuration.getComponent(EventStore::class.java).publish(null, event).join()

            // then
            assertThat(sourcedEventIdentifiers(configuration, Tag.of("course", courseId().toString())))
                .containsExactly(event.identifier())
            assertThat(sourcedEventIdentifiers(configuration, Tag.of("course", courseId().uuid.toString()))).isEmpty()
        }

        @Test
        fun `the default configuration keeps the AnnotationBasedTagResolver, whose tags carry the underlying value`() {
            // given
            val configuration = EventSourcingConfigurer.create().build()
            val event = asEventMessage(CourseCreated(courseId()))

            // when
            configuration.getComponent(EventStore::class.java).publish(null, event).join()

            // then
            assertThat(configuration.getComponent(TagResolver::class.java))
                .isExactlyInstanceOf(AnnotationBasedTagResolver::class.java)
            assertThat(sourcedEventIdentifiers(configuration, Tag.of("course", courseId().toString()))).isEmpty()
            assertThat(sourcedEventIdentifiers(configuration, Tag.of("course", courseId().uuid.toString())))
                .containsExactly(event.identifier())
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    inner class SameAsAnnotationBasedTagResolver {

        @ParameterizedTest
        @MethodSource
        fun `members that hold no underlying value are tagged as by the AnnotationBasedTagResolver`(
            payload: Any,
            expected: Set<Tag>,
        ) {
            // when
            val resolved = resolveWithBoth(payload)

            // then
            assertThat(resolved.tags).isEqualTo(resolved.defaultTags)
            assertThat(resolved.tags).containsExactlyInAnyOrderElementsOf(expected)
        }

        @Test
        fun `the delegate of a delegated property is tagged without initializing it`() {
            // given
            class Payload {
                var initializations = 0

                @delegate:EventTag
                val lazyCourse: CourseId by lazy { courseId().also { initializations++ } }

                @delegate:EventTag
                val lazyId: LazyId by lazy { LazyId(lazy { "l" }).also { initializations++ } }
            }

            val payload = Payload()

            // when
            val resolved = resolveWithBoth(payload)

            // then
            assertThat(resolved.tags).isEqualTo(resolved.defaultTags)
            assertThat(resolved.tags.map { it.key() })
                .containsExactlyInAnyOrder($$"lazyCourse$delegate", $$"lazyId$delegate")
            assertThat(payload.initializations).isZero()
        }

        fun `members that hold no underlying value are tagged as by the AnnotationBasedTagResolver`():
                Stream<Arguments> {
            data class HeldAsObjects(
                @field:EventTag(key = "course") val ids: List<CourseId> = listOf(courseId()),
                @field:EventTag val byName: Map<String, CourseId> = mapOf("main" to courseId()),
                @field:EventTag val seats: Seats? = Seats(4),
                @field:EventTag val generic: Any = courseId(),
            )

            class FullValueClass(@field:EventTag(key = "field") @get:EventTag val semester: Semester)

            data class Nulls(
                @field:EventTag val seats: Seats? = null,
                @field:EventTag val courseId: CourseId? = null,
                @field:EventTag val comment: Comment = Comment(null),
            )

            val course = courseId().toString()
            return Stream.of(
                case(
                    "value classes the JVM already holds as objects",
                    HeldAsObjects(),
                    Tag.of("course", course),
                    Tag.of("main", course),
                    Tag.of("seats", "seats_4"),
                    Tag.of("generic", course),
                ),
                case(
                    "a value class without @JvmInline",
                    FullValueClass(Semester(2026, 1)),
                    Tag.of("field", "semester_2026-1"),
                    Tag.of("semester", "semester_2026-1"),
                ),
                case("null values, also of a value class that wraps null", Nulls()),
                case(
                    "a function that shares its JVM name and parameters with a value class getter",
                    SharedJvmName(),
                    Tag.of("count", "7"),
                ),
                case(
                    "static getters of an object",
                    StaticGetter,
                    Tag.of("code", "c"),
                    Tag.of("semester", "semester_2026-2"),
                ),
                case(
                    "a getter of another type whose name ends like a mangled one",
                    LooksMangledGetter("s"),
                    Tag.of("course-section", "s"),
                ),
            )
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    inner class ValueClasses {

        @ParameterizedTest
        @MethodSource
        fun `a value class getter tagged without a key gets the key of the same getter of another type`(
            payload: Any,
            sameGetterOfAnotherType: Any,
        ) {
            // when
            val keys = resolve(payload).map { it.key() }
            val expectedKeys = defaultResolver.resolve(asEventMessage(sameGetterOfAnotherType)).map { it.key() }

            // then
            assertThat(keys).isNotEmpty.containsExactlyInAnyOrderElementsOf(expectedKeys)
        }

        fun `a value class getter tagged without a key gets the key of the same getter of another type`():
                Stream<Arguments> = Stream.of(
            argumentSet("an acronym", AcronymGetter(courseId()), AcronymStringGetter("u")),
            argumentSet("a name with a dash", DashedGetter(courseId()), DashedStringGetter("d")),
            argumentSet("an internal property", InternalGetter(courseId()), InternalStringGetter("i")),
            argumentSet("a hash with a dash", DashedHashGetter(LessonId("l")), DashedHashStringGetter("l")),
            argumentSet("a hash of another length", OtherHashGetter(courseId()), OtherHashStringGetter("o")),
            argumentSet("a name that ends like the hash", RepeatedGetter(courseId()), RepeatedStringGetter("r")),
            argumentSet("a JVM name that is not mangled", NamedGetter(courseId()), NamedStringGetter("n")),
        )

        @Test
        fun `a value class getter tagged on an interface and on its override is read once per event`() {
            // given
            val payload = CountedCourseEnrolled(courseId())

            // when
            testSubject.resolve(asEventMessage(payload))
            val tags = testSubject.resolve(asEventMessage(payload))

            // then
            assertThat(tags).containsExactly(Tag.of("courseId", courseId().toString()))
            assertThat(payload.reads).isEqualTo(2)
        }

        @ParameterizedTest
        @MethodSource
        fun `value class properties and functions are tagged with the text of the value class`(
            payload: Any,
            expected: Set<Tag>,
        ) {
            // when
            val resolved = resolveWithBoth(payload)

            // then
            assertThat(resolved.tags).containsExactlyInAnyOrderElementsOf(expected)
            assertThat(resolved.defaultTags).isNotEqualTo(resolved.tags)
        }

        fun `value class properties and functions are tagged with the text of the value class`(): Stream<Arguments> {
            data class NullableCourse(@field:EventTag(key = "course") val courseId: CourseId?)

            data class Wrappers(
                @field:EventTag val seats: Seats = Seats(3),
                @field:EventTag val section: Section = Section(courseId()),
                @field:EventTag val box: Box<String> = Box("b"),
                @field:EventTag val nestedBox: Box<Box<String>> = Box(Box("n")),
            )

            data class StandardLibrary(
                @field:EventTag val count: UInt = UInt.MAX_VALUE,
                @field:EventTag val timeout: Duration = 5.seconds,
            )

            class LocalGetter(@get:EventTag val localCourse: CourseId)

            data class Overriding(@get:EventTag override val id: CourseId) : Identified<CourseId>

            data class Bounded<T : CourseId>(@field:EventTag(key = "course") val courseId: T)

            data class IterableValueClass(@field:EventTag(key = "course") val courses: CourseIds)

            data class WrappedCollections(
                @field:EventTag val labels: Box<Map<String, String>> = Box(mapOf("region" to "eu")),
                @field:EventTag(key = "item") val items: Box<List<String>> = Box(listOf("a", "b")),
                @field:EventTag val coupon: Box<Optional<String>> = Box(Optional.of("c")),
            )

            val course = courseId().toString()
            return Stream.of(
                case("a value class property", CourseCreated(courseId()), Tag.of("course", course)),
                case("a nullable value class property", NullableCourse(courseId()), Tag.of("course", course)),
                case(
                    "value classes over a primitive, over another value class and with a type parameter, also nested",
                    Wrappers(),
                    Tag.of("seats", "seats_3"),
                    Tag.of("section", "section_$course"),
                    Tag.of("box", "box_b"),
                    Tag.of("nestedBox", "box_box_n"),
                ),
                case("a private value class", PrivateValueClassHolder("c"), Tag.of("code", "code_c")),
                case(
                    "value classes of the Kotlin standard library",
                    StandardLibrary(),
                    Tag.of("count", "4294967295"),
                    Tag.of("timeout", "5s"),
                ),
                case(
                    "every placement of the annotation",
                    AllPlacements(courseId(), courseId(), courseId(), courseId()),
                    Tag.of("constructor", course),
                    Tag.of("getter", course),
                    Tag.of("onGetterWithoutKey", course),
                    Tag.of("privateCourse", course),
                ),
                case(
                    "functions returning a value class, keyed as if their name were not mangled",
                    TaggedFunctions(courseId()),
                    Tag.of("course", course),
                    Tag.of("mainCourse", course),
                ),
                case(
                    "a getter of a local class, whose name the compiler does not mangle",
                    LocalGetter(courseId()),
                    Tag.of("localCourse", course),
                ),
                case(
                    "a value class getter implemented in an interface",
                    ImplementsDefaultCourse(),
                    Tag.of("defaultCourse", HasDefaultCourse.DEFAULT_COURSE.toString()),
                ),
                case("an abstract property of a base class", CourseOpened(courseId()), Tag.of("courseId", course)),
                case(
                    "an abstract property of an event interface",
                    CourseEnrolled(courseId()),
                    Tag.of("courseId", course),
                ),
                case(
                    "nullable value class getters",
                    NullableGetters(Seats(3), Comment("c")),
                    Tag.of("seats", "seats_3"),
                    Tag.of("comment", "comment_c"),
                ),
                case(
                    "a getter that is also exposed with the value class as its type",
                    ExposedGetter(courseId()),
                    Tag.of("courseId", course),
                ),
                case("a value class overriding a generic property", Overriding(courseId()), Tag.of("id", course)),
                case("a type parameter bounded by a value class", Bounded(courseId()), Tag.of("course", course)),
                case(
                    "a value class implementing Iterable, expanded by its items",
                    IterableValueClass(CourseIds(listOf("a", "b"))),
                    Tag.of("course", "course_a"),
                    Tag.of("course", "course_b"),
                ),
                case(
                    "value classes wrapping a Map, a List and an Optional, tagged as one value instead of expanded",
                    WrappedCollections(),
                    Tag.of("labels", "box_{region=eu}"),
                    Tag.of("item", "box_[a, b]"),
                    Tag.of("coupon", "box_Optional[c]"),
                ),
                case("a property of a value class payload", EnrollmentKey(courseId()), Tag.of("course", course)),
                case(
                    "properties of a companion object",
                    CompanionCourse(),
                    Tag.of("course", CompanionCourse.sharedCourse.toString()),
                    Tag.of("staticCourse", CompanionCourse.sharedCourse.toString()),
                ),
                case(
                    "a Java payload extending a Kotlin class with a value class property",
                    JavaChildOfKotlinValueClassHolder(courseId().uuid.toString()),
                    Tag.of("course", course),
                    Tag.of("studentId", "student-1"),
                ),
            )
        }
    }

    private fun resolve(payload: Any): Set<Tag> = testSubject.resolve(asEventMessage(payload))

    private fun resolveWithBoth(payload: Any): Resolved {
        val event = asEventMessage(payload)
        return Resolved(testSubject.resolve(event), defaultResolver.resolve(event))
    }

    private fun sourcedEventIdentifiers(configuration: Configuration, tag: Tag): List<String> {
        val eventStore = configuration.getComponent(EventStore::class.java)
        return aUnitOfWork().executeWithResult<List<String>> { context ->
            eventStore.transaction(context)
                .source(SourcingCondition.conditionFor(EventCriteria.havingTags(tag)))
                .reduce(emptyList<String>()) { identifiers, entry ->
                    identifiers.orEmpty() + entry.message().identifier()
                }
                .thenApply { it.orEmpty() }
        }.join()
    }

    /** The tags of the same event from the resolver under test and from the [AnnotationBasedTagResolver]. */
    class Resolved(val tags: Set<Tag>, val defaultTags: Set<Tag>)

    data class CourseCreated(@field:EventTag(key = "course") val courseId: CourseId)

    // The classes below are not local classes: the compiler mangles the getter name of a value class property of a
    // class like these, but not of a local class.

    class AllPlacements(
        @EventTag(key = "constructor") val onConstructorProperty: CourseId,
        @get:EventTag(key = "getter") val onGetter: CourseId,
        @get:EventTag val onGetterWithoutKey: CourseId,
        @field:EventTag private val privateCourse: CourseId,
    )

    @OptIn(ExperimentalStdlibApi::class)
    class ExposedGetter(@get:EventTag @get:JvmExposeBoxed val courseId: CourseId)

    class AcronymGetter(@get:EventTag val URL: CourseId)

    class AcronymStringGetter(@get:EventTag val URL: String)

    class DashedGetter(@get:EventTag val `course-id`: CourseId)

    class DashedStringGetter(@get:EventTag val `course-id`: String)

    class DashedHashGetter(@get:EventTag val lesson: LessonId)

    class DashedHashStringGetter(@get:EventTag val lesson: String)

    /** The JVM name stands in for a compiler whose hash is not seven characters long. */
    class OtherHashGetter(@get:EventTag @get:JvmName("getOtherCourse-0123456789") val otherCourse: CourseId)

    class OtherHashStringGetter(@get:EventTag val otherCourse: String)

    class RepeatedGetter(@get:EventTag @get:JvmName("getCourse-0123456-0123456") val `course-0123456`: CourseId)

    class RepeatedStringGetter(@get:EventTag val `course-0123456`: String)

    class NamedGetter(@get:EventTag @get:JvmName("main-course-id") val course: CourseId)

    class NamedStringGetter(@get:EventTag @get:JvmName("main-course-id") val course: String)

    object StaticGetter {
        @get:JvmStatic
        @get:EventTag
        val code: String
            get() = "c"

        @get:JvmStatic
        @get:EventTag
        val semester: Semester
            get() = Semester(2026, 2)
    }

    class LooksMangledGetter(@get:EventTag val `course-section`: String)

    class InternalGetter(@get:EventTag internal val internalCourse: CourseId)

    class InternalStringGetter(@get:EventTag internal val internalCourse: String)

    class TaggedFunctions(private val courseId: CourseId) {
        @EventTag(key = "course")
        fun course(): CourseId = courseId

        @EventTag
        fun getMainCourse(): CourseId = courseId
    }

    class NullableGetters(@get:EventTag val seats: Seats?, @get:EventTag val comment: Comment?)

    class ImplementsDefaultCourse : HasDefaultCourse

    /** An event interface whose tagged abstract property its implementations override. */
    interface CourseEvent {
        @get:EventTag
        val courseId: CourseId
    }

    class CourseEnrolled(override val courseId: CourseId) : CourseEvent

    /** Counts the reads of its tagged override of a tagged interface property. */
    class CountedCourseEnrolled(private val id: CourseId) : CourseEvent {
        var reads = 0

        @get:EventTag
        override val courseId: CourseId
            get() = id.also { reads++ }
    }

    /** A base class whose tagged abstract property its subclasses override. */
    abstract class CourseEventBase {
        @get:EventTag
        abstract val courseId: CourseId
    }

    class CourseOpened(override val courseId: CourseId) : CourseEventBase()

    /** Its companion object properties of a value class type have their backing field and getter in this class. */
    class CompanionCourse {
        companion object {
            @field:EventTag(key = "course")
            val sharedCourse = CourseId(UUID.fromString("0190a3c4-5b6e-7f80-9a1b-2c3d4e5f6a7c"))

            @JvmStatic
            @get:EventTag
            val staticCourse = sharedCourse
        }
    }

    /** Its tagged function shares its JVM name and parameters with the getter of a value class property. */
    class SharedJvmName(@get:JvmName("count") val seats: Seats? = Seats(4)) {
        @EventTag
        fun count(): Int = 7
    }

    @JvmInline
    value class EnrollmentKey(@field:EventTag(key = "course") val courseId: CourseId)

    companion object {

        /** Returns the course identifier used throughout these tests. */
        private fun courseId() = CourseId(UUID.fromString("0190a3c4-5b6e-7f80-9a1b-2c3d4e5f6a7b"))

        private fun case(name: String, payload: Any, vararg expected: Tag): Arguments =
            argumentSet(name, payload, expected.toSet())
    }
}
