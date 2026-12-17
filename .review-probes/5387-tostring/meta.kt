import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.kind
import kotlin.metadata.KmClass

fun kindOf(c: Class<*>): String {
    val m = c.getAnnotation(Metadata::class.java)
    val km = (KotlinClassMetadata.readStrict(m) as KotlinClassMetadata.Class).kmClass
    return km.functions.filter { it.name == "toString" }.joinToString { it.kind.toString() }.ifEmpty { "<absent>" }
}

fun main() {
    listOf(NoOverride::class.java, WithOverride::class.java, GenericNo::class.java, GenericWith::class.java,
        NestedNo::class.java, NestedWith::class.java, AbstractInIface::class.java, SameTextOverride::class.java,
        OverrideViaSuper::class.java, Outer.Inner::class.java, UInt::class.java)
        .forEach { println("PROBE| ${it.simpleName} | kotlin-metadata-jvm toString kind = ${kindOf(it)}") }
}
