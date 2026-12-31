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

import org.axonframework.common.ReflectionUtils
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.extensionReceiverParameter
import kotlin.reflect.full.instanceParameter
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.javaGetter
import kotlin.reflect.jvm.jvmErasure
import kotlin.reflect.jvm.kotlinFunction
import kotlin.reflect.jvm.kotlinProperty

/**
 * Checks if the method is defined top level (static) or if it has a receiver type (is a member or extension).
 * @return true, if the method is not defined inside an enclosing type.
 */
fun KFunction<*>.isTopLevel(): Boolean {
    return this.instanceParameter == null && this.extensionReceiverParameter == null
}

/**
 * Checks if the class is a Kotlin class.
 * @return `true`, if the class is annotated with [Metadata].
 */
fun Class<*>.isKotlinClass(): Boolean = this.isAnnotationPresent(Metadata::class.java) || this in KOTLIN_PRIMITIVE_ARRAYS

private val KOTLIN_PRIMITIVE_ARRAYS = setOf(
    BooleanArray::class.java,
    ByteArray::class.java,
    CharArray::class.java,
    DoubleArray::class.java,
    FloatArray::class.java,
    IntArray::class.java,
    LongArray::class.java,
    ShortArray::class.java,
)

private const val BOX_METHOD = "box-impl"
private const val DELEGATE_FIELD_SUFFIX = $$"$delegate"

/**
 * Finds the static method that turns the value of this [Field] or [Method] into its value class. On the JVM, a member
 * of a value class type usually holds or returns the underlying value instead.
 * @return the `box-impl` method of the value class, or `null` when the member holds or returns no underlying value.
 */
internal fun Member.boxMethod(): Method? {
    val valueClass = inlinedValueClassCallable()?.returnType?.jvmErasure?.java ?: return null
    val boxMethod = checkNotNull(valueClass.declaredMethods.singleOrNull { it.name == BOX_METHOD }) {
        "Cannot box the value of member [$this], as its value class [${valueClass.name}] has no [$BOX_METHOD] method."
    }
    // A member that holds the value class itself needs no boxing, such as a nullable value class over a primitive.
    return boxMethod.takeIf { ReflectionUtils.getMemberValueType(this) == it.parameterTypes.single() }
        ?.let { ReflectionUtils.ensureAccessible(it) }
}

/**
 * Finds the `-<hash>` that the compiler adds to the JVM name of this [Member] when it is a method that returns a value
 * class. The `$<module>` that follows it in the name of an internal member is not part of it.
 *
 * An explicit `@JvmName` of the same form cannot be told apart from a mangled name.
 * @return the mangled part of the name, or `null` for a [Field], for a method that returns no inlined value class, and
 * when the name is not mangled.
 */
internal fun Member.mangledPart(): String? {
    val callable = inlinedValueClassCallable() ?: return null
    // The JVM name of a getter starts the name of its property with an upper case letter.
    val callableName = listOf(callable.name, "get${callable.name}")
        .firstOrNull { name.startsWith("$it-", ignoreCase = true) } ?: return null
    return name.substring(callableName.length).substringBefore('$')
}

/**
 * Finds the Kotlin property or function whose backing field, getter or method this [Field] or [Method] is, if its type
 * is a value class that Kotlin inlines.
 * @return the property or function, or `null` when there is none, or when it has another type.
 */
private fun Member.inlinedValueClassCallable(): KCallable<*>? {
    if (!declaringClass.isKotlinClass()) {
        return null
    }
    val callable = when (this) {
        is Field -> kotlinProperty
        is Method -> kotlinFunction ?: propertyWithGetter()
        else -> null
    }
    return callable
        ?.takeIf { it.returnType.jvmErasure.java.isInlinedValueClass() }
        // The field of the delegate of a delegated property holds the delegate and not the value.
        ?.takeUnless { this is Field && name == it.name + DELEGATE_FIELD_SUFFIX }
}

/**
 * Kotlin only inlines a value class with [JvmInline]. A member whose type is another value class holds that value class
 * itself.
 */
private fun Class<*>.isInlinedValueClass(): Boolean = this.isAnnotationPresent(JvmInline::class.java)

/**
 * Finds the property whose getter has the name and return type of this method. Comparing these finds the property of a
 * `@JvmStatic` getter of a companion object, and of the bridge to a getter implemented in an interface.
 *
 * Properties of a type that Kotlin does not inline are left out, because [javaGetter] fails for some of them, such as
 * one with a `@JvmStatic` getter in an object.
 */
private fun Method.propertyWithGetter(): KCallable<*>? {
    val kotlinClass = declaringClass.kotlin
    // Only a static getter can belong to a property of the companion object.
    val companionObject = kotlinClass.companionObject?.takeIf { Modifier.isStatic(modifiers) }
    return (kotlinClass.memberProperties + companionObject?.memberProperties.orEmpty())
        .filter { (it.returnType.classifier as? KClass<*>)?.java?.isInlinedValueClass() != false }
        .firstOrNull { property ->
            property.javaGetter?.let { it.name == name && it.returnType == returnType } ?: false
        }
}
