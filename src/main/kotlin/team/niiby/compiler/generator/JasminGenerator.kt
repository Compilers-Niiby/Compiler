package team.niiby.compiler.generator

import team.niiby.compiler.analyzer.NO_VALUE_TYPE
import team.niiby.compiler.analyzer.Analyzer
import team.niiby.compiler.analyzer.Optimizer
import team.niiby.compiler.analyzer.ConsoleCall
import team.niiby.compiler.analyzer.SemanticInfo
import team.niiby.compiler.parser.Block
import team.niiby.compiler.parser.ClassDeclaration
import team.niiby.compiler.parser.ConstructorDeclaration
import team.niiby.compiler.parser.ExpressionBody
import team.niiby.compiler.parser.MethodDeclaration
import team.niiby.compiler.parser.Program
import team.niiby.compiler.parser.VariableDeclaration

/** Translates an O program into Jasmin assembly text, one `.j` file per class. */
class JasminGenerator {
    /**
     * Checks [program], optimizes it and analyzes the new tree, then generates Jasmin for every class.
     * Returns the `.j` sources keyed by filename; throws on a semantic or generation error.
     */
    fun generate(program: Program): Map<String, String> {
        Analyzer().analyze(program)
        val optimized = Optimizer().optimize(program)
        return ClassGenerator(optimized, Analyzer().resolve(optimized)).generate()
    }
}

/** Returns the name of the generated getter for [field] of class [owner]: `$read$Owner$field`. */
internal fun getterName(owner: String, field: String) = "\$read\$$owner\$$field"
/** Returns the name of the generated method that initializes [field]: `$init$field`. */
private fun initializerName(field: String) = "\$init\$$field"
/** Returns the name of the hidden field that keeps the initialization state of [field]: `$state$field`. */
private fun stateName(field: String) = "\$state\$$field"

/** Generates the Jasmin text of every class of [program], using the analyzer's decisions from [semantics]. */
internal class ClassGenerator(program: Program, private val semantics: SemanticInfo) {
    /** Classes of the program by name. */
    private val classes = program.classes.associateBy { it.type.name }
    /** Number of hidden marker parameters for each constructor whose JVM descriptor collides with another one. */
    private val constructorMarkers = buildMap {
        for (declaration in program.classes) {
            val groups = declaration.members.filterIsInstance<ConstructorDeclaration>().groupBy { parameterDescriptor(it.parameters) }
            for (constructors in groups.values) {
                constructors.forEachIndexed { index, constructor -> put(constructor, index) }
            }
        }
    }

    /** Returns the `.j` text of every class keyed by filename, plus the `$OConsole` helper when the program reads input. */
    fun generate(): Map<String, String> = buildMap {
        for (declaration in classes.values) {
            put("${jvmClassName(declaration.type.name)}.j", generateClass(declaration))
        }
        if (semantics.consoleCalls.containsValue(ConsoleCall.READ_INTEGER)) {
            put(JvmConsole.inputFilename, JvmConsole.generateInputClass())
        }
    }

    /**
     * Returns how many hidden String parameters [constructor] gets.
     * The JVM erases some O parameter types, and null markers keep colliding constructors apart.
     */
    fun markers(constructor: ConstructorDeclaration?) = constructorMarkers[constructor] ?: 0

    /** Returns the JVM descriptor of [constructor], including its marker parameters, such as `(I)V`. */
    fun constructorDescriptor(constructor: ConstructorDeclaration?): String =
        "(${parameterDescriptor(constructor?.parameters.orEmpty())}${"Ljava/lang/String;".repeat(markers(constructor))})V"

    /**
     * Generates one class: `.class`, `.super`, fields, constructors, field initializers and getters,
     * methods, bridge methods and the static entry point. Returns the Jasmin text.
     */
    private fun generateClass(declaration: ClassDeclaration): String = buildString {
        val owner = declaration.type.name
        val parent = declaration.parent?.name
        val parentDeclaration = classes[parent]
        val superClass = when {
            parent == null || parent in setOf("Class", "AnyRef", "AnyValue") -> "java/lang/Object"
            parentDeclaration != null -> jvmClassName(parent)
            else -> throw GenerationException("Cannot extend built-in type '$parent' on the JVM", declaration.parent.span.start)
        }
        val parentConstructors = parentDeclaration?.members.orEmpty().filterIsInstance<ConstructorDeclaration>()
        if (parentConstructors.isNotEmpty() && parentConstructors.none { it.parameters.isEmpty() }) {
            throw GenerationException("Superclass '$parent' needs a parameterless constructor", declaration.span.start)
        }

        appendLine(".class public ${jvmClassName(owner)}")
        appendLine(".super $superClass")
        val fields = declaration.members.filterIsInstance<VariableDeclaration>()
        for (field in fields) {
            val type = semantics.types.getValue(field.initializer)
            appendLine(".field protected \"${field.name}\" ${descriptor(type)}")
            appendLine(".field private \"${stateName(field.name)}\" I")
        }

        val constructors = declaration.members.filterIsInstance<ConstructorDeclaration>()
        if (constructors.isEmpty()) appendLine(generateConstructor(owner, superClass, fields, null))
        for (constructor in constructors) appendLine(generateConstructor(owner, superClass, fields, constructor))
        for (field in fields) {
            appendLine(generateFieldInitializer(owner, field))
            appendLine(generateFieldGetter(owner, field))
        }
        for (method in declaration.members.filterIsInstance<MethodDeclaration>().filter { it.body != null }) {
            appendLine(generateMethod(owner, method))
            for (result in bridgeResults(parentDeclaration, method)) appendLine(generateBridge(owner, method, result))
        }
        appendLine(LauncherGenerator(this@ClassGenerator).generate(declaration))
    }

