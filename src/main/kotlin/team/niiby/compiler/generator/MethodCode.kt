package team.niiby.compiler.generator

import team.niiby.compiler.analyzer.NO_VALUE_TYPE

/** Collects the Jasmin instructions of one method and tracks the operand stack depth and local slots. */
internal class MethodCode {
    /** Instructions and labels in order. */
    private val lines = mutableListOf<String>()
    /** `.catch` directives, written after the instructions. */
    private val catches = mutableListOf<String>()
    /** Stack depth expected at each label, to check that all jumps agree. */
    private val labelDepths = mutableMapOf<String, Int>()
    /** Number of the next generated label. */
    private var nextLabel = 0
    /** Current stack depth, or null after `return`, `athrow` or `goto` when the next code is unreachable. */
    private var depth: Int? = 0
    /** Largest stack depth seen, written as `.limit stack`. */
    private var maxStack = 0
    /** Number of local slots used, written as `.limit locals`. */
    private var maxLocals = 0

    /** Reserves slots for a local of [type] and returns its first slot. */
    fun local(type: String): Int = maxLocals.also { maxLocals += slots(type) }

    /** Returns a new unique label name. */
    fun label(): String = "L${nextLabel++}"

    /** Places [label] here and checks that the stack depth matches every jump to it. */
    fun place(label: String) {
        val incoming = labelDepths[label]
        if (depth != null && incoming != null) check(depth == incoming) { "Inconsistent stack at $label" }
        val atLabel = checkNotNull(incoming ?: depth) { "Unreachable label $label" }
        depth = atLabel
        labelDepths[label] = atLabel
        lines.add("$label:")
    }

    /**
     * Adds [instruction], which removes [pops] stack slots and adds [pushes].
     * Updates the depth and fails on an unreachable instruction or a stack underflow.
     */
    fun emit(instruction: String, pops: Int = 0, pushes: Int = 0) {
        val before = checkNotNull(depth) { "Unreachable instruction: $instruction" }
        check(before >= pops) { "Stack underflow at $instruction" }
        val after = before - pops + pushes
        depth = after
        maxStack = maxOf(maxStack, after)
        lines.add("    $instruction")
    }

    /** Adds a conditional jump to [label] and records the stack depth expected there. */
    fun branch(instruction: String, label: String, pops: Int) {
        emit("$instruction $label", pops)
        val previous = labelDepths.putIfAbsent(label, checkNotNull(depth))
        check(previous == null || previous == depth) { "Inconsistent stack at $label" }
    }

    /** Adds an unconditional `goto_w` to [label]; the next code is unreachable until a label is placed. */
    fun jump(label: String) {
        branch("goto_w", label, 0)
        depth = null
    }

    /**
     * Jumps to [target] when the condition is true, at any distance.
     * Conditional jumps are short, so the inverted [inverseInstruction] skips a wide `goto_w` to [target].
     */
    fun wideBranch(inverseInstruction: String, target: String, pops: Int) {
        val skip = label()
        branch(inverseInstruction, skip, pops)
        jump(target)
        place(skip)
    }

    /** Adds an instruction that ends the path, such as `return` or `athrow`; the stack must be empty after it. */
    fun terminate(instruction: String, pops: Int = 0) {
        emit(instruction, pops)
        check(depth == 0)
        depth = null
    }

    /** Pushes the local in slot [index]: `iload`, `dload` or `aload` by [type]. */
    fun load(type: String, index: Int) = emit("${instructionPrefix(type)}load $index", pushes = slots(type))

    /** Stores the value on the stack into slot [index]. */
    fun store(type: String, index: Int) = emit("${instructionPrefix(type)}store $index", pops = slots(type))

    /** Drops a value of [type] from the stack: `pop` or `pop2` for a Real. */
    fun discard(type: String) {
        when (slots(type)) {
            1 -> emit("pop", pops = 1)
            2 -> emit("pop2", pops = 2)
        }
    }

    /** Replaces the object on the stack with its field [name] of [type] (`getfield`). */
    fun readField(owner: String, name: String, type: String) =
        emit("getfield ${jvmClassName(owner)}/$name ${descriptor(type)}", pops = 1, pushes = slots(type))

    /** Stores the value on the stack into field [name] of the object below it (`putfield`). */
    fun writeField(owner: String, name: String, type: String) =
        emit("putfield ${jvmClassName(owner)}/$name ${descriptor(type)}", pops = 1 + slots(type))

    /** Returns a value of [type], or plain `return` when there is no value. */
    fun returnValue(type: String) {
        if (type == NO_VALUE_TYPE) terminate("return") else terminate("${instructionPrefix(type)}return", slots(type))
    }

    /** Boxes a primitive on the stack into Integer, Double or Boolean; does nothing for references. */
    fun box(type: String) {
        val wrapper = boxedClass(type) ?: return
        emit("invokestatic $wrapper/valueOf(${descriptor(type)})L$wrapper;", pops = slots(type), pushes = 1)
    }

    /** Boxes a value of type [actual] when [expected] is a reference type. */
    fun coerce(actual: String, expected: String) {
        if (boxedClass(expected) == null && expected != NO_VALUE_TYPE) box(actual)
    }

    /** Pushes the string [value], escaped for Jasmin (`ldc_w`). */
    fun string(value: String) {
        val escaped = buildString {
            for (character in value) {
                when (character) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    in ' '..'~' -> append(character)
                    else -> append("\\u").append(character.code.toString(16).padStart(4, '0'))
                }
            }
        }
        emit("ldc_w \"$escaped\"", pushes = 1)
    }

    /** Throws an `IllegalStateException` with [message] at run time. */
    fun failure(message: String) {
        emit("new java/lang/IllegalStateException", pushes = 1)
        emit("dup", pops = 1, pushes = 2)
        string(message)
        emit("invokespecial java/lang/IllegalStateException/<init>(Ljava/lang/String;)V", pops = 2)
        terminate("athrow", 1)
    }

    /**
     * Catches [exception] thrown between labels [from] and [to] and continues at [handler].
     * The handler starts with the caught exception as the only stack value.
     */
    fun catchBlock(exception: String, from: String, to: String, handler: String) {
        labelDepths[handler] = 1
        catches.add("    .catch $exception from $from to $to using $handler")
    }

    /**
     * Returns the whole Jasmin method: `.method` [signature], `.limit stack`, `.limit locals`, the instructions, `.end method`.
     * Fails if the method can reach its end without a return.
     */
    fun render(signature: String, synthetic: Boolean = false): String = buildString {
        check(depth == null) { "Missing return in $signature" }
        appendLine(".method $signature")
        if (synthetic) appendLine("    .synthetic")
        appendLine("    .limit stack $maxStack")
        appendLine("    .limit locals $maxLocals")
        lines.forEach { appendLine(it) }
        catches.forEach { appendLine(it) }
        appendLine(".end method")
    }
}
