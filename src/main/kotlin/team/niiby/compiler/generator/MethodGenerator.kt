package team.niiby.compiler.generator

import team.niiby.compiler.analyzer.ResolvedConstructor
import team.niiby.compiler.analyzer.ResolvedField
import team.niiby.compiler.analyzer.ResolvedMethod
import team.niiby.compiler.analyzer.SemanticInfo
import team.niiby.compiler.lexer.TokenType
import team.niiby.compiler.parser.AssignmentStatement
import team.niiby.compiler.parser.AstNode
import team.niiby.compiler.parser.BinaryExpression
import team.niiby.compiler.parser.Block
import team.niiby.compiler.parser.CallExpression
import team.niiby.compiler.parser.Expression
import team.niiby.compiler.parser.ExpressionStatement
import team.niiby.compiler.parser.ForStatement
import team.niiby.compiler.parser.GroupedExpression
import team.niiby.compiler.parser.IfStatement
import team.niiby.compiler.parser.LiteralExpression
import team.niiby.compiler.parser.MemberExpression
import team.niiby.compiler.parser.NameExpression
import team.niiby.compiler.parser.Parameter
import team.niiby.compiler.parser.ReturnStatement
import team.niiby.compiler.parser.Statement
import team.niiby.compiler.parser.ThisExpression
import team.niiby.compiler.parser.UnaryExpression
import team.niiby.compiler.parser.VariableDeclaration
import team.niiby.compiler.parser.WhileStatement
import team.niiby.compiler.parser.booleanConstant

/**
 * Generates the instructions of one method or constructor body of class [owner].
 * Uses [semantics] for types and resolved calls; [resultType] is what `return` must produce.
 */
