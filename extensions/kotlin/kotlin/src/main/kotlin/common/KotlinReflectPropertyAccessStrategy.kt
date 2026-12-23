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
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.javaGetter

/**
 * Property access strategy that uses kotlin's [KProperty1] reflection to access properties instead
 * of java's [java.lang.reflect.Field]s.
 * This allows to access properties that are not backed by a field, such as properties of kotlin value classes
 * without additional configuration like `@get:JvmName("getId")`.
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

            @Suppress("UNCHECKED_CAST")
            override fun <V : Any> getValue(target: T): V? {
                val returnClass = kProperty.returnType.classifier as? KClass<*>
                val getter = if (returnClass?.isValue == true && kProperty.returnType.isMarkedNullable) {
                    accessibleJavaGetter(target)
                } else {
                    null
                }
                val value = if (getter != null) getter.invoke(target) else kProperty.call(target)

                if (value != null && returnClass?.isValue == true && !returnClass.isInstance(value)) {
                    val constructor = returnClass.primaryConstructor
                    if (constructor != null && constructor.parameters.size == 1) {
                        return constructor.call(value) as V
                    }
                }

                return value as V?
            }

            /**
             * Returns the JVM getter of this property when it can be called on the given target, or `null` otherwise.
             * kotlin-reflect boxes a `null` of a nullable value class property into the value class, so such a
             * property is read through its getter: it returns `null`, the unboxed value or the boxed value class, and
             * the value class is rebuilt from the unboxed value. A static getter, such as one of a `@JvmStatic`
             * property in an `object`, is checked without a receiver. A getter that cannot be accessed, or a property
             * without one, is left to kotlin-reflect, so it fails the same way as any other property.
             */
            private fun accessibleJavaGetter(target: T): Method? =
                kProperty.javaGetter?.takeIf { it.canAccess(if (Modifier.isStatic(it.modifiers)) null else target) }
        }
    }

    // needs increased priority to be able to override the default property access strategy
    override fun getPriority(): Int = 1000

    /**
     * Returns `null` when this strategy cannot resolve the property, because the class is not a Kotlin class or has
     * no single member property with the given name, so [PropertyAccessStrategy.getProperty] asks the next strategy.
     */
    override fun <T : Any> propertyFor(
        targetClass: Class<out T>,
        property: String
    ): Property<T>? = kProperty(targetClass, property)?.let { KotlinReflectProperty(it) }

}
