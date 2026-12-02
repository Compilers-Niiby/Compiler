package team.niiby.compiler.generator

import team.niiby.compiler.analyzer.NO_VALUE_TYPE
import team.niiby.compiler.analyzer.STRING_VALUE_TYPE
import team.niiby.compiler.parser.MethodDeclaration
import team.niiby.compiler.parser.Parameter
import team.niiby.compiler.parser.TypeReference

/** Words that Jasmin reserves; a class with such a name gets a `$` prefix. */
private val jasminKeywords = setOf(
    "is", "from", "method", "to", "using", "tableswitch", "lookupswitch", "default",
    "public", "private", "protected", "static", "final", "synchronized", "volatile", "transient",
    "native", "interface", "abstract", "strictfp", "annotation", "enum",
)

/** How a value type is stored on the JVM: descriptor, instruction prefix, number of slots and boxed class. */
private data class PrimitiveType(val descriptor: String, val opcodePrefix: String, val slots: Int, val wrapper: String? = null)

/** Value types of O: Integer → int, Boolean → boolean, Real → double, and no value → void. */
private val primitiveTypes = mapOf(
    "Integer" to PrimitiveType("I", "i", 1, "java/lang/Integer"),
    "Boolean" to PrimitiveType("Z", "i", 1, "java/lang/Boolean"),
    "Real" to PrimitiveType("D", "d", 2, "java/lang/Double"),
    NO_VALUE_TYPE to PrimitiveType("V", "a", 0),
)

/** Returns the JVM name of class [name], prefixed with `$` if it is a Jasmin keyword. */
internal fun jvmClassName(name: String): String = if (name in jasminKeywords) "\$" + name else name

/** Returns this type as the analyzer writes it, such as `List[Integer]`. */
internal fun TypeReference.typeName(): String = if (arguments.isEmpty()) name else "${name}[${arguments.single().typeName()}]"

/** Returns the JVM descriptor of an O type, such as `I` for Integer or `Ljava/util/ArrayList;` for a list. */
internal fun descriptor(type: String): String = primitiveTypes[type]?.descriptor ?: when {
    type == STRING_VALUE_TYPE -> "Ljava/lang/String;"
    type in setOf("Class", "AnyRef", "AnyValue") -> "Ljava/lang/Object;"
    type.startsWith("Array[") -> "[${descriptor(elementType(type))}"
    type.startsWith("List[") -> "Ljava/util/ArrayList;"
    else -> "L${jvmClassName(type)};"
}

/** Returns the element type of `Array[T]` or `List[T]`. */
internal fun elementType(type: String): String = type.substringAfter('[').dropLast(1)

/** Returns how many stack or local slots a value of [type] takes: 2 for Real, 0 for no value, 1 otherwise. */
internal fun slots(type: String): Int = primitiveTypes[type]?.slots ?: 1

/** Returns the instruction prefix for [type]: `i`, `d` or `a`. */
internal fun instructionPrefix(type: String): String = primitiveTypes[type]?.opcodePrefix ?: "a"

/** Returns the boxed class of a value type, such as `java/lang/Integer`, or null for references. */
internal fun boxedClass(type: String): String? = primitiveTypes[type]?.wrapper

/** Returns the class name of a reference type for instructions such as `checkcast`. */
internal fun referenceName(type: String): String = descriptor(type).let {
    if (it.startsWith("L")) it.substring(1, it.lastIndex) else it
}

/** Returns the descriptors of [parameters] joined together, such as `ID`. */
internal fun parameterDescriptor(parameters: List<Parameter>): String =
    parameters.joinToString("") { descriptor(it.type.typeName()) }

/** Returns the declared result type, or [NO_VALUE_TYPE] when the method returns nothing. */
internal fun MethodDeclaration.resultType(): String = returnType?.typeName() ?: NO_VALUE_TYPE

/** Returns the JVM name and descriptor of this method, such as `add(I)I`. */
internal fun MethodDeclaration.jvmSignature(result: String = resultType()): String =
    "${jvmName()}(${parameterDescriptor(parameters)})${descriptor(result)}"

/**
 * Returns the JVM name of this method. Adds the parameter types to the name when they erase
 * to the same descriptor, and renames `wait`, `notify` and `notifyAll`, which clash with `Object`.
 */
internal fun MethodDeclaration.jvmName(): String {
    if (parameters.isEmpty() && resultType() == NO_VALUE_TYPE && name in setOf("notify", "notifyAll", "wait")) return "\$$name"
    fun erases(type: TypeReference): Boolean = type.name in setOf("List", "Class", "AnyValue", "AnyRef") || type.arguments.any(::erases)
    if (parameters.none { erases(it.type) }) return name
    val signature = parameters.joinToString("\$") { it.type.typeName().replace('[', '$').replace(']', '$') }
    return "$name\$$signature"
}