internal class MethodGenerator(
    private val semantics: SemanticInfo,
    private val classes: ClassGenerator,
    private val owner: String,
    private val resultType: String,
    parameters: List<Parameter> = emptyList(),
) {
    /** A local variable or parameter: its type and its JVM slot. */
    private data class Local(val type: String, val slot: Int)

    /** The instructions of this method. Slot 0 holds `this`. */
    val code = MethodCode().apply { local(owner) }
    /** Visible local variables and parameters by name. */
    private var locals = parameters.associateTo(mutableMapOf()) { parameter ->
        val type = parameter.type.typeName()
        parameter.name to Local(type, code.local(type))
    }
    /** Generator for operations on built-in types. */
    private val builtins = BuiltinGenerator(this)

    /** Returns the type the analyzer recorded for [expression]. */
    fun typeOf(expression: Expression): String = semantics.types.getValue(expression)

    /**
     * Generates the statements of [block] in a new scope of locals.
     * Returns false if execution cannot reach the end of the block, so no code follows it.
     */
    fun block(block: Block): Boolean {
        val outer = locals
        locals = outer.toMutableMap()
        try {
            for (statement in block.statements) {
                if (!statement(statement)) return false
            }
            return true
        } finally {
            locals = outer
        }
    }

    /**
     * Generates one statement.
     * Returns false if execution cannot continue after it.
     */
    private fun statement(statement: Statement): Boolean {
        when (statement) {
            is Block -> return block(statement)
            is VariableDeclaration -> {
                val type = typeOf(statement.initializer)
                expression(statement.initializer)
                val slot = code.local(type)
                code.store(type, slot)
                locals[statement.name] = Local(type, slot)
            }
            is AssignmentStatement -> assignment(statement)
            is ReturnStatement -> {
                returnExpression(statement.value)
                return false
            }
            is ExpressionStatement -> {
                expression(statement.expression)
                code.discard(typeOf(statement.expression))
            }
            is IfStatement -> return conditional(statement)
            is WhileStatement -> return whileLoop(statement)
            is ForStatement -> forLoop(statement)
        }
        return true
    }

    /** Generates `target := value`: a store into a local slot, or `putfield` for a field. */
    private fun assignment(assignment: AssignmentStatement) {
        val target = assignment.target
        val field = semantics.fields[target]
        if (field == null) {
            val local = locals.getValue((target as NameExpression).name)
            expressionAs(assignment.value, local.type)
            code.store(local.type, local.slot)
        } else {
            code.load(owner, 0)
            expressionAs(assignment.value, field.type)
            code.writeField(field.owner, field.name, field.type)
        }
    }

    /** Generates `return` with an optional [value], converted to the method's result type. */
    fun returnExpression(value: Expression?) {
        value?.let { expressionAs(it, resultType) }
        code.returnValue(resultType)
    }

    /**
     * Generates `if … then … else … end` with labels and jumps; a constant condition keeps only one branch.
     * Returns false if neither branch can complete.
     */
    private fun conditional(statement: IfStatement): Boolean {
        when (statement.condition.booleanConstant()) {
            true -> return block(statement.thenBranch)
            false -> return statement.elseBranch?.let { block(it) } ?: true
            null -> Unit
        }
        val otherwise = code.label()
        expression(statement.condition)
        code.wideBranch("ifne", otherwise, 1)
        val thenFallsThrough = block(statement.thenBranch)
        val elseBranch = statement.elseBranch
        val end = if (thenFallsThrough && elseBranch != null) code.label().also { code.jump(it) } else null
        code.place(otherwise)
        val elseFallsThrough = elseBranch?.let { block(it) } ?: true
        end?.let { code.place(it) }
        return thenFallsThrough || elseFallsThrough
    }

    /**
     * Generates a `while` loop: the condition at the top, a jump out when it is false, the body, a jump back.
     * Returns false for `while true`, which never ends normally.
     */
    private fun whileLoop(statement: WhileStatement): Boolean {
        when (statement.condition.booleanConstant()) {
            false -> return true
            true -> {
                val start = code.label()
                code.place(start)
                if (block(statement.body)) code.jump(start)
                return false
            }
            null -> Unit
        }
        val start = code.label()
        val end = code.label()
        code.place(start)
        expression(statement.condition)
        code.wideBranch("ifne", end, 1)
        if (block(statement.body)) code.jump(start)
        code.place(end)
        return true
    }

    /** Generates a `for` loop over an array or a list, binding each element to the loop variable. */
    private fun forLoop(statement: ForStatement) {
        val collection = typeOf(statement.iterable)
        val element = elementType(collection)
        val elementSlot = code.local(element)
        expression(statement.iterable)
        builtins.forEachElement(collection) {
            code.store(element, elementSlot)
            val previous = locals.put(statement.variable, Local(element, elementSlot))
            val fallsThrough = block(statement.body)
            if (previous == null) locals.remove(statement.variable) else locals[statement.variable] = previous
            fallsThrough
        }
    }

    /** Generates [expression] and boxes the value if [expected] is a reference type. */
    fun expressionAs(expression: Expression, expected: String) {
        expression(expression)
        code.coerce(typeOf(expression), expected)
    }

    /** Generates [node] so that its value ends up on the stack: one case per kind of expression. */
    fun expression(node: Expression) {
        when (node) {
            is LiteralExpression -> builtins.literal(node)
            is ThisExpression -> code.load(owner, 0)
            is GroupedExpression -> expression(node.expression)
            is UnaryExpression -> builtins.unary(node)
            is BinaryExpression -> builtins.binary(node.operator, node.left, node.right)
            is NameExpression -> {
                val local = locals[node.name]
                if (local == null) access(node, null, node.name) else code.load(local.type, local.slot)
            }
            is MemberExpression -> access(node, node.receiver, node.name)
            is CallExpression -> when (val callee = node.callee) {
                is NameExpression -> invoke(node, null, callee.name, node.arguments)
                is MemberExpression -> invoke(node, callee.receiver, callee.name, node.arguments)
                else -> error("Unchecked call target")
            }
        }
    }

    /** Generates a field read or a method call without arguments, depending on what the analyzer recorded. */
    private fun access(node: Expression, receiver: Expression?, name: String) {
        val field = semantics.fields[node]
        if (field == null) invoke(node, receiver, name, emptyList()) else readField(field, receiver)
    }

    /** Reads [field] through its getter, or pushes the value of a built-in constant such as `Integer.Max`. */
    private fun readField(field: ResolvedField, receiver: Expression?) {
        if (field.owner == "Integer" || field.owner == "Real") {
            if (receiver != null && semantics.types.containsKey(receiver)) {
                expression(receiver)
                code.discard(typeOf(receiver))
            }
            builtins.constant(field.owner, field.name)
        } else {
            loadReceiver(receiver)
            code.emit(
                "invokevirtual ${jvmClassName(field.owner)}/${getterName(field.owner, field.name)}()${descriptor(field.type)}",
                pops = 1, pushes = slots(field.type),
            )
        }
    }

    /**
     * Generates a call, choosing by the analyzer's tables: a user constructor, a user method,
     * a console function or a built-in operation.
     */
    private fun invoke(node: Expression, receiver: Expression?, name: String, arguments: List<Expression>) {
        val constructor = semantics.constructors[node]
        val method = semantics.methods[node]
        val consoleCall = semantics.consoleCalls[node]
        when {
            constructor != null -> construct(constructor, arguments)
            method != null -> invokeMethod(method, receiver, arguments)
            consoleCall != null -> JvmConsole.emitCall(this, consoleCall, arguments)
            receiver == null -> builtins.construct(typeOf(node), arguments)
            else -> builtins.call(receiver, name, arguments)
        }
    }

    /** Creates an object: evaluates the arguments into locals first, then `new`, `dup` and `invokespecial <init>`. */
    private fun construct(binding: ResolvedConstructor, arguments: List<Expression>) {
        val type = jvmClassName(binding.owner)
        val parameters = binding.declaration?.parameters.orEmpty()
        val argumentLocals = arguments.zip(parameters).map { (argument, parameter) ->
            val parameterType = parameter.type.typeName()
            val slot = code.local(parameterType)
            expressionAs(argument, parameterType)
            code.store(parameterType, slot)
            Local(parameterType, slot)
        }
        code.emit("new $type", pushes = 1)
        code.emit("dup", pops = 1, pushes = 2)
        for (local in argumentLocals) code.load(local.type, local.slot)
        val argumentSlots = argumentLocals.sumOf { slots(it.type) }
        val markers = classes.markers(binding.declaration)
        repeat(markers) { code.emit("aconst_null", pushes = 1) }
        code.emit("invokespecial $type/<init>${classes.constructorDescriptor(binding.declaration)}", pops = 1 + argumentSlots + markers)
    }

    /** Generates `invokevirtual` of a user method on [receiver], or on `this` when the receiver is null. */
    private fun invokeMethod(binding: ResolvedMethod, receiver: Expression?, arguments: List<Expression>) {
        val method = binding.declaration
        val result = method.resultType()
        loadReceiver(receiver)
        var argumentSlots = 0
        for ((argument, parameter) in arguments.zip(method.parameters)) {
            val type = parameter.type.typeName()
            expressionAs(argument, type)
            argumentSlots += slots(type)
        }
        code.emit(
            "invokevirtual ${jvmClassName(binding.owner)}/${method.jvmSignature()}",
            pops = 1 + argumentSlots, pushes = slots(result),
        )
    }

    /** Pushes [receiver], or `this` when it is null. */
    private fun loadReceiver(receiver: Expression?) {
        if (receiver == null) code.load(owner, 0) else expression(receiver)
    }

    /** Throws a [GenerationException] with [message] at the start of [node]. */
    fun fail(node: AstNode, message: String): Nothing = throw GenerationException(message, node.span.start)
}
