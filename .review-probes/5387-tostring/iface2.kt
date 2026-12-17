interface Labelled2 { override fun toString(): String }
@JvmInline value class L(val v: String) : Labelled2
fun main() { println(L("x").toString()) }
