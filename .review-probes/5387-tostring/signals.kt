import java.util.UUID
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.KClass

interface Labelled2 { override fun toString(): String }
abstract class NotAllowedBase
@JvmInline value class NoOverride(val uuid: UUID)
@JvmInline value class WithOverride(val uuid: UUID) { override fun toString() = "course_$uuid" }
@JvmInline value class GenericNo<T>(val v: T)
@JvmInline value class GenericWith<T>(val v: T) { override fun toString() = "g_$v" }
@JvmInline value class NestedNo(val inner: NoOverride)
@JvmInline value class NestedWith(val inner: NoOverride) { override fun toString() = "n_$inner" }
@JvmInline value class AbstractInIface(val v: String) : Labelled2
@JvmInline value class SameTextOverride(val uuid: UUID) { override fun toString() = "SameTextOverride(uuid=$uuid)" }
@JvmInline value class OverrideViaSuper(val uuid: UUID) { override fun toString() = super.toString() }
class Outer { @JvmInline value class Inner(val s: String) }

fun signals(k: KClass<*>): String {
    val reflect = k.declaredMemberFunctions.any { it.name == "toString" && it.parameters.size == 1 }
    val d2 = k.java.getAnnotation(Metadata::class.java).data2.contains("toString")
    val jvm = k.java.declaredMethods.filter { it.name.startsWith("toString") }.map { it.name }.sorted()
    return "declaredMemberFunctions has toString=$reflect | Metadata.d2 has toString=$d2 | jvm=$jvm"
}

fun main() {
    val u = UUID.fromString("00000000-0000-0000-0000-000000000001")
    listOf<Pair<Any, KClass<*>>>(
        NoOverride(u) to NoOverride::class, WithOverride(u) to WithOverride::class,
        GenericNo("x") to GenericNo::class, GenericWith("x") to GenericWith::class,
        NestedNo(NoOverride(u)) to NestedNo::class, NestedWith(NoOverride(u)) to NestedWith::class,
        AbstractInIface("x") to AbstractInIface::class, SameTextOverride(u) to SameTextOverride::class,
        OverrideViaSuper(u) to OverrideViaSuper::class, Outer.Inner("i") to Outer.Inner::class,
        5u to UInt::class,
    ).forEach { (v, k) -> println("PROBE| ${k.simpleName} | toString=$v | ${signals(k)}") }
}