    /**
     * Generates a constructor: calls `super()`, initializes the fields in order, then runs the constructor body.
     * A null [constructor] produces the default constructor. Returns the Jasmin method text.
     */
    private fun generateConstructor(
        owner: String,
        superClass: String,
        fields: List<VariableDeclaration>,
        constructor: ConstructorDeclaration?,
    ): String {
        val parameters = constructor?.parameters.orEmpty()
        val method = MethodGenerator(semantics, this, owner, NO_VALUE_TYPE, parameters)
        method.code.apply {
            repeat(markers(constructor)) { local("Class") }
            load(owner, 0)
            emit("invokespecial $superClass/<init>()V", pops = 1)
            fields.forEach {
                load(owner, 0)
                emit("invokespecial ${jvmClassName(owner)}/${initializerName(it.name)}()V", pops = 1)
            }
            if (constructor == null || method.block(constructor.body)) returnValue(NO_VALUE_TYPE)
        }
        return method.code.render("public <init>${constructorDescriptor(constructor)}")
    }

    /**
     * Generates `$init$field`, which computes the field once, using its state flag: 0 not started, 1 in progress, 2 done.
     * Re-entering while in progress throws, which reports a cycle between fields. Returns the Jasmin method text.
     */
    private fun generateFieldInitializer(owner: String, field: VariableDeclaration): String {
        val method = MethodGenerator(semantics, this, owner, NO_VALUE_TYPE)
        val type = semantics.types.getValue(field.initializer)
        val state = stateName(field.name)
        method.code.apply {
            val checkCycle = label()
            val initialize = label()
            load(owner, 0)
            readField(owner, state, "Integer")
            emit("iconst_2", pushes = 1)
            branch("if_icmpne", checkCycle, 2)
            returnValue(NO_VALUE_TYPE)
            place(checkCycle)
            load(owner, 0)
            readField(owner, state, "Integer")
            branch("ifeq", initialize, 1)
            failure("Cyclic field initialization: $owner.${field.name}")
            place(initialize)
            load(owner, 0)
            emit("iconst_1", pushes = 1)
            writeField(owner, state, "Integer")
            load(owner, 0)
            method.expression(field.initializer)
            writeField(owner, field.name, type)
            load(owner, 0)
            emit("iconst_2", pushes = 1)
            writeField(owner, state, "Integer")
            returnValue(NO_VALUE_TYPE)
        }
        return method.code.render("private ${initializerName(field.name)}()V")
    }

    /** Generates the getter `$read$Owner$field`, which initializes the field if needed and returns its value. */
    private fun generateFieldGetter(owner: String, field: VariableDeclaration): String {
        val type = semantics.types.getValue(field.initializer)
        return MethodCode().apply {
            local(owner)
            load(owner, 0)
            emit("invokespecial ${jvmClassName(owner)}/${initializerName(field.name)}()V", pops = 1)
            load(owner, 0)
            readField(owner, field.name, type)
            returnValue(type)
        }.render("public final ${getterName(owner, field.name)}()${descriptor(type)}")
    }

    /**
     * Generates one O method as a Jasmin method, adding the final `return` for a method without a result.
     * Returns the Jasmin method text.
     */
    private fun generateMethod(owner: String, method: MethodDeclaration): String {
        val result = method.resultType()
        val generator = MethodGenerator(semantics, this, owner, result, method.parameters)
        when (val body = checkNotNull(method.body)) {
            is ExpressionBody -> generator.returnExpression(body.expression)
            is Block -> if (generator.block(body)) {
                check(result == NO_VALUE_TYPE) { "Missing return in ${method.name}" }
                generator.code.returnValue(result)
            }
        }
        return generator.code.render("public ${method.jvmSignature()}")
    }

    /** Returns the result types of parent methods that [method] overrides with a different JVM result type. */
    private fun bridgeResults(parent: ClassDeclaration?, method: MethodDeclaration): List<String> =
        generateSequence(parent) { classes[it.parent?.name] }
            .flatMap { it.members.filterIsInstance<MethodDeclaration>() }
            .filter { it.body != null && it.name == method.name && it.parameters.map { p -> p.type.typeName() } == method.parameters.map { p -> p.type.typeName() } }
            .map { it.resultType() }
            .filter { descriptor(it) != descriptor(method.resultType()) }
            .distinctBy(::descriptor)
            .toList()

    /**
     * Generates a synthetic bridge method with the parent's result type [inheritedResult] that calls [method].
     * Needed because the JVM tells methods apart by their full descriptor.
     */
    private fun generateBridge(owner: String, method: MethodDeclaration, inheritedResult: String): String {
        val result = method.resultType()
        return MethodCode().apply {
            local(owner)
            load(owner, 0)
            for (parameter in method.parameters) {
                val type = parameter.type.typeName()
                load(type, local(type))
            }
            val argumentSlots = method.parameters.sumOf { slots(it.type.typeName()) }
            emit("invokevirtual ${jvmClassName(owner)}/${method.jvmSignature()}", pops = 1 + argumentSlots, pushes = slots(result))
            coerce(result, inheritedResult)
            returnValue(inheritedResult)
        }.render("public volatile ${method.jvmSignature(inheritedResult)}", synthetic = true)
    }
}
