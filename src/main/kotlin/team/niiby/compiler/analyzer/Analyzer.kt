package team.niiby.compiler.analyzer

import team.niiby.compiler.lexer.TokenType
import team.niiby.compiler.parser.AssignmentStatement
import team.niiby.compiler.parser.AstNode
import team.niiby.compiler.parser.BinaryExpression
import team.niiby.compiler.parser.Block
import team.niiby.compiler.parser.CallExpression
import team.niiby.compiler.parser.ClassDeclaration
import team.niiby.compiler.parser.ConstructorDeclaration
import team.niiby.compiler.parser.Expression
import team.niiby.compiler.parser.ExpressionBody
import team.niiby.compiler.parser.ExpressionStatement
import team.niiby.compiler.parser.ForStatement
import team.niiby.compiler.parser.GroupedExpression
import team.niiby.compiler.parser.IfStatement
import team.niiby.compiler.parser.LiteralExpression
import team.niiby.compiler.parser.MemberExpression
import team.niiby.compiler.parser.MethodDeclaration
import team.niiby.compiler.parser.NameExpression
import team.niiby.compiler.parser.Parameter
import team.niiby.compiler.parser.Program
import team.niiby.compiler.parser.ReturnStatement
import team.niiby.compiler.parser.ThisExpression
import team.niiby.compiler.parser.TypeReference
import team.niiby.compiler.parser.UnaryExpression
import team.niiby.compiler.parser.VariableDeclaration
import team.niiby.compiler.parser.WhileStatement
import team.niiby.compiler.parser.canCompleteNormally

/**
 * Checks names, types, calls and inheritance of an O program without changing its tree.
 * Types are kept as strings such as `Integer`, `Array[Real]` or a class name.
 */
class Analyzer {
    /** Classes of the program by name, filled by pass 1. */
    private val classes = linkedMapOf<String, ClassDeclaration>()
    /** Already computed field types: class name → field name → type. */
    private val fields = mutableMapOf<String, MutableMap<String, String>>()
    /** Fields whose type is being computed now; used to detect cycles between field initializers. */
    private val activeFields = mutableSetOf<String>()
    /** Parents of the built-in types: Integer, Real and Boolean are values, Array, List and strings are references. */
    private val parents = mapOf(
        "Integer" to "AnyValue",
        "Real" to "AnyValue",
        "Boolean" to "AnyValue",
        "AnyValue" to "Class",
        "AnyRef" to "Class",
        "Array" to "AnyRef",
        "List" to "AnyRef",
        STRING_VALUE_TYPE to "AnyRef",
    )
    /** Names of all built-in types, which user classes may not reuse. */
    private val builtins = parents.keys + "Class"
    /** The class whose code is being checked now; `this` and bare names refer to it. */
    private lateinit var owner: ClassDeclaration
    /** Where results are recorded during [resolve]; null during a plain [analyze]. */
    private var resolution: SemanticInfo? = null

    /**
     * Runs [analyze] and records every decision for the code generator.
     * Returns the [SemanticInfo] tables for [program]; throws [SemanticException] on an error.
     */
    internal fun resolve(program: Program): SemanticInfo {
        val result = SemanticInfo()
        resolution = result
        try {
            analyze(program)
        } finally {
            resolution = null
        }
        return result
    }

    /**
     * Checks [program] in three passes: class names, declarations, bodies.
     * Returns the same program unchanged; throws [SemanticException] on the first error.
     */
    fun analyze(program: Program): Program {
        classes.clear()
        fields.clear()
        activeFields.clear()
        program.classes.forEach(::registerClass)      // pass 1: class names
        program.classes.forEach(::checkDeclarations)  // pass 2: declarations
        program.classes.forEach(::checkBodies)        // pass 3: bodies
        return program
    }

    /** Pass 1: remembers the class by name. Rejects duplicate or built-in names and user-defined generics. */
    private fun registerClass(declaration: ClassDeclaration) {
        val name = declaration.type.name
        if (name in builtins || classes.putIfAbsent(name, declaration) != null) fail("Duplicate class '$name'", declaration)
        if (declaration.type.arguments.isNotEmpty()) fail("User-defined generic classes are not supported", declaration)
    }

