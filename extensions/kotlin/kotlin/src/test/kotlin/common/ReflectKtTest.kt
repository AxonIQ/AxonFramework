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

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.axonframework.extension.kotlin.ExampleQuery
import org.axonframework.extension.kotlin.common.fixture.WithoutBoxMethod
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import java.lang.reflect.Member
import java.util.stream.Stream
import kotlin.reflect.KFunction
import kotlin.reflect.jvm.javaField
import kotlin.reflect.jvm.javaGetter
import kotlin.reflect.jvm.javaMethod

private fun topLevelFunction() = Unit

private fun String.topLevelExtensionFunction() = this.length

@JvmInline
private value class SeatNumber(val value: Int)

@JvmInline
private value class SeatRow(val letter: String)

/** The getters of its value class properties share their JVM name. */
private class Seats(
    @get:JvmName("shared") val number: SeatNumber,
    @get:JvmName("shared") val row: SeatRow,
    val previous: SeatNumber?,
    val code: String,
) {
    val reserved: SeatNumber by lazy { number }

    fun next() = SeatNumber(number.value + 1)
}

/** Its properties make the lookup by getter skip a type parameter and a private property without a getter. */
private class Reservation<T>(val customer: T, private val secret: SeatNumber) {
    val seat: SeatNumber
        get() = secret
}

/** The getter of its property has the same JVM name and return type as the one of its companion object. */
private class Waitlist(val size: Int) {
    companion object {
        @get:JvmName("getSize")
        val limit = SeatNumber(10)
    }
}

private class BoxlessHolder(val value: WithoutBoxMethod)

class ReflectKtTest {
    companion object {
        @JvmStatic
        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        fun `verify isKotlinClass`(): Stream<Arguments> = Stream.of(
            arguments(ExampleQuery::class.java, true),
            arguments(ByteArray::class.java, true),
            arguments(IntArray::class.java, true),
            arguments(Integer::class.java, false),
            arguments(String::class.java, false),
            arguments(java.util.UUID::class.java, false),
        )

        @JvmStatic
        fun `verify isTopLevel`(): Stream<Arguments> = Stream.of(
            arguments(::topLevelFunction, true),
            arguments(ExampleQuery::copy, false),
            arguments(String::topLevelExtensionFunction, false),
        )

        @JvmStatic
        fun `verify boxMethod`(): Stream<Arguments> = Stream.of(
            arguments(Seats::number.javaField, SeatNumber::class.java),
            arguments(Seats::number.javaGetter, SeatNumber::class.java),
            arguments(Seats::row.javaGetter, SeatRow::class.java),
            arguments(Seats::next.javaMethod, SeatNumber::class.java),
            arguments(Seats::previous.javaField, null),
            arguments(Seats::reserved.javaField, null),
            arguments(Seats::code.javaField, null),
            arguments(Seats::code.javaGetter, null),
            arguments(Seats::toString.javaMethod, null),
            arguments(Reservation<*>::seat.javaGetter, SeatNumber::class.java),
            arguments(Reservation<*>::customer.javaGetter, null),
            arguments(Waitlist::size.javaGetter, null),
            arguments(Seats::class.java.declaredConstructors.first(), null),
        )

        @JvmStatic
        fun `verify mangledPart`(): Stream<Arguments> = Stream.of(
            arguments(Seats::next.javaMethod, true),
            arguments(Seats::reserved.javaGetter, true),
            arguments(Seats::number.javaGetter, false),
            arguments(Seats::number.javaField, false),
            arguments(Seats::code.javaGetter, false),
        )
    }

    @ParameterizedTest
    @MethodSource
    fun `verify isKotlinClass`(klass: Class<*>, expected: Boolean) {
        assertThat(klass.isKotlinClass()).isEqualTo(expected)
    }

    @ParameterizedTest
    @MethodSource
    fun `verify isTopLevel`(function: KFunction<*>, expected: Boolean) {
        assertThat(function.isTopLevel()).isEqualTo(expected)
    }

    @ParameterizedTest
    @MethodSource
    fun `verify boxMethod`(member: Member, expected: Class<*>?) {
        assertThat(member.boxMethod()?.returnType).isEqualTo(expected)
    }

    @Test
    fun `boxMethod reports a value class without box method`() {
        // given
        val member = checkNotNull(BoxlessHolder::value.javaField)

        // when/then
        assertThatThrownBy { member.boxMethod() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("[${WithoutBoxMethod::class.java.name}] has no [box-impl] method")
    }

    @ParameterizedTest
    @MethodSource
    fun `verify mangledPart`(member: Member, mangled: Boolean) {
        assertThat(member.mangledPart()).isEqualTo(if (mangled) "-" + member.name.substringAfter('-') else null)
    }

}
