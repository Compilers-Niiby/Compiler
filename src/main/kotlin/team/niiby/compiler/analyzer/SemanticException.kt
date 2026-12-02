package team.niiby.compiler.analyzer

import team.niiby.compiler.lexer.SourcePosition

/**
 * Semantic error found by the analyzer, such as a wrong type or an unknown name.
 * Takes a message and the [position] of the error; the message ends with `line:column`.
 */
class SemanticException(
    message: String,
    val position: SourcePosition,
) : RuntimeException("$message at ${position.line}:${position.column}")