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

import org.axonframework.common.ReflectionUtils
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.eventsourcing.eventstore.TagResolver
import org.axonframework.extension.kotlin.common.isKotlinClass
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.javaGetter
import kotlin.reflect.jvm.jvmErasure
import kotlin.reflect.jvm.kotlinFunction
import kotlin.reflect.jvm.kotlinProperty

/**
 * An [AnnotationBasedTagResolver] that tags a property or function of a Kotlin `value class` type with the
 * `toString()` of the value class.
 *
 * On the JVM, such a member usually holds the underlying value of the value class, and its getter has a mangled name
 * such as `getCourseId-<hash>`. The [AnnotationBasedTagResolver] therefore uses the underlying value for the tag, and
 * `courseId-<hash>` as the key of a getter tagged without one. Criteria built from the value class do not match that.
 *
 * A value class that only wraps an `Iterable` or a `Map` gives one tag, and one that wraps `null` usually gives none.
 * Every other member is tagged as the [AnnotationBasedTagResolver] tags it.
 *
 * Tags are stored with the events, so this resolver is never registered automatically. Register it explicitly,
 * preferably before the first event is stored:
 * ```kotlin
 * EventSourcingConfigurer.create()
 *     .registerTagResolver { AnnotationBasedKotlinTagResolver() }
 * ```
 * When using Spring Boot, declare it as a bean of type [TagResolver] instead.
 *
 * @author Alexey Afanasyev
 * @see EventTag
 * @since 5.6.0
 */
class AnnotationBasedKotlinTagResolver : AnnotationBasedTagResolver() {

    private val valueClassMembersCache = object : ClassValue<ConcurrentMap<Member, ValueClassMember>>() {
        override fun computeValue(declaringClass: Class<*>) = ConcurrentHashMap<Member, ValueClassMember>()
    }

    override fun readValue(member: Member, payload: Any): Any? {
        val value = super.readValue(member, payload) ?: return null
        val boxMethod = valueClassMemberOf(member).boxMethod ?: return value
        return boxMethod.invoke(null, value)
    }

    override fun defaultKeyOf(member: Member): String {
        val key = super.defaultKeyOf(member)
        val mangledPart = valueClassMemberOf(member).mangledPart ?: return key
        // The last one, as the name of the property can hold the same text.
        val start = key.lastIndexOf(mangledPart)
        return key.removeRange(start, start + mangledPart.length)
    }

    private fun valueClassMemberOf(member: Member): ValueClassMember =
        valueClassMembersCache.get(member.declaringClass).computeIfAbsent(member, ValueClassMember::of)

    /**
     * What a tagged field or method needs because of the value class it holds or returns: the `box-impl` method, if it
     * holds the underlying value, and the `-<hash>` in its name, if it is mangled. A member of any other type needs
     * neither.
     */
    private class ValueClassMember(val boxMethod: Method?, val mangledPart: String?) {

        companion object {

            private val NONE = ValueClassMember(null, null)

            fun of(member: Member): ValueClassMember {
                val callable = kotlinCallableOf(member) ?: return NONE
                val valueClass = callable.returnType.jvmErasure.java.takeIf { isInlined(it) } ?: return NONE
                // The field of the delegate of a delegated property holds the delegate and not the value.
                if (member is Field && member.name == callable.name + DELEGATE_FIELD_SUFFIX) {
                    return NONE
                }
                // A member that holds the value class itself needs no boxing, such as a nullable value class over a
                // primitive.
                val boxMethod = checkNotNull(valueClass.declaredMethods.singleOrNull { it.name == BOX_METHOD }) {
                    "Cannot tag member [$member], as its value class [${valueClass.name}] has no [$BOX_METHOD] method."
                }.takeIf { ReflectionUtils.getMemberValueType(member) == it.parameterTypes.single() }
                return ValueClassMember(
                    boxMethod?.let { ReflectionUtils.ensureAccessible(it) },
                    mangledPartOf(member, callable),
                )
            }

            /**
             * Kotlin only inlines a value class with [JvmInline]. A member whose type is another value class holds that
             * value class itself.
             */
            private fun isInlined(type: Class<*>): Boolean = type.isAnnotationPresent(JvmInline::class.java)

            /**
             * Returns the `-<hash>` that the compiler adds to the name of the given [callable] in the JVM name of the
             * given [member], or `null` when that name is not mangled. The `$<module>` that follows it in the name of
             * an internal member is not part of it.
             *
             * An explicit `@JvmName` of the same form cannot be told apart from a mangled name.
             */
            private fun mangledPartOf(member: Member, callable: KCallable<*>): String? {
                // The JVM name of a getter starts the name of its property with an upper case letter.
                val name = listOf(callable.name, "get${callable.name}")
                    .firstOrNull { member.name.startsWith("$it-", ignoreCase = true) } ?: return null
                return member.name.substring(name.length).substringBefore('$')
            }

            /**
             * Returns the Kotlin property or function whose backing field, getter or method the given [member] is, or
             * `null` when there is none, such as for a member of a Java class or an enum entry.
             */
            private fun kotlinCallableOf(member: Member): KCallable<*>? {
                if (!member.declaringClass.isKotlinClass()) {
                    return null
                }
                return if (member is Field) {
                    member.kotlinProperty
                } else {
                    (member as Method).kotlinFunction ?: propertyWithGetter(member)
                }
            }

            /**
             * Returns the property whose getter has the name and return type of the given [method]. Comparing these
             * finds the property of a `@JvmStatic` getter of a companion object, and of the bridge to a getter
             * implemented in an interface.
             *
             * Properties of a type that Kotlin does not inline are left out, because [javaGetter] fails for some of
             * them, such as one with a `@JvmStatic` getter in an object.
             */
            private fun propertyWithGetter(method: Method): KCallable<*>? {
                val kotlinClass = method.declaringClass.kotlin
                val properties = kotlinClass.memberProperties +
                        kotlinClass.companionObject?.memberProperties.orEmpty()
                return properties
                    .filter { (it.returnType.classifier as? KClass<*>)?.let { type -> isInlined(type.java) } != false }
                    .firstOrNull {
                        it.javaGetter?.name == method.name && it.javaGetter?.returnType == method.returnType
                    }
            }
        }
    }

    private companion object {

        const val BOX_METHOD = "box-impl"
        const val DELEGATE_FIELD_SUFFIX = $$"$delegate"
    }
}
