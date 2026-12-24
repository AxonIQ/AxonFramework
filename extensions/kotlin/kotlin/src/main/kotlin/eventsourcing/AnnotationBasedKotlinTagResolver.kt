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
import org.axonframework.common.annotation.AnnotationUtils
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.eventsourcing.eventstore.TagResolver
import org.axonframework.extension.kotlin.common.isKotlinClass
import org.axonframework.messaging.eventhandling.EventMessage
import org.axonframework.messaging.eventstreaming.Tag
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.Locale
import java.util.stream.StreamSupport
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.jvm.javaField
import kotlin.reflect.jvm.javaGetter
import kotlin.reflect.jvm.javaMethod
import kotlin.streams.asSequence

/**
 * A [TagResolver] for Kotlin event payloads that resolves [EventTag] annotations like the [AnnotationBasedTagResolver],
 * but tags a property of a Kotlin `value class` type with the `toString()` of the value class.
 *
 * On the JVM, such a property is usually stored as the underlying value of the value class, and its getter gets a
 * mangled name such as `getCourseId-<hash>`. The [AnnotationBasedTagResolver] reads that JVM member, so it tags the
 * property with the `toString()` of the underlying value, and keys a getter tagged without a key as `courseId-<hash>`.
 * Criteria built from the value class, such as `EventCriteria.havingTags(Tag.of("course", courseId.toString()))`, then
 * select none of these events. This resolver boxes the value into its value class first, and keys such a getter tagged
 * without a key as the [AnnotationBasedTagResolver] does but without the mangled part, as `courseId`. A tagged function
 * that returns a value class is boxed and keyed the same way. This includes standard library value classes such as
 * `UInt`; tags on the delegate of a delegated property (`@delegate:EventTag`) are tagged as the
 * [AnnotationBasedTagResolver] tags them. Everything else about the supported members is the same as well: the members
 * inspected, the keys, the `null` values that give no tag (also when such a `null` stands for a value of a value class
 * over a nullable type), and the expansion of `Iterable` and `Map` values.
 * Beyond these differences and what is described below, this resolver supports nothing that the
 * [AnnotationBasedTagResolver] does not support, and a tag that the [AnnotationBasedTagResolver] rejects is rejected
 * here too, possibly with a [KotlinTagResolutionException]. For example, Kotlin compiles a property or function that a
 * value class payload declares, other than its underlying property, to a static method that takes the underlying value,
 * so a tag on it is rejected.
 *
 * Tag values are stored with the events, so this resolver is never registered automatically: switching to it changes
 * the tags of new events only. Register it explicitly, preferably before the first event is stored:
 * ```kotlin
 * EventSourcingConfigurer.create()
 *     .registerTagResolver { AnnotationBasedKotlinTagResolver() }
 * ```
 * When using Spring Boot, declare it as a bean of type [TagResolver] instead.
 *
 * The tagged members of a supported payload type are found through `kotlin-reflect` and cached per payload type; events
 * are resolved through Java reflection only. Supported are tags on the properties and functions that a Kotlin class or
 * one of its superclasses or interfaces declares, on the members of their companion objects that the JVM places in the
 * class (`@JvmField` and `const val` properties, the backing fields of other properties, and `@JvmStatic` functions and
 * getters), and on any member of a Java class. Any other tagged member of a Kotlin class, such as an enum entry or the
 * boxed getter that `@JvmExposeBoxed` adds to a value class property, is not supported: resolving an event of such a
 * payload type throws a [KotlinTagResolutionException] that names the member. A failure in reading a member or in
 * building its tags is thrown as a [KotlinTagResolutionException] as well. A supported payload type none of whose
 * tagged members needs boxing or a different default key, or that has an invalid tagged method, is resolved as a whole
 * by an [AnnotationBasedTagResolver], so a failure in resolving it is an
 * [AnnotationBasedTagResolver.TagResolutionException].
 *
 * @author Alexey Afanasyev
 * @since 5.5.0
 */
class AnnotationBasedKotlinTagResolver : TagResolver {

    private val delegate = AnnotationBasedTagResolver()

    private val taggedMembersCache = object : ClassValue<List<TaggedMember>?>() {
        override fun computeValue(payloadType: Class<*>): List<TaggedMember>? = taggedMembersOf(payloadType)
    }

    override fun resolve(event: EventMessage): Set<Tag> {
        val payload = event.payload() ?: return emptySet()
        val taggedMembers = taggedMembersCache.get(payload.javaClass) ?: return delegate.resolve(event)
        return taggedMembers.flatMapTo(HashSet()) { it.tagsFrom(payload) }
    }