    /** Pass 2: checks the class declaration without looking into bodies: parent, cycles, duplicates, forward declarations. */
    private fun checkDeclarations(declaration: ClassDeclaration) {
        owner = declaration
        declaration.parent?.let { type(it) }
        checkInheritanceCycle(declaration)
        checkDuplicateMembers(declaration)
        checkForwardDeclarations(declaration)
    }

    /** Walks up the parents of the class and fails if the same class appears twice. */
    private fun checkInheritanceCycle(declaration: ClassDeclaration) {
        val visited = mutableSetOf<String>()
        var current: String? = declaration.type.name
        while (current != null) {
            if (!visited.add(current)) fail("Inheritance cycle", declaration)
            current = parent(current)
        }
    }

    /**
     * Fails on two fields with one name or two constructors with the same parameter types.
     * Also checks that every parameter and return type exists.
     */
    private fun checkDuplicateMembers(declaration: ClassDeclaration) {
        val fieldNames = mutableSetOf<String>()
        val constructors = mutableSetOf<List<String>>()
        for (member in declaration.members) {
            when (member) {
                is VariableDeclaration -> if (!fieldNames.add(member.name)) fail("Duplicate field '${member.name}'", member)
                is MethodDeclaration -> {
                    signature(member.parameters)
                    member.returnType?.let { type(it) }
                }
                is ConstructorDeclaration -> if (!constructors.add(signature(member.parameters))) fail("Duplicate constructor", member)
            }
        }
    }

    /**
     * A method may be declared without a body once, before its single definition.
     * Fails on duplicates, a missing definition, a wrong order or a different result type.
     */
    private fun checkForwardDeclarations(declaration: ClassDeclaration) {
        val overloads = declaration.members.filterIsInstance<MethodDeclaration>()
            .groupBy { it.name + signature(it.parameters) }
        for (group in overloads.values) {
            val forwards = group.filter { it.body == null }
            val definitions = group.filter { it.body != null }
            if (forwards.size > 1 || definitions.size > 1) fail("Duplicate method signature '${group.first().name}'", group.last())
            if (definitions.isEmpty()) fail("Missing definition for method '${forwards.single().name}'", forwards.single())
            val forward = forwards.singleOrNull() ?: continue
            val definition = definitions.single()
            if (forward.span.start.offset > definition.span.start.offset) fail("Forward declaration must precede its definition", forward)
            if (resultType(forward) != resultType(definition)) {
                fail("Forward declaration return type does not match definition of '${forward.name}'", definition)
            }
        }
    }

    /** Pass 3: checks field initializers, method bodies and constructor bodies of the class. */
    private fun checkBodies(declaration: ClassDeclaration) {
        owner = declaration
        declaration.members.filterIsInstance<VariableDeclaration>().forEach { field(declaration.type.name, it.name, it) }
        for (member in declaration.members) {
            when (member) {
                is VariableDeclaration -> Unit
                is MethodDeclaration -> checkMethod(declaration, member)
                is ConstructorDeclaration -> block(member.body, parameters(member.parameters), NO_VALUE_TYPE)
            }
        }
    }

    /**
     * Checks one method: a compatible result type when it overrides a parent method, a correctly typed body,
     * and a `return` on every path when the method has a result type.
     */
    private fun checkMethod(declaration: ClassDeclaration, method: MethodDeclaration) {
        val expected = resultType(method)
        val inherited = methods(parent(declaration.type.name), method.name).map { it.declaration }
            .firstOrNull { signature(it.parameters) == signature(method.parameters) }
        if (inherited != null && !assignable(expected, resultType(inherited))) fail("Incompatible override return type", method)
        val scope = parameters(method.parameters)
        when (val body = method.body) {
            null -> Unit
            is ExpressionBody -> requireType(expression(body.expression, scope), expected, body)
            is Block -> {
                block(body, scope, expected)
                if (expected != NO_VALUE_TYPE && body.canCompleteNormally()) {
                    fail("Method '${method.name}' may finish without returning $expected", method)
                }
            }
        }
    }

