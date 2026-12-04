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
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.axonframework.common.property.PropertyAccessStrategy
import org.axonframework.extension.kotlin.common.fixture.JavaGenericBase
import org.axonframework.extension.kotlin.common.fixture.JavaGetterBase
import org.axonframework.messaging.core.sequencing.PropertySequencingPolicy
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationTargetException
import java.util.AbstractMap
import java.util.UUID
import kotlin.reflect.full.IllegalCallableAccessException
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.isAccessible

class KotlinReflectPropertyAccessStrategyTest {

    @JvmInline
    value class PersonId(val value: Int)

    @JvmInline
    value class CourseId(val value: UUID)

    @JvmInline
    value class OuterId(val inner: CourseId)

    @JvmInline
    value class Wrapper<T>(val value: T)

    @JvmInline
    value class TypedId private constructor(val value: UUID) {
        companion object {
            fun of(value: UUID) = TypedId(value)
        }
    }

    @JvmInline
    value class TypedOuterId private constructor(val inner: TypedId) {
        companion object {
            fun of(inner: TypedId) = TypedOuterId(inner)
        }
    }

    @JvmInline
    value class Box<T : Any>(val value: T)

    class PrivateValueClassHolder(value: String?) {
        @JvmInline
        private value class SecretId(val value: String)

        private val id: SecretId = SecretId(value ?: "absent")
        private val optionalId: SecretId? = value?.let { SecretId(it) }
    }

    class FilePrivateValueClassHolder(value: String) {
        private val id: FilePrivateId = FilePrivateId(value)
    }

    @JvmInline
    value class OptId(val value: String?)

    @JvmInline
    value class OptInt(val value: Int?)

    @JvmInline
    value class OuterOpt(val inner: OptId)

    open class GenericBase<T>(val id: T)

    class CourseIdSub(id: CourseId) : GenericBase<CourseId>(id)

    class NullableCourseIdSub(id: CourseId?) : GenericBase<CourseId?>(id)

    class PersonIdSub(id: PersonId) : GenericBase<PersonId>(id)

    class BoxSub(id: Box<String>) : GenericBase<Box<String>>(id)

    open class TwoLevelBase<T>(id: T) : GenericBase<T>(id)

    class OptIdTwoLevelSub(id: OptId) : TwoLevelBase<OptId>(id)

    class JavaBaseSub(id: CourseId) : JavaGenericBase<CourseId>(id)

    class NullableJavaBaseSub(id: CourseId?) : JavaGenericBase<CourseId?>(id)

    class OptIdJavaBaseSub(id: OptId) : JavaGenericBase<OptId>(id)

    interface GenericDefault<T> {
        val value: T
        val id: T
            get() = value
    }

    class GenericDefaultImpl(override val value: CourseId) : GenericDefault<CourseId>

    open class PrivateGetterBase {
        @Suppress("unused")
        private val id: String
            get() = "base"
    }

    class PrivateGetterMix(override val value: CourseId) : PrivateGetterBase(), GenericDefault<CourseId>

    open class FunctionBase {
        fun getId(): String = "function"
    }

    class FunctionMix(override val value: CourseId) : FunctionBase(), GenericDefault<CourseId>

    class JavaGetterMix(override val value: CourseId) : JavaGetterBase(), GenericDefault<CourseId>

    open class AnyIdBase {
        open val id: Any = "any"
    }

    class CovariantCourseId(override val id: CourseId) : AnyIdBase()

    open class NullableOptIdBase {
        open val id: OptId? = null
    }

    class CovariantOptId(override val id: OptId) : NullableOptIdBase()

    abstract class AbstractIdBase<T> {
        abstract val id: T
    }

    class AbstractCourseId(override val id: CourseId) : AbstractIdBase<CourseId>()

    class AbstractBox(override val id: Box<String>) : AbstractIdBase<Box<String>>()

    class AbstractLongId(override val id: LongId) : AbstractIdBase<LongId>()

    interface ConcreteDefault {
        val id: CourseId
            get() = CourseId(UUID.fromString("00000000-0000-0000-0000-000000000007"))
    }

    class ConcreteDefaultImpl : ConcreteDefault

    @JvmInline
    value class LongId(val value: Long)

