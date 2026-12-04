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

import org.axonframework.common.property.Property
import org.axonframework.common.property.PropertyAccessStrategy
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.TypeVariable
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.reflect.full.IllegalCallableAccessException
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.jvm.javaField
import kotlin.reflect.jvm.javaGetter

/**
 * Property access strategy that uses kotlin's [KProperty1] reflection to access properties instead
 * of java's [java.lang.reflect.Field]s.
 * This allows to access properties that are not backed by a field, such as properties of kotlin value classes
 * without additional configuration like `@get:JvmName("getId")`.
 *
 * Properties are read regardless of their visibility, so a private property is read the same way as a public one. When
 * the JVM member that reads a property (its getter or, when it has none, its backing field) or the class declaring that
 * member is not public, the property is made accessible. When that fails, no property is returned. In a named module,
 * kotlin-reflect makes properties accessible and reads most of them, so the package must be exported (for public
 * members) or opened (for non-public members) unconditionally, or to both this module and `kotlin.reflect`; otherwise
 * the property is not returned or fails when read. No property is returned either when the target
 * class is not a Kotlin class, has no property with the given name, or cannot be inspected through Kotlin reflection,
 * so the remaining strategies are consulted.
 *
 * A property that is not typed as a value class is read through the JVM member kotlin-reflect calls to read it, its
 * getter or, when it has none, its backing field, rather than through kotlin-reflect, which does more work on every
 * read. The result is the one kotlin-reflect returns. A property whose getter or backing field is static or takes
 * parameters, or is declared by a value class or by a class in a named module, is still read through kotlin-reflect.
 *
 * A property typed as a value class is read the way kotlin-reflect reads it: from its JVM representation, boxed into
 * the value class through the `box-impl` method the Kotlin compiler generates where needed. It deviates where
 * kotlin-reflect fails or is wrong, notably:
 * - a nullable value class property holding `null` whose JVM representation is unboxed is read as `null`, where
 *   kotlin-reflect returns a value class wrapping `null`;
 * - a value class that is not public, such as a private nested or file-private one, is boxed through its `box-impl`
 *   method made accessible, where kotlin-reflect fails; when it cannot be made accessible, no property is returned;
 * - a property inherited from a generic supertype, whose JVM member holds the boxed value, is read as is, where
 *   kotlin-reflect boxes it a second time or fails;
 * - a nullable value class over a value class over a nullable type is read, where kotlin-reflect throws.
 *
 * An exception thrown by the getter of a property is rethrown as is, not wrapped in an
 * [InvocationTargetException].
 *
 * @author Jan Galinski
 * @since 5.1.0
 */
class KotlinReflectPropertyAccessStrategy : PropertyAccessStrategy() {
    companion object {
        @JvmStatic
        fun <T : Any?> kProperty(targetClass: Class<out T>?, property: String): KProperty1<out T, *>? =
            if (targetClass != null && targetClass.isKotlinClass()) {
                targetClass.kotlin.memberProperties.singleOrNull { it.name == property }
            } else {
                null
            }

        data class KotlinReflectProperty<T : Any>(val kProperty: KProperty1<out T, *>) : Property<T> {

            /**
             * Holds the reader of the property, or `null` when kotlin-reflect reads it. See [readingOf]. It is
             * determined on first use unless it is given on construction, as [KotlinReflectPropertyAccessStrategy]
             * does, and a [copy] determines it again on first use. A single volatile reference to an immutable holder
             * lets racing threads only ever see a determined reader.
             */
            @Volatile
            private var reader: PropertyReader? = null

            private constructor(
                kProperty: KProperty1<out T, *>,
                reader: ((Any) -> Any?)?
            ) : this(kProperty) {
                this.reader = PropertyReader(reader)
            }

            @Suppress("UNCHECKED_CAST")
            override fun <V : Any> getValue(target: T): V? {
                val holder = reader
                    ?: PropertyReader((readingOf(kProperty) as? PropertyReading.Reader)?.read)
                        .also { reader = it }
                val read = holder.read
                if (read != null) {
                    return read(target) as V?
                }
                return unwrapInvocationTarget { kProperty.call(target) } as V?
            }

            /**
             * An immutable holder of the reader of the property, `null` when kotlin-reflect reads it.
             */
            private class PropertyReader(val read: ((Any) -> Any?)?)

            companion object {

                /**
                 * Creates a property for the given [kProperty] with its [reader] already determined.
                 */
                @JvmSynthetic
                internal fun <T : Any> withReader(
                    kProperty: KProperty1<out T, *>,
                    reader: ((Any) -> Any?)?
                ): KotlinReflectProperty<T> = KotlinReflectProperty(kProperty, reader)
            }
        }
    }