    /** Returns the types of [parameters] in order; used to compare overloads. */
    private fun signature(parameters: List<Parameter>): List<String> = parameters.map { type(it.type) }

    /** Returns the declared result type of [method], or [NO_VALUE_TYPE] when it returns nothing. */
    private fun resultType(method: MethodDeclaration): String = method.returnType?.let { type(it) } ?: NO_VALUE_TYPE

    /**
     * Builds the starting scope of a method or constructor: parameter name → type.
     * Fails on two parameters with one name.
     */
    private fun parameters(parameters: List<Parameter>): MutableMap<String, String> {
        val scope = mutableMapOf<String, String>()
        for (parameter in parameters) {
            if (scope.putIfAbsent(parameter.name, type(parameter.type)) != null) fail("Duplicate parameter '${parameter.name}'", parameter)
        }
        return scope
    }

    /**
     * Checks every statement of [block] in a new scope on top of [outer].
     * [expected] is the result type that `return` must match.
     */
    private fun block(block: Block, outer: Map<String, String>, expected: String) {
        val scope = outer.toMutableMap()
        val declared = mutableSetOf<String>()
        for (statement in block.statements) {
            when (statement) {
                is Block -> block(statement, scope, expected)
                is VariableDeclaration -> {
                    val value = expression(statement.initializer, scope)
                    if (value == NO_VALUE_TYPE) fail("A variable needs a value", statement)
                    if (!declared.add(statement.name) || statement.name in outer) fail("Duplicate local '${statement.name}'", statement)
                    scope[statement.name] = value
                }
                is AssignmentStatement -> {
                    val target = when (val target = statement.target) {
                        is NameExpression -> scope[target.name] ?: fieldReference(owner.type.name, target.name, target)
                        is MemberExpression -> {
                            if (target.receiver !is ThisExpression) fail("Fields of another object are read-only", target)
                            fieldReference(owner.type.name, target.name, target)
                        }
                        else -> fail("Invalid assignment target", target)
                    }
                    requireType(expression(statement.value, scope), target, statement)
                }
                is ReturnStatement -> requireType(statement.value?.let { expression(it, scope) } ?: NO_VALUE_TYPE, expected, statement)
                is ExpressionStatement -> expression(statement.expression, scope)
                is IfStatement -> {
                    requireType(expression(statement.condition, scope), "Boolean", statement.condition)
                    block(statement.thenBranch, scope, expected)
                    statement.elseBranch?.let { block(it, scope, expected) }
                }
                is WhileStatement -> {
                    requireType(expression(statement.condition, scope), "Boolean", statement.condition)
                    block(statement.body, scope, expected)
                }
                is ForStatement -> {
                    val iterable = expression(statement.iterable, scope)
                    if (!iterable.startsWith("Array[") && !iterable.startsWith("List[")) fail("For requires an Array or List", statement)
                    block(statement.body, scope + (statement.variable to iterable.substringAfter('[').dropLast(1)), expected)
                }
            }
        }
    }

    /** Returns the type of [node] in [scope] and records it in [SemanticInfo.types] during [resolve]. */
    private fun expression(node: Expression, scope: Map<String, String>): String =
        expressionType(node, scope).also { resolution?.types?.set(node, it) }

