package team.niiby.compiler.parser

import team.niiby.compiler.lexer.TokenType

/**
 * Returns true if execution can reach the end of this statement.
 * Returns false after `return`, when both branches of an `if` return, and for `while true`.
 */
internal fun Statement.canCompleteNormally(): Boolean = when (this) {
    is ReturnStatement -> false
    is Block -> statements.all { it.canCompleteNormally() }
    is IfStatement -> when (condition.booleanConstant()) {
        true -> thenBranch.canCompleteNormally()
        false -> elseBranch?.canCompleteNormally() ?: true
        null -> thenBranch.canCompleteNormally() || (elseBranch?.canCompleteNormally() ?: true)
    }
    is WhileStatement -> condition.booleanConstant() != true
    else -> true
}

/**
 * Returns the value of this expression if it is the literal `true` or `false`, also in parentheses.
 * Returns null for any other expression.
 */
internal fun Expression.booleanConstant(): Boolean? = when (this) {
    is LiteralExpression -> if (kind == TokenType.BOOLEAN_LITERAL) lexeme.toBooleanStrictOrNull() else null
    is GroupedExpression -> expression.booleanConstant()
    else -> null
}