    /**
     * Returns the tagged members of the given [payloadType], found as the [AnnotationBasedTagResolver] finds them
     * except for bridge methods, or `null` when every tagged member is read and named as the
     * [AnnotationBasedTagResolver] does, or a tagged method is invalid, so that the whole payload is resolved by the
     * [AnnotationBasedTagResolver].
     */
    private fun taggedMembersOf(payloadType: Class<*>): List<TaggedMember>? {
        val taggedMembers = mutableListOf<TaggedMember>()
        for (field in ReflectionUtils.fieldsOf(payloadType)) {
            val keys = tagKeysOf(field)
            if (keys.isNotEmpty()) {
                taggedMembers += TaggedMember.of(field, keys)
            }
        }
        for (method in ReflectionUtils.methodsOf(payloadType)) {
            // A bridge forwards to a method that is found as well, with the same annotations: the override in the
            // class, or the default implementation in an interface.
            if (method.isBridge) {
                continue
            }
            val keys = tagKeysOf(method)
            if (keys.isNotEmpty()) {
                if (method.parameterCount > 0 || method.returnType == Void.TYPE) {
                    return null
                }
                taggedMembers += TaggedMember.of(method, keys)
            }
        }
        return if (taggedMembers.any { it.differsFromDefault }) taggedMembers.toList() else null
    }

    private fun <M> tagKeysOf(member: M): List<String> where M : AnnotatedElement, M : Member =
        AnnotationUtils.findAllAnnotationAttributes(member, EventTag::class.java)
            .map { it[KEY_ATTRIBUTE] as String }
            .distinct()

    /**
     * A field or method of an event payload type that provides tags, with the name used as the tag key when no key is
     * defined, the keys of its [EventTag] annotations, the `box-impl` method of its value class if it holds the
     * underlying value of a value class property or function, and whether it is read or named differently than by the
     * [AnnotationBasedTagResolver].
     */
    private class TaggedMember(
        private val member: Member,
        private val name: String,
        private val keys: List<String>,
        private val boxMethod: Method?,
        val differsFromDefault: Boolean,
    ) {

        /**
         * Returns the tags of this member in the given [payload], boxing the underlying value of a value class property
         * or function into its value class first. A failure is thrown as a [KotlinTagResolutionException] that names
         * the member.
         */
        fun tagsFrom(payload: Any): Set<Tag> = try {
            val value = boxed(ReflectionUtils.getMemberValue(member, payload))
            if (value == null) emptySet() else keys.flatMapTo(HashSet()) { key -> tagsForValue(value, name, key) }
        } catch (e: Exception) {
            val kind = if (member is Field) "field" else "method"
            throw KotlinTagResolutionException("Failed to resolve tag from $kind: ${member.name}", e)
        }

        /**
         * Returns the given [memberValue] boxed into its value class if this member holds the underlying value of one.
         * The value may be `null`, although the signature of `ReflectionUtils.getMemberValue` does not say so.
         */
        private fun boxed(memberValue: Any?): Any? =
            if (memberValue == null || boxMethod == null) memberValue else boxMethod.invoke(null, memberValue)

        companion object {

            fun of(member: Member, keys: List<String>): TaggedMember {
                val defaultName = if (member is Method) memberIdentifierName(member.name) else member.name
                val callable = kotlinCallableOf(member)
                val valueClass = (callable?.returnType?.classifier as? KClass<*>)?.takeIf { it.isValue }?.java
                if (callable == null || valueClass == null) {
                    return TaggedMember(member, defaultName, keys, null, false)
                }
                val boxMethod = valueClass.declaredMethods.single { it.name == BOX_METHOD }
                // The member holds the underlying value, unless it is the field of the delegate of a delegated
                // property, which is tagged as it is, or it holds the value class itself (a nullable value class over
                // a primitive).
                val isDelegateField = member is Field && member.name == callable.name + DELEGATE_FIELD_SUFFIX
                val holdsUnderlyingValue =
                    !isDelegateField && ReflectionUtils.getMemberValueType(member) == boxMethod.parameterTypes.single()
                // The getter of a value class property and a function returning a value class have a mangled JVM name,
                // such as getCourseId-<hash>, and an internal one also ends in $<module>. Only the -<hash> is removed
                // from the default key, so the member gets the key of the same member of any other type.
                val name = if (member is Method) defaultName.replace(MANGLING_SUFFIX, "") else defaultName
                return TaggedMember(
                    member,
                    name,
                    keys,
                    if (holdsUnderlyingValue) ReflectionUtils.ensureAccessible(boxMethod) else null,
                    holdsUnderlyingValue || name != defaultName,
                )
            }

            /**
             * Returns the Kotlin property or function whose backing field, getter or method the given [member] is, or
             * `null` for a member of a Java class, which is read as the [AnnotationBasedTagResolver] reads it. A member
             * of a companion object counts as a member of the class that holds it as a static field or method.
             *
             * @throws KotlinTagResolutionException when the member belongs to a Kotlin class but is neither a property
             * nor a function declared in it or in its companion object, such as an enum entry
             */
            private fun kotlinCallableOf(member: Member): KCallable<*>? {
                val declaringClass = member.declaringClass
                if (!declaringClass.isKotlinClass()) {
                    return null
                }
                val kotlinClass = declaringClass.kotlin
                return kotlinClass.declaredCallableOf(member)
                    ?: kotlinClass.companionObject?.declaredCallableOf(member)
                    ?: throw KotlinTagResolutionException(
                        "${AnnotationBasedKotlinTagResolver::class.simpleName} supports tags in a Kotlin class on " +
                            "its properties and functions and on those of its companion object only, but the tagged " +
                            "member ${member.name} of ${declaringClass.name} is none of them",
                    )
            }

            /**
             * Returns the property or function of this class whose backing field, getter or method the given [member]
             * is. A method is compared by its JVM name, parameters and return type, because the static method of a
             * `@JvmStatic` member of a companion object is not the method of the companion object.
             */
            private fun KClass<*>.declaredCallableOf(member: Member): KCallable<*>? =
                if (member is Field) {
                    declaredMemberProperties.firstOrNull { it.javaField == member }
                } else {
                    declaredMemberProperties.firstOrNull { it.javaGetter.hasSignatureOf(member as Method) }
                        ?: declaredMemberFunctions.firstOrNull { it.javaMethod.hasSignatureOf(member as Method) }
                }

            private fun Method?.hasSignatureOf(method: Method): Boolean =
                this != null && name == method.name && returnType == method.returnType &&
                    parameterTypes.contentEquals(method.parameterTypes)

            private fun memberIdentifierName(name: String): String =
                if (name.startsWith("get") && name.length >= 4 && Character.isUpperCase(name[3])) {
                    name.substring(3, 4).lowercase(Locale.getDefault()) + name.substring(4)
                } else {
                    name
                }
        }
    }

