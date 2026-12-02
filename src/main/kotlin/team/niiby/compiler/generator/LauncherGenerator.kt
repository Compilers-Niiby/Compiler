package team.niiby.compiler.generator

import team.niiby.compiler.analyzer.NO_VALUE_TYPE
import team.niiby.compiler.parser.ClassDeclaration
import team.niiby.compiler.parser.ConstructorDeclaration

/** Generates the static `main(String[])` of a class, so the class can be the program's initial class. */
internal class LauncherGenerator(private val classes: ClassGenerator) {
    /** A converted command-line argument: its type and the local slot that holds it. */
    private data class Argument(val type: String, val slot: Int)
    /** A constructor that can be called from the command line, with slots for its arguments. */
    private data class Candidate(val constructor: ConstructorDeclaration?, val arguments: List<Argument>)

    /**
     * Generates `main(String[])`: tries every constructor with Integer, Real or Boolean parameters,
     * creates the object if exactly one matches, otherwise prints an error and exits with code 1.
     */
    fun generate(declaration: ClassDeclaration): String {
        val code = MethodCode()
        val input = code.local("Class")
        val selected = code.local("Integer")
        val matches = code.local("Integer")
        code.emit("iconst_m1", pushes = 1)
        code.store("Integer", selected)
        code.emit("iconst_0", pushes = 1)
        code.store("Integer", matches)
        val declared = declaration.members.filterIsInstance<ConstructorDeclaration>()
        val candidates = (if (declared.isEmpty()) listOf(null) else declared)
            .filter { it?.parameters.orEmpty().all { parameter -> parameter.type.typeName() in parsers } }
            .map { constructor ->
                Candidate(constructor, constructor?.parameters.orEmpty().map { parameter ->
                    val type = parameter.type.typeName()
                    val slot = code.local(type)
                    code.emit(if (type == "Real") "dconst_0" else "iconst_0", pushes = slots(type))
                    code.store(type, slot)
                    Argument(type, slot)
                })
            }

        for ((index, candidate) in candidates.withIndex()) {
            val next = code.label()
            code.load("Class", input)
            code.emit("arraylength", pops = 1, pushes = 1)
            code.emit("ldc_w ${candidate.arguments.size}", pushes = 1)
            code.wideBranch("if_icmpeq", next, 2)
            val start = code.label()
            val end = code.label()
            val invalid = code.label()
            code.place(start)
            for ((position, argument) in candidate.arguments.withIndex()) {
                code.load("Class", input)
                code.emit("ldc_w $position", pushes = 1)
                code.emit("aaload", pops = 2, pushes = 1)
                if (argument.type == "Boolean") {
                    val text = code.local("Class")
                    code.store("Class", text)
                    val valid = code.label()
                    for (literal in listOf("true", "false")) {
                        code.load("Class", text)
                        code.string(literal)
                        code.emit("invokevirtual java/lang/String/equals(Ljava/lang/Object;)Z", pops = 2, pushes = 1)
                        code.branch("ifne", valid, 1)
                    }
                    code.jump(next)
                    code.place(valid)
                    code.load("Class", text)
                }
                code.emit("invokestatic ${parsers.getValue(argument.type)}", pops = 1, pushes = slots(argument.type))
                code.store(argument.type, argument.slot)
                if (argument.type == "Real") {
                    code.load("Real", argument.slot)
                    code.emit("invokestatic java/lang/Double/isFinite(D)Z", pops = 2, pushes = 1)
                    code.branch("ifeq", next, 1)
                }
            }
            code.place(end)
            code.emit("ldc_w $index", pushes = 1)
            code.store("Integer", selected)
            code.emit("iinc $matches 1")
            code.jump(next)
            if (candidate.arguments.isNotEmpty()) {
                code.catchBlock("java/lang/IllegalArgumentException", start, end, invalid)
                code.place(invalid)
                code.discard("Class")
                code.jump(next)
            }
            code.place(next)
        }

        val unique = code.label()
        code.load("Integer", matches)
        code.emit("iconst_1", pushes = 1)
        code.branch("if_icmpeq", unique, 2)
        val noMatch = code.label()
        code.load("Integer", matches)
        code.branch("ifeq", noMatch, 1)
        fail(code, "Ambiguous constructor for ${declaration.type.name}: arguments match multiple signatures")
        code.place(noMatch)
        val signatures = candidates.joinToString(" or ") { candidate ->
            "(${candidate.arguments.joinToString(", ") { it.type }})"
        }
        fail(code, "No matching constructor for ${declaration.type.name}; expected ${signatures.ifEmpty { "a constructor with Integer, Real, or Boolean parameters" }}")
        code.place(unique)
        val owner = jvmClassName(declaration.type.name)
        for ((index, candidate) in candidates.withIndex()) {
            val next = code.label()
            code.load("Integer", selected)
            code.emit("ldc_w $index", pushes = 1)
            code.wideBranch("if_icmpeq", next, 2)
            code.emit("new $owner", pushes = 1)
            code.emit("dup", pops = 1, pushes = 2)
            for (argument in candidate.arguments) code.load(argument.type, argument.slot)
            val markers = classes.markers(candidate.constructor)
            repeat(markers) { code.emit("aconst_null", pushes = 1) }
            code.emit("invokespecial $owner/<init>${classes.constructorDescriptor(candidate.constructor)}",
                pops = 1 + candidate.arguments.sumOf { slots(it.type) } + markers)
            code.discard("Class")
            code.returnValue(NO_VALUE_TYPE)
            code.place(next)
        }
        code.returnValue(NO_VALUE_TYPE)
        return code.render("public static main([Ljava/lang/String;)V")
    }

    /** Prints [message] to standard error and exits with code 1. */
    private fun fail(code: MethodCode, message: String) {
        code.emit("getstatic java/lang/System/err Ljava/io/PrintStream;", pushes = 1)
        code.string(message)
        code.emit("invokevirtual java/io/PrintStream/println(Ljava/lang/String;)V", pops = 2)
        code.emit("iconst_1", pushes = 1)
        code.emit("invokestatic java/lang/System/exit(I)V", pops = 1)
        code.returnValue(NO_VALUE_TYPE)
    }

    private companion object {
        val parsers = mapOf(
            "Integer" to "java/lang/Integer/parseInt(Ljava/lang/String;)I",
            "Real" to "java/lang/Double/parseDouble(Ljava/lang/String;)D",
            "Boolean" to "java/lang/Boolean/parseBoolean(Ljava/lang/String;)Z",
        )
    }
}
