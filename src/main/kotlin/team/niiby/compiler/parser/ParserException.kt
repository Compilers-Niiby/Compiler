package team.niiby.compiler.parser

import team.niiby.compiler.lexer.SourcePosition

/**
 * Syntax error found by the parser.
 * Takes a message and the [position] of the error; the message ends with `line:column`.
 */
class ParserException(
    message: String,
    val position: SourcePosition,
) : RuntimeException("$message at ${position.line}:${position.column}")