    private companion object {

        const val KEY_ATTRIBUTE = "key"
        const val BOX_METHOD = "box-impl"
        const val DELEGATE_FIELD_SUFFIX = $$"$delegate"

        /**
         * The suffix that the compiler adds to the JVM name of a member taking or returning a value class: a dash and a
         * hash of seven characters, which may hold a dash itself, before the `$<module>` of an internal member.
         */
        val MANGLING_SUFFIX = Regex("""-[A-Za-z0-9_-]{7}(?=(\$[^$]*)?$)""")

        /**
         * Builds the tags of a member value the way the [AnnotationBasedTagResolver] builds them: one tag per non-null
         * item of an `Iterable`, one tag per non-null value of a `Map` (keyed by the map key when no key is defined),
         * and otherwise one tag holding the `toString()` of the value. The items are traversed through the same
         * streams as in the [AnnotationBasedTagResolver].
         */
        fun tagsForValue(value: Any, memberName: String, annotationKey: String): Set<Tag> = when (value) {
            is Iterable<*> -> {
                val key = annotationKeyOrMemberName(annotationKey, memberName)
                StreamSupport.stream(value.spliterator(), false).asSequence()
                    .filterNotNull()
                    .mapTo(HashSet()) { Tag(key, it.toString()) }
            }

            is Map<*, *> ->
                if (!annotationKey.isJavaBlank()) {
                    value.values.stream().asSequence()
                        .filterNotNull()
                        .mapTo(HashSet()) { Tag(annotationKey, it.toString()) }
                } else {
                    value.entries.stream().asSequence()
                        .filter { it.key != null && it.value != null }
                        .mapTo(HashSet()) { Tag(it.key.toString(), it.value.toString()) }
                }

            else -> setOf(Tag(annotationKeyOrMemberName(annotationKey, memberName), value.toString()))
        }

        fun annotationKeyOrMemberName(annotationKey: String, memberName: String): String =
            if (annotationKey.isJavaBlank()) memberName else annotationKey

        /** The blank check of Java's `String.isBlank`, which counts fewer characters as white space than Kotlin's. */
        fun String.isJavaBlank(): Boolean = all(Character::isWhitespace)
    }
}