    /**
     * Computes the type of one expression; a name is looked up first in [scope], then among fields, then among methods.
     * Returns the type; throws [SemanticException] when the expression is invalid.
     */
    private fun expressionType(node: Expression, scope: Map<String, String>): String = when (node) {
        is LiteralExpression -> when (node.kind) {
            TokenType.INTEGER_LITERAL -> "Integer"
            TokenType.REAL_LITERAL -> "Real"
            TokenType.BOOLEAN_LITERAL -> "Boolean"
            TokenType.STRING_LITERAL -> STRING_VALUE_TYPE
            else -> error("Unexpected literal kind ${node.kind}")
        }
        is ThisExpression -> owner.type.name
        is GroupedExpression -> expression(node.expression, scope)
        is NameExpression -> scope[node.name] ?: when {
            node.name in classes || node.name in builtins -> construct(node.name, node.typeArguments.map { type(it) }, emptyList(), node)
            hasField(owner.type.name, node.name) -> fieldReference(owner.type.name, node.name, node)
            else -> call(owner.type.name, node.name, emptyList(), node, allowConsole = true)
        }
        is MemberExpression -> {
            val receiver = if (node.receiver is NameExpression && node.receiver.name in listOf("Integer", "Real") && node.name in listOf("Min", "Max", "Epsilon")) node.receiver.name else expression(node.receiver, scope)
            if (hasField(receiver, node.name)) fieldReference(receiver, node.name, node) else call(receiver, node.name, emptyList(), node)
        }
        is CallExpression -> {
            val arguments = node.arguments.map { expression(it, scope) }
            when (val callee = node.callee) {
                is NameExpression -> if (callee.name in classes || callee.name in builtins) {
                    construct(callee.name, callee.typeArguments.map { type(it) }, arguments, node)
                } else {
                    if (callee.name in scope || hasField(owner.type.name, callee.name)) fail("Variable '${callee.name}' is not callable", callee)
                    call(owner.type.name, callee.name, arguments, node, allowConsole = true)
                }
                is MemberExpression -> call(expression(callee.receiver, scope), callee.name, arguments, node)
                else -> fail("Expression is not callable", callee)
            }
        }
        is UnaryExpression -> expression(node.operand, scope).also { if (it !in listOf("Integer", "Real")) fail("Unary arithmetic requires a number", node) }
        is BinaryExpression -> {
            val left = expression(node.left, scope)
            val right = expression(node.right, scope)
            if (node.operator == TokenType.EQUAL_EQUAL && left == "Boolean" && right == "Boolean") "Boolean" else {
                if (left !in listOf("Integer", "Real") || right !in listOf("Integer", "Real")) fail("Operator requires numeric operands", node)
                if (node.operator in listOf(TokenType.LESS, TokenType.LESS_EQUAL, TokenType.GREATER, TokenType.GREATER_EQUAL, TokenType.EQUAL_EQUAL)) "Boolean"
                else if (left == "Real" || right == "Real") "Real" else "Integer"
            }
        }
    }

    /**
     * Checks a constructor call `Name(arguments)` of a class or a built-in type and picks the constructor.
     * Returns the type of the new object.
     */
    private fun construct(name: String, types: List<String>, arguments: List<String>, node: AstNode): String {
        if (name in listOf("Array", "List")) {
            if (types.size != 1) fail("$name requires one element type", node)
            val valid = if (name == "Array") arguments == listOf("Integer") else arguments.isEmpty() || arguments == listOf(types[0]) || arguments == listOf(types[0], "Integer")
            if (!valid) fail("Invalid $name constructor arguments", node)
            return "$name[${types[0]}]"
        }
        if (types.isNotEmpty()) fail("$name does not take type arguments", node)
        if (name in listOf("Integer", "Real", "Boolean")) {
            val allowed = if (name == "Boolean") listOf("Boolean") else listOf("Integer", "Real")
            if (arguments.size != 1 || arguments[0] !in allowed) fail("Invalid $name constructor arguments", node)
        } else if (name in classes) {
            val constructors = classes.getValue(name).members.filterIsInstance<ConstructorDeclaration>()
            val constructor = if (constructors.isEmpty()) {
                if (arguments.isNotEmpty()) fail("No matching constructor for $name", node)
                null
            } else constructors[select(constructors.map { it.parameters.map { p -> type(p.type) } }, arguments, node)]
            resolution?.constructors?.set(node, ResolvedConstructor(name, constructor))
        } else fail("Cannot construct $name", node)
        return name
    }