    // needs increased priority to be able to override the default property access strategy
    override fun getPriority(): Int = 1000

    override fun <T : Any> propertyFor(
        targetClass: Class<out T>,
        property: String
    ): Property<T>? = try {
        kProperty(targetClass, property)
            ?.takeIf { it.isReadable() }
            ?.let { kProperty ->
                when (val reading = readingOf(kProperty)) {
                    PropertyReading.Unreadable -> null
                    PropertyReading.ThroughKotlinReflect ->
                        KotlinReflectProperty.withReader(kProperty, null)
                    is PropertyReading.Reader ->
                        KotlinReflectProperty.withReader(kProperty, reading.read)
                }
            }
    } catch (e: Error) {
        // kotlin-reflect raises an internal error for members it cannot map, such as a private property of an object,
        // which should not fail the caller
        if (e.javaClass.name != KOTLIN_REFLECTION_INTERNAL_ERROR) {
            throw e
        }
        null
    }

    /**
     * Tells whether this property can be read, making it accessible when the JVM member that reads it (its getter or,
     * when it has none, its backing field) or the class declaring that member is not public, or the package of that
     * class is not exported to this module. kotlin-reflect makes the property accessible and, in a named module, reads
     * most properties itself, so there the package must also be exported or opened to `kotlin.reflect`; otherwise the
     * property fails when read.
     *
     * The export check and the failure to make a property accessible only apply to classes in named modules.
     *
     * @return `true` when the property can be read, `false` when it cannot be made accessible, for example because its
     * class is in a named module that does not open its package
     */
    private fun KProperty1<*, *>.isReadable(): Boolean {
        val member = javaGetter ?: javaField
        if (member != null
            && Modifier.isPublic(member.modifiers)
            && Modifier.isPublic(member.declaringClass.modifiers)
            && member.declaringClass.isExportedTo(KotlinReflectPropertyAccessStrategy::class.java.module)
        ) {
            return true
        }
        return try {
            isAccessible = true
            true
        } catch (_: RuntimeException) {
            false
        }
    }
}

/**
 * The name of the internal error kotlin-reflect throws when it cannot inspect a class.
 */
private const val KOTLIN_REFLECTION_INTERNAL_ERROR = "kotlin.reflect.jvm.internal.KotlinReflectionInternalError"

/**
 * Tells whether the package of this class is exported to the given [module], so its public members can be accessed.
 */
private fun Class<*>.isExportedTo(module: Module): Boolean = this.module.isExported(packageName, module)

/**
 * How a property is read.
 */
private sealed interface PropertyReading {

    /**
     * The property is read through kotlin-reflect, which returns the same value.
     */
    data object ThroughKotlinReflect : PropertyReading

    /**
     * The property cannot be read, because the `box-impl` method of its value class cannot be made accessible.
     */
    data object Unreadable : PropertyReading

    /**
     * The property is read from its JVM representation by the given [read] function.
     */
    class Reader(val read: (Any) -> Any?) : PropertyReading
}

/**
 * The static `box-impl` method of a value class, made accessible when this module cannot access it as is. A success
 * holding `null` means the class has no `box-impl` method, and a failure means it has one that cannot be made
 * accessible, for example because the value class is in a named module that does not open its package. Such a
 * failure only occurs in named modules.
 */