    @JvmInline
    value class Flag(val value: Boolean)

    /**
     * Holds a property of every public value class shape read in its JVM representation, to compare the strategy with
     * kotlin-reflect. It leaves out the shapes where kotlin-reflect fails or is wrong, which have tests of their own:
     * a nullable value class holding `null` with an unboxed representation, non-public value classes, properties
     * inherited from generic supertypes, and a nullable value class over a value class over a nullable type.
     */
    data class Shapes(
        val courseId: CourseId = CourseId(UUID.fromString("00000000-0000-0000-0000-000000000001")),
        val nullableCourseId: CourseId? = CourseId(UUID.fromString("00000000-0000-0000-0000-000000000002")),
        val personId: PersonId = PersonId(1),
        val nullablePersonId: PersonId? = PersonId(2),
        val nullPersonId: PersonId? = null,
        val outerId: OuterId = OuterId(CourseId(UUID.fromString("00000000-0000-0000-0000-000000000003"))),
        val nullableOuterId: OuterId? = OuterId(CourseId(UUID.fromString("00000000-0000-0000-0000-000000000004"))),
        val typedId: TypedId = TypedId.of(UUID.fromString("00000000-0000-0000-0000-000000000005")),
        val wrapper: Wrapper<String> = Wrapper("x"),
        val wrapperOfNull: Wrapper<String?> = Wrapper(null),
        val nullableWrapperOfNull: Wrapper<String?>? = Wrapper(null),
        val nullWrapper: Wrapper<String?>? = null,
        val box: Box<String> = Box("x"),
        val boxOfBox: Box<Box<String>> = Box(Box("x")),
        val nullableBoxOfBox: Box<Box<String>>? = Box(Box("x")),
        val optId: OptId = OptId(null),
        val nullableOptId: OptId? = OptId(null),
        val nullOptId: OptId? = null,
        val optInt: OptInt = OptInt(null),
        val nullableOptInt: OptInt? = OptInt(1),
        val outerOpt: OuterOpt = OuterOpt(OptId(null)),
        val nonNullOptInt: OptInt = OptInt(1),
        val longId: LongId = LongId(1L),
        val nullableLongId: LongId? = LongId(2L),
        val flag: Flag = Flag(true),
        val nullableFlag: Flag? = Flag(false),
        val intBox: Box<Int> = Box(1),
        val nullableIntBox: Box<Int>? = Box(2),
    )

    class InternalCourse(internal val name: String)

    object CourseCatalog {
        @Suppress("unused")
        private val id: CourseId = CourseId(UUID.fromString("00000000-0000-0000-0000-000000000008"))
    }

    class CountingCourse(private val courseId: CourseId?) {
        var reads = 0

        val id: CourseId?
            get() {
                reads++
                return courseId
            }
    }

    open class PlainBase {
        val baseName: String = "base"

        open val name: String = "base name"
    }

    /**
     * Holds a property of every shape that is not typed as a value class, read through its getter or backing field.
     */
    @Suppress("unused")
    class PlainCourse(private val secret: String, @JvmField val jvmField: String, val nullable: String?) : PlainBase() {
        override val name: String = "course name"

        val computed: String
            get() = "computed $secret"

        private val privateComputed: String
            get() = "private computed $secret"

        internal val internalName: String = "internal"

        val number: Int = 7

        lateinit var initialized: String

        private lateinit var privateInitialized: String

        private lateinit var privateUninitialized: String

        fun initialize(): PlainCourse = apply {
            initialized = "initialized"
            privateInitialized = "private initialized"
        }
    }

    class UninitializedCourse {
        lateinit var name: String
    }

    class JavaFieldSub(id: String) : JavaGenericBase<String>(id)

    class InaccessibleCourse(@Suppress("unused") private val secret: String)

    class IllegalAccessGetterCourse {
        val name: String
            get() = throw IllegalAccessException("Test exception")
    }

    class IllegalAccessGetterValueClassCourse {
        val id: CourseId
            get() = throw IllegalAccessException("Test exception")
    }

    /**
     * Holds a value class property that only has a private backing field. Used by one test only, because kotlin-reflect
     * caches the JVM members of a property, so making it accessible elsewhere would make that test pass vacuously.
     */
    class InaccessibleValueClassFieldCourse(@Suppress("unused") private val id: CourseId)

