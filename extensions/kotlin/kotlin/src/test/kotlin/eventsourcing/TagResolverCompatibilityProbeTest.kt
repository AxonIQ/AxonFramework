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
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.messaging.core.MessageType
import org.axonframework.messaging.eventhandling.GenericEventMessage
import org.junit.jupiter.api.Test

/**
 * Pins the tags the Java [AnnotationBasedTagResolver] produces for Kotlin payload shapes: data classes, `@JvmRecord`
 * data classes and value classes. Every test prints one `ROW` line, so the class run on two branches gives an input to
 * tags table.
 */
class TagResolverCompatibilityProbeTest {

    private val testSubject = AnnotationBasedTagResolver()

    private fun tagsOf(row: String, payload: Any): Set<String> {
        val tags = testSubject.resolve(GenericEventMessage(MessageType("event"), payload))
            .map { "${it.key()}=${it.value()}" }
            .toSortedSet()
        println("ROW|kotlin: $row|$tags")
        return tags
    }

    @JvmInline
    value class CourseId(val raw: String)

    data class PlainDataClass(@EventTag val courseId: String)

    data class FieldAndGetterTagged(@field:EventTag @get:EventTag val courseId: String)

    @JvmRecord
    data class RecordDataClass(@EventTag val courseId: String)

    @JvmRecord
    data class RecordFieldAndAccessorTagged(@field:EventTag @get:EventTag val courseId: String)

    data class ValueClassField(@EventTag val courseId: CourseId)

    interface HasCourseId {

        @get:EventTag
        val courseId: String
    }

    data class ImplementsTaggedInterface(@get:EventTag override val courseId: String) : HasCourseId

    class ComputedGetter(private val raw: String) {

        @get:EventTag
        val courseId: String
            get() = raw.uppercase()
    }

    @Test
    fun plainDataClass() {
        // when
        val tags = tagsOf("data class(@EventTag val courseId)", PlainDataClass("c-1"))
        // then
        assertThat(tags).containsExactly("courseId=c-1")
    }

    @Test
    fun fieldAndGetterTagged() {
        // when
        val tags = tagsOf("data class(@field:EventTag @get:EventTag val courseId)", FieldAndGetterTagged("c-1"))
        // then
        assertThat(tags).containsExactly("courseId=c-1")
    }

    @Test
    fun recordDataClass() {
        // when
        val tags = tagsOf("@JvmRecord data class(@EventTag val courseId)", RecordDataClass("c-1"))
        // then
        assertThat(tags).containsExactly("courseId=c-1")
    }

    @Test
    fun recordFieldAndAccessorTagged() {
        // when
        val tags = tagsOf(
            "@JvmRecord data class(@field:EventTag @get:EventTag val courseId)",
            RecordFieldAndAccessorTagged("c-1")
        )
        // then
        assertThat(tags).containsExactly("courseId=c-1")
    }

    @Test
    fun valueClassField() {
        // when
        val tags = tagsOf("data class(@EventTag val courseId: CourseId) value class", ValueClassField(CourseId("c-1")))
        // then the field holds the unboxed value
        assertThat(tags).containsExactly("courseId=c-1")
    }

    @Test
    fun implementsTaggedInterface() {
        // when
        val tags = tagsOf(
            "data class(@get:EventTag override val courseId) : interface { @get:EventTag val courseId }",
            ImplementsTaggedInterface("c-1")
        )
        // then
        assertThat(tags).containsExactly("courseId=c-1")
    }

    @Test
    fun computedGetter() {
        // when
        val tags = tagsOf("class { @get:EventTag val courseId get() = raw.uppercase() }", ComputedGetter("c-1"))
        // then
        assertThat(tags).containsExactly("courseId=C-1")
    }
}