    /**
     * Checks a call of [name] on a value of type [receiver]: built-in methods, class methods,
     * or `println` and `readInteger` when [allowConsole] is true. Returns the result type.
     */
    private fun call(receiver: String, name: String, arguments: List<String>, node: AstNode, allowConsole: Boolean = false): String {
        if (receiver in listOf("Integer", "Real")) {
            if (name in listOf("Plus", "Minus", "Mult", "Div", "Rem", "Less", "LessEqual", "Greater", "GreaterEqual", "Equal")) {
                if (arguments.size != 1 || arguments[0] !in listOf("Integer", "Real") || name == "Rem" && arguments[0] != "Integer") fail("Invalid arguments for $name", node)
                return if (name in listOf("Less", "LessEqual", "Greater", "GreaterEqual", "Equal")) "Boolean" else if (receiver == "Real" || arguments[0] == "Real") "Real" else "Integer"
            }
            if (arguments.isEmpty()) when (name) {
                "UnaryMinus" -> return receiver
                "toReal" -> if (receiver == "Integer") return "Real"
                "toInteger" -> if (receiver == "Real") return "Integer"
                "toBoolean" -> if (receiver == "Integer") return "Boolean"
            }
        }
        if (receiver == "Boolean") {
            if (name in listOf("And", "Or", "Xor") && arguments == listOf("Boolean")) return "Boolean"
            if (name == "Not" && arguments.isEmpty()) return "Boolean"
            if (name == "toInteger" && arguments.isEmpty()) return "Integer"
        }
        if (receiver.startsWith("Array[") || receiver.startsWith("List[")) {
            val element = receiver.substringAfter('[').dropLast(1)
            if (receiver.startsWith("Array[")) when (name) {
                "Length" -> if (arguments.isEmpty()) return "Integer"
                "get" -> if (arguments == listOf("Integer")) return element
                "set" -> if (arguments.size == 2 && arguments[0] == "Integer" && assignable(arguments[1], element)) return NO_VALUE_TYPE
                "toList" -> if (arguments.isEmpty()) return "List[$element]"
            } else when (name) {
                "head" -> if (arguments.isEmpty()) return element
                "tail" -> if (arguments.isEmpty()) return receiver
                "append" -> if (arguments.size == 1 && assignable(arguments[0], element)) return receiver
            }
        }
        val candidates = methods(receiver, name)
        if (allowConsole && candidates.isEmpty()) {
            when (name) {
                "readInteger" -> {
                    if (arguments.isNotEmpty()) fail("readInteger expects no arguments", node)
                    resolution?.consoleCalls?.set(node, ConsoleCall.READ_INTEGER)
                    return "Integer"
                }
                "println" -> {
                    if (arguments.singleOrNull() !in setOf(STRING_VALUE_TYPE, "Integer", "Real", "Boolean")) {
                        fail("println expects one string, integer, real, or boolean value", node)
                    }
                    resolution?.consoleCalls?.set(node, ConsoleCall.PRINTLN)
                    return NO_VALUE_TYPE
                }
            }
        }
        val selected = candidates[select(candidates.map { it.declaration.parameters.map { p -> type(p.type) } }, arguments, node)]
        resolution?.methods?.set(node, selected)
        return selected.declaration.returnType?.let { type(it) } ?: NO_VALUE_TYPE
    }

    /**
     * Picks the overload whose parameters accept [arguments] and are the most specific.
     * Returns its index; fails when there is no match or more than one best match.
     */
    private fun select(signatures: List<List<String>>, arguments: List<String>, node: AstNode): Int {
        val matches = signatures.indices.filter { i -> signatures[i].size == arguments.size && arguments.indices.all { assignable(arguments[it], signatures[i][it]) } }
        val best = matches.filter { i -> matches.all { j -> signatures[i].indices.all { assignable(signatures[i][it], signatures[j][it]) } } }
        if (best.size != 1) fail(if (matches.isEmpty()) "No matching call signature" else "Ambiguous call", node)
        return best.single()
    }

    /** Returns every method called [method] visible in class [name], including inherited ones not overridden. */
    private fun methods(name: String?, method: String): List<ResolvedMethod> {
        if (name == null) return emptyList()
        val own = classes[name]?.members?.filterIsInstance<MethodDeclaration>()?.filter { it.name == method && it.body != null } ?: emptyList()
        val signatures = own.map { it.parameters.map { p -> type(p.type) } }
        return own.map { ResolvedMethod(name, it) } +
            methods(parent(name), method).filter { it.declaration.parameters.map { p -> type(p.type) } !in signatures }
    }

