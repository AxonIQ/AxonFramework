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
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.extension.kotlin.common.isKotlinClass
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlin.metadata.MemberKind
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.kind
import kotlin.reflect.KClass
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.javaGetter
import kotlin.reflect.jvm.kotlinFunction
import kotlin.reflect.jvm.kotlinProperty

/**
 * An [AnnotationBasedTagResolver] that tags a property or function of a Kotlin `value class` type with the
 * `toString()` of the value class instead of its underlying JVM value, and keys a mangled getter
 * (`getCourseId-<hash>`) tagged without a key by its property name. Everything else is inherited.
 *
 * Tags are stored with the events, so this resolver is never registered automatically:
 * ```kotlin
 * EventSourcingConfigurer.create().registerTagResolver { AnnotationBasedKotlinTagResolver() }
 * ```
 */
class AnnotationBasedKotlinTagResolver : AnnotationBasedTagResolver() {

    // shortcut: keyed by Member, so it pins payload classes; move into the core ClassValue if the hook ships.
    private val boxMethods = ConcurrentHashMap<Member, Optional<Method>>()

    override fun readValue(member: Member, payload: Any): Any? {
        val value = super.readValue(member, payload) ?: return null
        val box = boxMethods.computeIfAbsent(member) { Optional.ofNullable(boxMethodOf(it)) }
        return if (box.isPresent) box.get().invoke(null, value) else value
    }

    override fun defaultKeyOf(member: Member): String {
        val key = super.defaultKeyOf(member)
        return if (member is Method && valueClassOf(member) != null) key.replace(MANGLING_SUFFIX, "") else key
    }

    /** The `box-impl` method when the member holds the underlying value of a value class, else `null`. */
    private fun boxMethodOf(member: Member): Method? {
        val valueClass = valueClassOf(member) ?: return null
        val box = valueClass.declaredMethods.single { it.name == "box-impl" }
        val holdsUnderlying = !member.name.endsWith("\$delegate") &&
            ReflectionUtils.getMemberValueType(member) == box.parameterTypes.single()
        return if (holdsUnderlying && declaresToString(valueClass)) ReflectionUtils.ensureAccessible(box) else null
    }

    /** Whether the value class declares its own toString, as opposed to the one the compiler generates. */
    private fun declaresToString(valueClass: Class<*>): Boolean {
        val metadata = valueClass.getAnnotation(Metadata::class.java) ?: return false
        val kmClass = (KotlinClassMetadata.readLenient(metadata) as? KotlinClassMetadata.Class)?.kmClass ?: return false
        return kmClass.functions.any { it.name == "toString" && it.valueParameters.isEmpty() && it.kind == MemberKind.DECLARATION }
    }

    private fun valueClassOf(member: Member): Class<*>? {
        val type = member.declaringClass
        if (!type.isKotlinClass()) return null
        val callable = when (member) {
            is Field -> member.kotlinProperty
            // By signature, so bridges and @JvmStatic getters of a companion object match their property too.
            is Method -> member.kotlinFunction
                ?: (type.kotlin.memberProperties + type.kotlin.companionObject?.memberProperties.orEmpty())
                    .firstOrNull { it.javaGetter?.name == member.name && it.javaGetter?.returnType == member.returnType }
            else -> null
        }
        return (callable?.returnType?.classifier as? KClass<*>)?.takeIf { it.isValue }?.java
    }

    private companion object {
        /** The `-<7-char hash>` Kotlin appends to a JVM name taking or returning a value class, plus `$module` if internal. */
        val MANGLING_SUFFIX = Regex("-[A-Za-z0-9_-]{7}(\\$.*)?$")
    }
}