    /**
     * Holds a value class property with a private getter. Used by one test only, for the reason given on
     * [InaccessibleValueClassFieldCourse].
     */
    class InaccessibleValueClassGetterCourse(private val courseId: CourseId) {
        @Suppress("unused")
        private val id: CourseId
            get() = courseId
    }

    open class ReflectionFrameBase {
        open val inherited: Boolean
            get() = readThroughKotlinReflect()
    }

    /**
     * Holds properties that are not value classes of every visibility, whose getters tell whether kotlin-reflect reads
     * them.
     */
    @Suppress("unused")
    class ReflectionFrameCourse : ReflectionFrameBase() {
        val publicRead: Boolean
            get() = readThroughKotlinReflect()

        private val privateRead: Boolean
            get() = readThroughKotlinReflect()

        internal val internalRead: Boolean
            get() = readThroughKotlinReflect()

        protected val protectedRead: Boolean
            get() = readThroughKotlinReflect()
    }

    @Test
    fun `access property from data class`() {
        data class Person(val id: Int, val name: String)

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "id")

        assertThat(property?.getValue<Int>(Person(42, "Douglas"))).isEqualTo(42)
    }

    @Test
    fun `access property from data class with value id`() {
        data class Person(val id: PersonId, val name: String)

        val person = Person(PersonId(42), "Douglas")

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "id")

        assertThat(property?.getValue<PersonId>(person)).isEqualTo(PersonId(42))
    }

    @Test
    fun `access private property from data class with value id`() {
        data class Person(private val id: PersonId)

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "id")

        assertThat(property?.getValue<PersonId>(Person(PersonId(42)))).isEqualTo(PersonId(42))
    }

    @Test
    fun `access nullable value id with primitive underlying type`() {
        // a nullable value class over a primitive is represented by the boxed value class on the JVM
        data class Person(val id: PersonId?)

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "id")

        assertThat(property?.getValue<PersonId>(Person(PersonId(42)))).isEqualTo(PersonId(42))
        assertThat(property?.getValue<PersonId>(Person(null))).isNull()
    }

    @Test
    fun `access nullable value id with reference underlying type`() {
        // a nullable value class over a non-null reference is represented by the underlying value on the JVM
        data class Course(val id: CourseId?)

        val uuid = UUID.randomUUID()

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThat(property?.getValue<CourseId>(Course(CourseId(uuid)))).isEqualTo(CourseId(uuid))
        assertThat(property?.getValue<CourseId>(Course(null))).isNull()
    }

    @Test
    fun `access private nullable value id with reference underlying type`() {
        // a private property has no getter, so its JVM representation is read from the backing field
        data class Course(private val id: CourseId?)

        val uuid = UUID.randomUUID()

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThat(property?.getValue<CourseId>(Course(CourseId(uuid)))).isEqualTo(CourseId(uuid))
        assertThat(property?.getValue<CourseId>(Course(null))).isNull()
    }

    @Test
    fun `rethrow exception of getter of nullable value class property`() {
        class Course {
            val id: CourseId?
                get() = throw IllegalStateException("Test exception")
        }

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThatThrownBy { property?.getValue<CourseId>(Course()) }
            .isExactlyInstanceOf(IllegalStateException::class.java)
            .hasMessage("Test exception")
    }

    @Test
    fun `rethrow exception of getter of property`() {
        class Course {
            val name: String
                get() = throw IllegalStateException("Test exception")
        }

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "name")

        assertThatThrownBy { property?.getValue<String>(Course()) }
            .isExactlyInstanceOf(IllegalStateException::class.java)
            .hasMessage("Test exception")
    }

    @Test
    fun `rethrow IllegalAccessException thrown by getter of property as is`() {
        val property = PropertyAccessStrategy.getProperty(IllegalAccessGetterCourse::class.java, "name")

        assertThat(property)
            .isInstanceOf(KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty::class.java)
        assertThatThrownBy { property?.getValue<String>(IllegalAccessGetterCourse()) }
            .isExactlyInstanceOf(IllegalAccessException::class.java)
            .hasMessage("Test exception")
        // kotlin-reflect only converts the failed access check of the getter, not an exception the getter throws
        val kProperty = IllegalAccessGetterCourse::class.memberProperties.single()
        assertThatThrownBy { kProperty.call(IllegalAccessGetterCourse()) }
            .isExactlyInstanceOf(InvocationTargetException::class.java)
            .cause()
            .isExactlyInstanceOf(IllegalAccessException::class.java)
            .hasMessage("Test exception")
    }

    @Test
    fun `rethrow IllegalAccessException thrown by getter of value class property as is`() {
        val property = PropertyAccessStrategy.getProperty(IllegalAccessGetterValueClassCourse::class.java, "id")

        assertThat(property)
            .isInstanceOf(KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty::class.java)
        assertThatThrownBy { property?.getValue<CourseId>(IllegalAccessGetterValueClassCourse()) }
            .isExactlyInstanceOf(IllegalAccessException::class.java)
            .hasMessage("Test exception")
        val kProperty = IllegalAccessGetterValueClassCourse::class.memberProperties.single()
        assertThatThrownBy { kProperty.call(IllegalAccessGetterValueClassCourse()) }
            .isExactlyInstanceOf(InvocationTargetException::class.java)
            .cause()
            .isExactlyInstanceOf(IllegalAccessException::class.java)
            .hasMessage("Test exception")
    }

    @Test
    fun `read properties that are not value classes the way kotlin-reflect reads them`() {
        val course = PlainCourse("secret", "field", null).initialize()
        val expected = mapOf(
            "baseName" to "base",
            "name" to "course name",
            "secret" to "secret",
            "jvmField" to "field",
            "nullable" to null,
            "computed" to "computed secret",
            "privateComputed" to "private computed secret",
            "internalName" to "internal",
            "number" to 7,
            "initialized" to "initialized",
            "privateInitialized" to "private initialized",
            "privateUninitialized" to null,
        )

        assertThat(PlainCourse::class.memberProperties.map { it.name })
            .containsExactlyInAnyOrderElementsOf(expected.keys)
        expected.forEach { (name, value) ->
            val property = PropertyAccessStrategy.getProperty(PlainCourse::class.java, name)
            val read = property?.getValue<Any>(course)

            val kProperty = PlainCourse::class.memberProperties.single { it.name == name }
            kProperty.isAccessible = true
            assertThat(read).describedAs(name).isEqualTo(value).isEqualTo(kProperty.call(course))
        }
    }

    @Test
    fun `read properties that are not value classes without kotlin-reflect`() {
        val names = listOf("publicRead", "privateRead", "internalRead", "protectedRead", "inherited")
        assertThat(ReflectionFrameCourse::class.memberProperties.map { it.name })
            .containsExactlyInAnyOrderElementsOf(names)

        names.forEach { name ->
            val property = PropertyAccessStrategy.getProperty(ReflectionFrameCourse::class.java, name)

            assertThat(property)
                .isInstanceOf(KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty::class.java)
            assertThat(property?.getValue<Boolean>(ReflectionFrameCourse())).describedAs(name).isFalse()
        }
        val publicRead = ReflectionFrameCourse::class.memberProperties.single { it.name == "publicRead" }
        assertThat(
            KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty(publicRead)
                .getValue<Boolean>(ReflectionFrameCourse())
        ).isFalse()
        // the control: the same getters tell when kotlin-reflect reads them
        ReflectionFrameCourse::class.memberProperties.forEach { kProperty ->
            kProperty.isAccessible = true
            assertThat(kProperty.call(ReflectionFrameCourse())).describedAs(kProperty.name).isEqualTo(true)
        }
    }

    @Test
    fun `rethrow exception of private getter of property`() {
        class Course {
            @Suppress("unused")
            private val name: String
                get() = throw IllegalStateException("Test exception")
        }

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "name")

        assertThatThrownBy { property?.getValue<String>(Course()) }
            .isExactlyInstanceOf(IllegalStateException::class.java)
            .hasMessage("Test exception")
    }

    @Test
    fun `rethrow exception of getter of uninitialized lateinit property`() {
        val property = PropertyAccessStrategy.getProperty(UninitializedCourse::class.java, "name")

        assertThatThrownBy { property?.getValue<String>(UninitializedCourse()) }
            .isExactlyInstanceOf(UninitializedPropertyAccessException::class.java)
    }

    @Test
    fun `access property inherited from java superclass`() {
        val property = PropertyAccessStrategy.getProperty(JavaFieldSub::class.java, "id")

        assertThat(property).isInstanceOf(KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty::class.java)
        assertThat(property?.getValue<String>(JavaFieldSub("java"))).isEqualTo("java")
    }

    @Test
    fun `fail like kotlin-reflect to read inaccessible property created through public constructor`() {
        val kProperty = InaccessibleCourse::class.memberProperties.single()
        val property = KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty(kProperty)

        assertThatThrownBy { property.getValue<String>(InaccessibleCourse("secret")) }
            .isExactlyInstanceOf(IllegalCallableAccessException::class.java)
    }

    @Test
    fun `fail like kotlin-reflect to read inaccessible value class property created through public constructor`() {
        val courseId = CourseId(UUID.randomUUID())
        val fieldProperty = InaccessibleValueClassFieldCourse::class.memberProperties.single()
        val getterProperty = InaccessibleValueClassGetterCourse::class.memberProperties.single { it.name == "id" }

        assertThatThrownBy {
            KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty(fieldProperty)
                .getValue<CourseId>(InaccessibleValueClassFieldCourse(courseId))
        }.isExactlyInstanceOf(IllegalCallableAccessException::class.java)
        assertThatThrownBy { fieldProperty.call(InaccessibleValueClassFieldCourse(courseId)) }
            .isExactlyInstanceOf(IllegalCallableAccessException::class.java)
        assertThatThrownBy {
            KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty(getterProperty)
                .getValue<CourseId>(InaccessibleValueClassGetterCourse(courseId))
        }.isExactlyInstanceOf(IllegalCallableAccessException::class.java)
        assertThatThrownBy { getterProperty.call(InaccessibleValueClassGetterCourse(courseId)) }
            .isExactlyInstanceOf(IllegalCallableAccessException::class.java)
    }

    @Test
    fun `read non-null nullable value class property once`() {
        val courseId = CourseId(UUID.randomUUID())
        val course = CountingCourse(courseId)

        val property = PropertyAccessStrategy.getProperty(CountingCourse::class.java, "id")
        val value = property?.getValue<CourseId>(course)

        assertThat(course.reads).isEqualTo(1)
        assertThat(value).isEqualTo(courseId)
    }

    @Test
    fun `access internal property of public class without making it accessible`() {
        // the public JVM getter of an internal property is readable as is, so its private backing field is left alone
        val course = InternalCourse("Kotlin")

        val property = PropertyAccessStrategy.getProperty(InternalCourse::class.java, "name")

        assertThat(property?.getValue<String>(course)).isEqualTo("Kotlin")
        val kProperty = (property as KotlinReflectPropertyAccessStrategy.Companion.KotlinReflectProperty<*>).kProperty
        assertThat(kProperty.isAccessible).isFalse()
    }

    @Test
    fun `access nullable value class with private constructor`() {
        // a regression guard: boxing must not depend on the visibility of the primary constructor
        data class Course(val id: TypedId?)

        val typedId = TypedId.of(UUID.randomUUID())

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThat(property?.getValue<TypedId>(Course(typedId))).isEqualTo(typedId)
        assertThat(property?.getValue<TypedId>(Course(null))).isNull()
    }

    @Test
    fun `access nullable nested value class with private constructors`() {
        // a regression guard: boxing must not depend on the visibility of the primary constructor
        data class Course(val id: TypedOuterId?)

        val outerId = TypedOuterId.of(TypedId.of(UUID.randomUUID()))

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThat(property?.getValue<TypedOuterId>(Course(outerId))).isEqualTo(outerId)
        assertThat(property?.getValue<TypedOuterId>(Course(null))).isNull()
    }

    @Test
    fun `access property typed as private value class`() {
        // kotlin-reflect cannot box a value class that is not accessible, so the strategy boxes it itself
        val property = PropertyAccessStrategy.getProperty(PrivateValueClassHolder::class.java, "id")

        assertThat(property?.getValue<Any>(PrivateValueClassHolder("x")).toString()).isEqualTo("SecretId(value=x)")
    }

    @Test
    fun `access nullable property typed as private value class`() {
        val property = PropertyAccessStrategy.getProperty(PrivateValueClassHolder::class.java, "optionalId")

        assertThat(property?.getValue<Any>(PrivateValueClassHolder("x")).toString()).isEqualTo("SecretId(value=x)")
        assertThat(property?.getValue<Any>(PrivateValueClassHolder(null))).isNull()
    }

    @Test
    fun `access property typed as file-private value class`() {
        val property = PropertyAccessStrategy.getProperty(FilePrivateValueClassHolder::class.java, "id")

        assertThat(property?.getValue<Any>(FilePrivateValueClassHolder("x")).toString())
            .isEqualTo("FilePrivateId(value=x)")
    }

    @Test
    fun `access generic value class wrapping value class`() {
        data class Course(val id: Box<Box<String>>)

        val id = Box(Box("x"))

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThat(property?.getValue<Box<Box<String>>>(Course(id))).isEqualTo(id)
    }

    @Test
    fun `access nullable generic value class wrapping value class`() {
        data class Course(val id: Box<Box<String>>?)

        val id = Box(Box("x"))

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThat(property?.getValue<Box<Box<String>>>(Course(id))).isEqualTo(id)
        assertThat(property?.getValue<Box<Box<String>>>(Course(null))).isNull()
    }

    @Test
    fun `read value class properties the way kotlin-reflect reads them`() {
        val shapes = Shapes()

        Shapes::class.memberProperties.forEach { kProperty ->
            kProperty.isAccessible = true
            val expected = kProperty.call(shapes)

            val property = PropertyAccessStrategy.getProperty(Shapes::class.java, kProperty.name)

            assertThat(property?.getValue<Any>(shapes)).describedAs(kProperty.name).isEqualTo(expected)
        }
    }

    @Test
    fun `read inherited value class properties the way kotlin-reflect reads them where it works`() {
        listOf(
            ConcreteDefaultImpl(),
            OptIdJavaBaseSub(OptId(null)),
            CovariantCourseId(CourseId(UUID.randomUUID())),
            CovariantOptId(OptId(null)),
            CovariantOptId(OptId("x")),
            AbstractCourseId(CourseId(UUID.randomUUID())),
            AbstractBox(Box("x")),
            AbstractLongId(LongId(1L)),
        ).forEach { target ->
            val kProperty = target::class.memberProperties.single { it.name == "id" }
            kProperty.isAccessible = true
            val expected = kProperty.call(target)

            assertThat(idOf(target)).describedAs(target.javaClass.simpleName).isEqualTo(expected)
        }
    }

    @Test
    fun `access value class property inherited from java generic superclass`() {
        // the field of the Java superclass is erased, so it holds the boxed value class
        val courseId = CourseId(UUID.randomUUID())

        assertThat(idOf(JavaBaseSub(courseId))).isEqualTo(courseId)
        assertThat(idOf(NullableJavaBaseSub(courseId))).isEqualTo(courseId)
        assertThat(idOf(NullableJavaBaseSub(null))).isNull()
    }

    @Test
    fun `access value class property of generic interface default getter`() {
        // the class implements the getter through a bridge method returning the boxed value class
        val courseId = CourseId(UUID.randomUUID())

        assertThat(idOf(GenericDefaultImpl(courseId))).isEqualTo(courseId)
    }

    @Test
    fun `access value class property of generic interface default getter next to unrelated getter of superclass`() {
        // the bridge is decided by the interface getter it implements, not by a same-named method of the superclass
        val courseId = CourseId(UUID.randomUUID())

        assertThat(idOf(PrivateGetterMix(courseId))).isEqualTo(courseId)
        assertThat(idOf(FunctionMix(courseId))).isEqualTo(courseId)
        assertThat(idOf(JavaGetterMix(courseId))).isEqualTo(courseId)
    }

    @Test
    fun `access non-null value class over nullable type wrapping null`() {
        data class Course(
            val optId: OptId,
            val optInt: OptInt,
            val wrapper: Wrapper<String?>,
            val outerOpt: OuterOpt,
        )

        val course = Course(OptId(null), OptInt(null), Wrapper(null), OuterOpt(OptId(null)))

        assertThat(PropertyAccessStrategy.getProperty(Course::class.java, "optId")?.getValue<OptId>(course))
            .isEqualTo(OptId(null))
        assertThat(PropertyAccessStrategy.getProperty(Course::class.java, "optInt")?.getValue<OptInt>(course))
            .isEqualTo(OptInt(null))
        assertThat(PropertyAccessStrategy.getProperty(Course::class.java, "wrapper")?.getValue<Any>(course))
            .isEqualTo(Wrapper(null))
        assertThat(PropertyAccessStrategy.getProperty(Course::class.java, "outerOpt")?.getValue<OuterOpt>(course))
            .isEqualTo(OuterOpt(OptId(null)))
    }

    @Test
    fun `access value class property inherited from generic superclass`() {
        // the getter of the generic superclass is erased, so it returns the boxed value class
        val courseId = CourseId(UUID.randomUUID())

        assertThat(idOf(CourseIdSub(courseId))).isEqualTo(courseId)
        assertThat(idOf(NullableCourseIdSub(courseId))).isEqualTo(courseId)
        assertThat(idOf(NullableCourseIdSub(null))).isNull()
        assertThat(idOf(PersonIdSub(PersonId(1)))).isEqualTo(PersonId(1))
        assertThat(idOf(BoxSub(Box("x")))).isEqualTo(Box("x"))
        assertThat(idOf(OptIdTwoLevelSub(OptId(null)))).isEqualTo(OptId(null))
    }

    private fun idOf(target: Any): Any? =
        PropertyAccessStrategy.getProperty(target.javaClass, "id")?.getValue<Any>(target)

    @Test
    fun `fall back to other strategies when kotlin-reflect cannot map the property`() {
        // kotlin-reflect fails internally on a private property of an object
        val property = PropertyAccessStrategy.getProperty(CourseCatalog::class.java, "id")

        assertThat(property).isNull()
    }

    @Test
    fun `access nullable nested value class`() {
        data class Course(val id: OuterId?)

        val uuid = UUID.randomUUID()

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "id")

        assertThat(property?.getValue<OuterId>(Course(OuterId(CourseId(uuid))))).isEqualTo(OuterId(CourseId(uuid)))
        assertThat(property?.getValue<OuterId>(Course(null))).isNull()
    }

    @Test
    fun `access nullable generic value class wrapping null`() {
        // a value class with a nullable underlying value stays boxed on the JVM, so it may legitimately wrap null
        data class Course(val name: Wrapper<String?>?)

        val property = PropertyAccessStrategy.getProperty(Course::class.java, "name")

        assertThat(property?.getValue<Wrapper<String?>>(Course(Wrapper(null)))).isEqualTo(Wrapper(null))
        assertThat(property?.getValue<Wrapper<String?>>(Course(null))).isNull()
    }

    @Test
    fun `access null property from data class`() {
        data class Person(val name: String?)

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "name")

        assertThat(property?.getValue<String>(Person(null))).isNull()
    }

    @Test
    fun `fall back to other strategies for unknown property of kotlin class`() {
        data class Person(val id: Int)

        val property = PropertyAccessStrategy.getProperty(Person::class.java, "name")

        assertThat(property).isNull()
    }

    @Test
    fun `fall back to other strategies for java class`() {
        val entry = AbstractMap.SimpleEntry("key", "value")

        val property = PropertyAccessStrategy.getProperty(AbstractMap.SimpleEntry::class.java, "key")

        assertThat(property?.getValue<String>(entry)).isEqualTo("key")
    }

    @Test
    fun `property sequencing policy accepts java class`() {
        // the policy resolves its property on construction, through all property access strategies
        assertThatCode {
            PropertySequencingPolicy<AbstractMap.SimpleEntry<*, *>, Any>(AbstractMap.SimpleEntry::class.java, "key")
        }.doesNotThrowAnyException()
    }
}

@JvmInline
private value class FilePrivateId(val value: String)

/**
 * Tells whether kotlin-reflect reads the property whose getter calls this function.
 */
private fun readThroughKotlinReflect(): Boolean =
    Throwable().stackTrace.any { it.className.startsWith("kotlin.reflect.jvm.internal") }
