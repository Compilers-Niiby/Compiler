package team.niiby.compiler.parser

import team.niiby.compiler.lexer.TokenType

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

internal fun Expression.booleanConstant(): Boolean? = when (this) {
    is LiteralExpression -> if (kind == TokenType.BOOLEAN_LITERAL) lexeme.toBooleanStrictOrNull() else null
    is GroupedExpression -> expression.booleanConstant()
    else -> null
}