private val BOX_IMPL = object : ClassValue<Result<Method?>>() {
    override fun computeValue(type: Class<*>): Result<Method?> {
        val boxImpl = type.declaredMethods.singleOrNull {
            it.name == "box-impl" && Modifier.isStatic(it.modifiers) && it.parameterCount == 1
        } ?: return Result.success(null)
        if (boxImpl.canAccess(null) || boxImpl.trySetAccessible()) {
            return Result.success(boxImpl)
        }
        return Result.failure(IllegalAccessException("Cannot access $boxImpl"))
    }
}

/**
 * Tells how the given [kProperty] is read.
 *
 * A property that is not typed as a value class is read by the reader [memberReaderOf] returns for it, or through
 * kotlin-reflect when it returns none.
 *
 * kotlin-reflect reads a value class property by reading its JVM representation, through the getter or, when there is
 * none, the backing field, and boxing it through the static `box-impl` method of the value class when that member holds
 * the unboxed representation. This function does the same, deviating where kotlin-reflect fails or is wrong, as listed
 * on [KotlinReflectPropertyAccessStrategy].
 *
 * The value read from the member is returned as is, without boxing, when the member holds boxed values, as decided by
 * [holdsBoxedValue]. Otherwise it is boxed, also when it is `null` for a property that is not nullable, as for a value
 * class over a nullable type wrapping `null`, while a `null` of a nullable property is read as `null`.
 *
 * As in kotlin-reflect, reading a value class property whose getter or backing field is not accessible, such as one
 * created through the public constructor of [KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty],
 * fails with an [IllegalCallableAccessException], and an exception thrown by the getter is rethrown as is. The call of
 * the `box-impl` method needs no such conversion, because [BOX_IMPL] only returns a `box-impl` method this module can
 * access.
 *
 * @return [PropertyReading.ThroughKotlinReflect] when the property is not typed as a value class and
 * [memberReaderOf] returns no reader for it, or is typed as a value class and has neither a getter nor a backing
 * field, [PropertyReading.Unreadable] when the `box-impl` method it needs cannot be made accessible, and a
 * [PropertyReading.Reader] otherwise
 */
private fun readingOf(kProperty: KProperty1<*, *>): PropertyReading {
    val returnType = kProperty.returnType
    val valueClass = (returnType.classifier as? KClass<*>)?.takeIf { it.isValue }?.java
    if (valueClass == null) {
        val read = memberReaderOf(kProperty) ?: return PropertyReading.ThroughKotlinReflect
        return PropertyReading.Reader(read)
    }
    val getter = kProperty.javaGetter
    val field = kProperty.javaField
    val rawReader: (Any) -> Any? = when {
        getter != null -> { target -> unwrapInvocationTarget { callableAccess { getter.invoke(target) } } }
        field != null -> { target -> callableAccess { field.get(target) } }
        else -> return PropertyReading.ThroughKotlinReflect
    }
    if (holdsBoxedValue(getter ?: field!!, valueClass)) {
        return PropertyReading.Reader(rawReader)
    }
    val boxImpl = BOX_IMPL.get(valueClass).getOrElse { return PropertyReading.Unreadable }
        ?: return PropertyReading.ThroughKotlinReflect
    val nullable = returnType.isMarkedNullable
    return PropertyReading.Reader { target ->
        val raw = rawReader(target)
        if (raw == null && nullable) null else unwrapInvocationTarget { boxImpl.invoke(null, raw) }
    }
}

/**
 * Returns the reader of the given [kProperty], which is not typed as a value class, that reads the JVM member
 * kotlin-reflect calls to read it: its getter or, when it has none, its backing field. It returns what kotlin-reflect
 * returns, rethrowing an exception the getter throws as is, an [IllegalAccessException] included, and failing with an
 * [IllegalCallableAccessException] only when the access check of the member fails, without the work kotlin-reflect
 * does on every call.
 *
 * @return the reader, or `null` when the property is read through kotlin-reflect: when it has neither a getter nor a
 * backing field, or when that member is static or takes parameters, or is declared by a value class, for which
 * kotlin-reflect adapts the call, or by a class in a named module, where kotlin-reflect may be granted other access
 * than this module
 */