    /** Returns true if class [name] or one of its parents has [field], including `Integer.Min`, `Real.Epsilon` and similar. */
    private fun hasField(name: String?, field: String): Boolean = name != null && (
        classes[name]?.members?.filterIsInstance<VariableDeclaration>()?.any { it.name == field } == true ||
            name in listOf("Integer", "Real") && field in listOf("Min", "Max") || name == "Real" && field == "Epsilon" || hasField(parent(name), field)
        )

    /** Returns the type of field [member] seen from class [name] and records which class declares it. */
    private fun fieldReference(name: String, member: String, node: AstNode): String {
        val type = field(name, member, node)
        resolution?.let {
            val declaringClass = generateSequence(name, ::parent).first { candidate ->
                classes[candidate]?.members?.any { it is VariableDeclaration && it.name == member } == true ||
                    isNumericConstant(candidate, member)
            }
            it.fields[node] = ResolvedField(declaringClass, member, type)
        }
        return type
    }

    /** Returns true for the built-in constants `Integer.Min`, `Integer.Max`, `Real.Min`, `Real.Max` and `Real.Epsilon`. */
    private fun isNumericConstant(owner: String, field: String) =
        owner in listOf("Integer", "Real") && field in listOf("Min", "Max") || owner == "Real" && field == "Epsilon"

    /**
     * Returns the type of [field] in class [name], computing it once from the initializer.
     * Fails on an unknown field or a cycle between field initializers.
     */
    private fun field(name: String, field: String, node: AstNode): String {
        if (isNumericConstant(name, field)) return name
        fields[name]?.get(field)?.let { return it }
        val declaration = classes[name]?.members?.filterIsInstance<VariableDeclaration>()?.firstOrNull { it.name == field }
        if (declaration == null) return parent(name)?.let { field(it, field, node) } ?: fail("Unknown variable or field '$field'", node)
        val key = "$name.$field"
        if (!activeFields.add(key)) fail("Cyclic field initialization '$key'", declaration)
        val previous = owner
        owner = classes.getValue(name)
        val result = expression(declaration.initializer, emptyMap())
        owner = previous
        if (result == NO_VALUE_TYPE) fail("A field needs a value", declaration)
        activeFields.remove(key)
        fields.getOrPut(name) { mutableMapOf() }[field] = result
        return result
    }

    /** Checks that the type in [node] exists and returns it as a string, such as `List[Integer]`. */
    private fun type(node: TypeReference): String {
        if (node.name !in builtins && node.name !in classes) fail("Unknown type '${node.name}'", node)
        if (node.name in listOf("Array", "List")) {
            if (node.arguments.size != 1) fail("${node.name} requires one element type", node)
            return "${node.name}[${type(node.arguments.single())}]"
        }
        if (node.arguments.isNotEmpty()) fail("Unexpected type arguments", node)
        return node.name
    }

    /** Returns the parent type of [name], or null at the top of the hierarchy. */
    private fun parent(name: String): String? = classes[name]?.parent?.name ?: if (name in classes) "Class" else parents[name]

    /** Returns true if a value of type [actual] can be used where [expected] is required: the same type or a subtype. */
    private fun assignable(actual: String, expected: String): Boolean {
        var current: String? = actual
        while (current != null) {
            if (current == expected) return true
            current = if (current.startsWith("Array[") || current.startsWith("List[")) "AnyRef" else parent(current)
        }
        return false
    }

    /** Fails with "Expected …, found …" at [node] when [actual] is not assignable to [expected]. */
    private fun requireType(actual: String, expected: String, node: AstNode) {
        if (!assignable(actual, expected)) {
            val expectedName = if (expected == NO_VALUE_TYPE) "no value" else expected
            val actualName = if (actual == NO_VALUE_TYPE) "no value" else actual
            fail("Expected $expectedName, found $actualName", node)
        }
    }

    /** Throws a [SemanticException] with [message] at the start of [node]. */
    private fun fail(message: String, node: AstNode): Nothing = throw SemanticException(message, node.span.start)
}
