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
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.extension.kotlin.common.boxMethod
import org.axonframework.extension.kotlin.common.mangledPart
import java.lang.reflect.Member
import java.util.function.Function

/**
 * An [AnnotationBasedTagResolver] that tags a property or function of a Kotlin `value class` type with the
 * `toString()` of the value class.
 *
 * On the JVM, such a member usually holds the underlying value of the value class, and its getter has a mangled name
 * such as `getCourseId-<hash>`. The [AnnotationBasedTagResolver] therefore uses the underlying value for the tag, and
 * `courseId-<hash>` as the key of a getter tagged without one. Criteria built from the value class do not match that.
 *
 * A value class that only wraps an `Iterable`, `Map`, array or `Optional` gives one tag, and one that wraps `null`
 * usually gives none. Every other member is tagged as the [AnnotationBasedTagResolver] tags it.
 *
 * Tags are stored with the events, so this resolver is never registered automatically. Register it explicitly,
 * preferably before the first event is stored:
 * ```kotlin
 * EventSourcingConfigurer.create()
 *     .registerTagResolver { AnnotationBasedKotlinTagResolver() }
 * ```
 *
 * @author Alexey Afanasyev
 * @see EventTag
 * @since 5.6.0
 */
class AnnotationBasedKotlinTagResolver : AnnotationBasedTagResolver() {

    override fun valueReaderOf(member: Member): Function<Any, Any?> {
        val valueReader = super.valueReaderOf(member)
        val boxMethod = member.boxMethod() ?: return valueReader
        return Function { payload -> valueReader.apply(payload)?.let { boxMethod.invoke(null, it) } }
    }

    override fun defaultKeyOf(member: Member): String {
        val key = super.defaultKeyOf(member)
        val mangledPart = member.mangledPart() ?: return key
        // The last one, as the name of the property can hold the same text.
        val start = key.lastIndexOf(mangledPart)
        return key.removeRange(start, start + mangledPart.length)
    }
}