private fun memberReaderOf(kProperty: KProperty1<*, *>): ((Any) -> Any?)? {
    val getter = kProperty.javaGetter
    if (getter != null) {
        if (!isPlainInstanceMember(getter) || getter.parameterCount != 0) {
            return null
        }
        return { target -> unwrapInvocationTarget { callableAccess { getter.invoke(target) } } }
    }
    val field = kProperty.javaField
    if (field == null || !isPlainInstanceMember(field)) {
        return null
    }
    return { target -> callableAccess { field.get(target) } }
}

/**
 * Tells whether the given [member] is an instance member of a class that is not a value class and is in an unnamed
 * module, so reading it directly passes the same access checks as kotlin-reflect reading it.
 */
private fun isPlainInstanceMember(member: Member): Boolean =
    !Modifier.isStatic(member.modifiers)
            && !member.declaringClass.module.isNamed
            && !member.declaringClass.kotlin.isValue

/**
 * Runs the given [read] of a getter or backing field, failing with an [IllegalCallableAccessException] rather than an
 * [IllegalAccessException] when the access check of that member fails, as kotlin-reflect does. It runs innermost,
 * inside [unwrapInvocationTarget], so it only converts the failure of the access check itself: an exception the getter
 * throws, an [IllegalAccessException] included, reaches it wrapped in an [InvocationTargetException] and is rethrown
 * as is by [unwrapInvocationTarget].
 */
private inline fun <R> callableAccess(read: () -> R): R =
    try {
        read()
    } catch (e: IllegalAccessException) {
        throw IllegalCallableAccessException(e)
    }

/**
 * Tells whether the given JVM [member] holds instances of the given [valueClass] rather than its unboxed
 * representation: when it is declared with the value class itself, or typed as a type variable, as for a member of a
 * generic supertype. A bridge method decides by the supertype method whose erased signature it implements: a bridge
 * implementing a generic getter returns boxed values, while the forwarders Kotlin generates to interface default
 * getters, which it also marks as bridges, return the same unboxed representation as the getter they forward to.
 */
private fun holdsBoxedValue(member: Member, valueClass: Class<*>): Boolean = when (member) {
    is Method -> member.returnType == valueClass
            || member.genericReturnType is TypeVariable<*>
            || member.isBridge && implementedMethodOf(member).let { it == null || holdsBoxedValue(it, valueClass) }
    is Field -> member.type == valueClass || member.genericType is TypeVariable<*>
    else -> false
}

/**
 * Returns the method of a supertype whose erased signature the given [bridge] method implements: a non-private,
 * non-static method of the same name and return type without parameters that is not a bridge itself, or `null` when
 * there is none. The bridge itself delegates to a method of its own class.
 */
private fun implementedMethodOf(bridge: Method): Method? =
    supertypesOf(bridge.declaringClass)
        .flatMap { it.declaredMethods.asSequence() }
        .firstOrNull {
            it.name == bridge.name
                    && it.parameterCount == 0
                    && !it.isBridge
                    && it.returnType == bridge.returnType
                    && !Modifier.isPrivate(it.modifiers)
                    && !Modifier.isStatic(it.modifiers)
        }

/**
 * Returns all superclasses and superinterfaces of the given [type], each once, nearest first per branch.
 */
private fun supertypesOf(type: Class<*>): Sequence<Class<*>> =
    (sequenceOf(type.superclass) + type.interfaces.asSequence())
        .filterNotNull()
        .flatMap { sequenceOf(it) + supertypesOf(it) }
        .distinct()

/**
 * Runs the given [read], rethrowing the exception of a getter rather than the [InvocationTargetException] wrapping it.
 */
private inline fun <R> unwrapInvocationTarget(read: () -> R): R =
    try {
        read()
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }
