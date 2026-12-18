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
import org.assertj.core.api.Assertions.catchThrowable
import org.axonframework.common.configuration.Configuration
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.eventsourcing.eventstore.EventStore
import org.axonframework.eventsourcing.eventstore.SourcingCondition
import org.axonframework.eventsourcing.eventstore.TagResolver
import org.axonframework.extension.kotlin.eventsourcing.fixture.JavaChildOfKotlinValueClassHolder
import org.axonframework.extension.kotlin.eventsourcing.fixture.JavaTaggedEvent
import org.axonframework.messaging.core.MessageType
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils.aUnitOfWork
import org.axonframework.messaging.eventhandling.EventMessage
import org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage
import org.axonframework.messaging.eventhandling.GenericEventMessage
import org.axonframework.messaging.eventstreaming.EventCriteria
import org.axonframework.messaging.eventstreaming.Tag
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.argumentSet
import org.junit.jupiter.params.provider.MethodSource
import java.util.Spliterator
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
        fun `same tags as the AnnotationBasedTagResolver`(payload: Any?, expected: Set<Tag>) {
            // when
            val resolved = resolveWithBoth(payload)

            // then
            assertThat(resolved.tags).isEqualTo(resolved.defaultTags)
            assertThat(resolved.tags).containsExactlyInAnyOrderElementsOf(expected)
        }

        @Test
        fun `tagged fields are read without calling their getters or initializing their delegates`() {
            // given
            class Payload : ResolvedByTestSubject() {
                var getterCalls = 0
                var initializations = 0

                @field:EventTag
                val name: String = "n"
                    get() {
                        getterCalls++
                        return field
                    }

                @delegate:EventTag
                val lazyCourse: CourseId by lazy { courseId().also { initializations++ } }

                @delegate:EventTag
                val lazyBox: Box<String> by lazy { Box("b").also { initializations++ } }

                @delegate:EventTag
                val lazyId: LazyId by lazy { LazyId(lazy { "l" }).also { initializations++ } }
            }
            val payload = Payload()

            // when
            val resolved = resolveWithBoth(payload)

            // then
            assertThat(resolved.tags).isEqualTo(resolved.defaultTags)
            assertThat(resolved.tags.map { it.key() })
                .containsExactlyInAnyOrder("name", $$"lazyCourse$delegate", $$"lazyBox$delegate", $$"lazyId$delegate")
            assertThat(payload.getterCalls).isZero()
            assertThat(payload.initializations).isZero()
        }

        @ParameterizedTest
        @MethodSource
        fun `same failures as the AnnotationBasedTagResolver for invalid tagged functions`(payload: Any) {
            // given
            val event = asEventMessage(payload)

            // when
            val failure = catchThrowable { testSubject.resolve(event) }
            val defaultFailure = catchThrowable { defaultResolver.resolve(event) }

            // then
            assertThat(defaultFailure).isInstanceOf(AnnotationBasedTagResolver.TagResolutionException::class.java)
            assertThat(failure).isExactlyInstanceOf(defaultFailure.javaClass).hasMessage(defaultFailure.message)
        }

        fun `same tags as the AnnotationBasedTagResolver`(): Stream<Arguments> {
            data class Strings(
                @field:EventTag val onField: String = "a",
                @get:EventTag val onGetter: String = "b",
                @EventTag(key = "constructor") val onConstructorProperty: String = "c",
            ) : ResolvedByTestSubject()

            data class Repeated(
                @field:EventTag(key = "first") @field:EventTag(key = "second") @field:EventTag(key = "first")
                val repeated: String = "r",
                @field:OrderTag val orderId: String = "o",
            ) : ResolvedByTestSubject()

            data class Collections(
                @field:EventTag val list: List<String?> = listOf("l1", null),
                @field:EventTag(key = "item") val set: Set<String?> = setOf("s1", null),
                @field:EventTag val map: Map<String?, String?> = mapOf("k1" to "v1", null to "v2", "k3" to null),
                @field:EventTag(key = "value") val keyedMap: Map<String, String?> = mapOf("k4" to "v4", "k5" to null),
            ) : ResolvedByTestSubject()

            data class Nulls(
                @field:EventTag val name: String? = null,
                @field:EventTag val seats: Seats? = null,
            ) : ResolvedByTestSubject()

            data class HeldAsObjects(
                @field:EventTag(key = "course") val ids: List<CourseId> = listOf(courseId()),
                @field:EventTag val byName: Map<String, CourseId> = mapOf("main" to courseId()),
                @field:EventTag val seats: Seats? = Seats(4),
                @field:EventTag val generic: Any = courseId(),
            ) : ResolvedByTestSubject()

            class Members(@field:EventTag private val secret: String) : ResolvedByTestSubject() {
                @field:EventTag
                lateinit var notInitialised: String

                @get:EventTag
                val derived: String
                    get() = secret.uppercase()

                @get:EventTag
                val isActive: Boolean = true

                @EventTag(key = "region")
                fun region(): String = "eu"
            }

            class Keys : ResolvedByTestSubject() {
                @field:EventTag(key = "\u00A0")
                val nonBreakingSpace: String = "n"

                @field:EventTag(key = "  ")
                val spaced: String = "s"

                @EventTag
                fun get(): String = "g"

                @EventTag
                fun getaway(): String = "a"
            }

            class Traversal : ResolvedByTestSubject() {
                @field:EventTag(key = "item")
                val items = DisagreeingIterable()
            }

            data class NullWrappers(
                @field:EventTag val comment: Comment = Comment(null),
                @field:EventTag val box: Box<String?> = Box(null),
            )

            val course = courseId().toString()
            return Stream.of(
                case(
                    "string properties tagged on the field, the getter and the constructor property",
                    Strings(),
                    Tag.of("onField", "a"),
                    Tag.of("onGetter", "b"),
                    Tag.of("constructor", "c"),
                ),
                case(
                    "repeated, duplicated and meta-annotated tags",
                    Repeated(),
                    Tag.of("first", "r"),
                    Tag.of("second", "r"),
                    Tag.of("order", "o"),
                ),
                case(
                    "collections and maps with and without a key, with null items, keys and values",
                    Collections(),
                    Tag.of("list", "l1"),
                    Tag.of("item", "s1"),
                    Tag.of("k1", "v1"),
                    Tag.of("value", "v4"),
                ),
                case("null properties", Nulls()),
                case(
                    "value classes the JVM already holds as objects",
                    HeldAsObjects(),
                    Tag.of("course", course),
                    Tag.of("main", course),
                    Tag.of("seats", "seats_4"),
                    Tag.of("generic", course),
                ),
                case(
                    "private, lateinit and custom getter properties, boolean getters and tagged functions",
                    Members("s"),
                    Tag.of("secret", "s"),
                    Tag.of("derived", "S"),
                    Tag.of("isActive", "true"),
                    Tag.of("region", "eu"),
                ),
                case(
                    "keys of a non-breaking space and of spaces, and functions named get and getaway",
                    Keys(),
                    Tag.of("\u00A0", "n"),
                    Tag.of("spaced", "s"),
                    Tag.of("get", "g"),
                    Tag.of("getaway", "a"),
                ),
                case("value classes that wrap null", NullWrappers()),
                case("a getter implemented in an interface", StudentEnrolled(), Tag.of("student", "s1")),
                case(
                    "members of a companion object",
                    CompanionMembers(),
                    Tag.of("kind", "k"),
                    Tag.of("VERSION", "v1"),
                    Tag.of("region", "eu"),
                ),
                case(
                    "an Iterable traversed through its spliterator",
                    Traversal(),
                    Tag.of("item", "via-spliterator"),
                ),
                case(
                    "a tagged function that shares its JVM name and parameters with a value class getter",
                    SharedJvmName(),
                    Tag.of("count", "7"),
                ),
                case(
                    "a Java payload",
                    JavaTaggedEvent("c"),
                    Tag.of("course", "c"),
                    Tag.of("studentId", "student-1"),
                ),
                case("an event without a payload", null),
            )
        }

        fun `same failures as the AnnotationBasedTagResolver for invalid tagged functions`(): Stream<Arguments> {
            class WithParameter : ResolvedByTestSubject() {
                @EventTag
                fun withParameter(value: String): String = value
            }

            class ReturningUnit : ResolvedByTestSubject() {
                @EventTag
                fun nothing() {
                }
            }

            return Stream.of(
                argumentSet("a tagged function with a parameter", WithParameter()),
                argumentSet("a tagged function returning Unit", ReturningUnit()),
                // Kotlin compiles it to a static method that takes the underlying value.
                argumentSet("a computed property of a value class payload", ComputedLabel(courseId())),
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
        )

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

            data class IterableValueClass(@field:EventTag(key = "course") val courses: CourseIds)

            data class WrappedCollections(
                @field:EventTag val labels: Box<Map<String, String>> = Box(mapOf("region" to "eu")),
                @field:EventTag(key = "item") val items: Box<List<String>> = Box(listOf("a", "b")),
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
                case(
                    "value classes of the Kotlin standard library",
                    StandardLibrary(),
                    Tag.of("count", "4294967295"),
                    Tag.of("timeout", "5s"),
                ),
                case(
                    "every placement of the annotation",
                    AllPlacements(courseId(), courseId(), courseId(), courseId(), courseId()),
                    Tag.of("constructor", course),
                    Tag.of("getter", course),
                    Tag.of("onGetterWithoutKey", course),
                    Tag.of("privateCourse", course),
                    Tag.of($$"internalCourse$axon_kotlin", course),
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
                case("a value class overriding a generic property", Overriding(courseId()), Tag.of("id", course)),
                case(
                    "a value class implementing Iterable, expanded by its items",
                    IterableValueClass(CourseIds(listOf("a", "b"))),
                    Tag.of("course", "course_a"),
                    Tag.of("course", "course_b"),
                ),
                case(
                    "value classes wrapping a Map and a List, tagged as one value instead of expanded",
                    WrappedCollections(),
                    Tag.of("labels", "box_{region=eu}"),
                    Tag.of("item", "box_[a, b]"),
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
                ),
            )
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    inner class Failures {

        @ParameterizedTest
        @MethodSource
        fun `a failing member is named in the failure`(
            payload: Any,
            message: String,
            causeMessage: String,
            rootCauseMessage: String,
        ) {
            // when
            val failure = catchThrowable { resolve(payload) }

            // then
            assertThat(failure)
                .isExactlyInstanceOf(KotlinTagResolutionException::class.java)
                .hasMessageStartingWith(message)
                .hasRootCauseMessage(rootCauseMessage)
                .cause().hasMessage(causeMessage)
        }

        @Test
        fun `a tagged enum entry is rejected, as it is neither a property nor a function`() {
            // when
            val failure = catchThrowable { resolve(TaggedEntry.ENTRY) }

            // then
            assertThat(failure)
                .isExactlyInstanceOf(KotlinTagResolutionException::class.java)
                .hasMessage(
                    "AnnotationBasedKotlinTagResolver supports tags in a Kotlin class on its properties and " +
                        "functions and on those of its companion object only, but the tagged member ENTRY of " +
                        "${TaggedEntry::class.java.name} is none of them",
                )
        }

        fun `a failing member is named in the failure`(): Stream<Arguments> {
            class ThrowingGetter(@field:EventTag(key = "course") val courseId: CourseId) {
                @get:EventTag
                val failing: String
                    get() = throw IllegalStateException("not available")
            }

            data class UnprintableValue(@field:EventTag val id: Unprintable)

            return Stream.of(
                argumentSet(
                    "a tagged getter that throws",
                    ThrowingGetter(courseId()),
                    "Failed to resolve tag from method: getFailing",
                    // ReflectionUtils wraps the failure of a getter, as for the AnnotationBasedTagResolver.
                    "Unable to access method for invocation.",
                    "not available",
                ),
                argumentSet(
                    "a tagged value class getter that throws",
                    FailingValueClassGetter(courseId()),
                    // The getter of a value class property has a mangled name, getFailing-<hash>.
                    "Failed to resolve tag from method: getFailing-",
                    "Unable to access method for invocation.",
                    "not available",
                ),
                argumentSet(
                    "a value class whose toString() throws",
                    UnprintableValue(Unprintable(courseId().uuid)),
                    "Failed to resolve tag from field: id",
                    "not printable",
                    "not printable",
                ),
            )
        }
    }

    private fun resolve(payload: Any): Set<Tag> = testSubject.resolve(asEventMessage(payload))

    private fun resolveWithBoth(payload: Any?): Resolved {
        // An event without a payload is built directly, because EventTestUtils.asEventMessage requires a payload.
        val event: EventMessage =
            if (payload == null) GenericEventMessage(MessageType("CourseCreated"), null) else asEventMessage(payload)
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

    /**
     * A base class of Kotlin payloads with a tagged nullable value class property that holds `null`: it gives no tag,
     * but makes the resolver under test resolve the payload itself instead of handing it to its
     * [AnnotationBasedTagResolver].
     */
    open class ResolvedByTestSubject {
        @field:EventTag
        val absentCourse: CourseId? = null
    }

    data class CourseCreated(@field:EventTag(key = "course") val courseId: CourseId)

    // The classes below are not local classes: the compiler mangles the getter name of a value class property of a
    // class like these, but not of a local class.

    class AllPlacements(
        @EventTag(key = "constructor") val onConstructorProperty: CourseId,
        @get:EventTag(key = "getter") val onGetter: CourseId,
        @get:EventTag val onGetterWithoutKey: CourseId,
        @field:EventTag private val privateCourse: CourseId,
        @get:EventTag internal val internalCourse: CourseId,
    )

    class AcronymGetter(@get:EventTag val URL: CourseId)

    class AcronymStringGetter(@get:EventTag val URL: String)

    class DashedGetter(@get:EventTag val `course-id`: CourseId)

    class DashedStringGetter(@get:EventTag val `course-id`: String)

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

    /** An event interface with a tagged getter implemented in the interface, for which kotlinc adds a bridge. */
    interface StudentEvent {
        @get:EventTag(key = "student")
        val studentTag: String
            get() = "s1"
    }

    class StudentEnrolled : ResolvedByTestSubject(), StudentEvent

    /** A base class whose tagged abstract property its subclasses override. */
    abstract class CourseEventBase {
        @get:EventTag
        abstract val courseId: CourseId
    }

    class CourseOpened(override val courseId: CourseId) : CourseEventBase()

    /** Its companion object members are static members of this class: backing fields and `@JvmStatic` methods. */
    class CompanionMembers {
        companion object {
            @JvmField
            @field:EventTag(key = "kind")
            val kinds = listOf("k")

            @field:EventTag
            const val VERSION = "v1"

            @JvmStatic
            @EventTag(key = "region")
            fun region(): String = "eu"
        }
    }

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

    /** An `Iterable` whose `spliterator()` yields other items than its `iterator()`. */
    class DisagreeingIterable : Iterable<String> {
        override fun iterator(): Iterator<String> = listOf("via-iterator").iterator()

        override fun spliterator(): Spliterator<String> = listOf("via-spliterator").spliterator()
    }

    /** Its tagged function shares its JVM name and parameters with the getter of a value class property. */
    class SharedJvmName(@get:JvmName("count") val seats: Seats? = Seats(4)) : ResolvedByTestSubject() {
        @EventTag
        fun count(): Int = 7
    }

    enum class TaggedEntry {
        @EventTag
        ENTRY,
    }

    class FailingValueClassGetter(@field:EventTag val plain: CourseId) {
        @get:EventTag
        val failing: CourseId
            get() = throw IllegalStateException("not available")
    }

    @JvmInline
    value class EnrollmentKey(@field:EventTag(key = "course") val courseId: CourseId)

    @JvmInline
    value class ComputedLabel(val courseId: CourseId) {
        @get:EventTag(key = "label")
        val label: String
            get() = "label-$courseId"
    }

    companion object {

        /** Returns the course identifier used throughout these tests. */
        private fun courseId() = CourseId(UUID.fromString("0190a3c4-5b6e-7f80-9a1b-2c3d4e5f6a7b"))

        private fun case(name: String, payload: Any?, vararg expected: Tag): Arguments =
            argumentSet(name, payload, expected.toSet())
    }
}
