package team.niiby.compiler.lexer

/**
 * Error in the source text found by the lexer.
 * Takes a message and the [position] of the error; the message ends with `line:column`.
 */
class LexerException(
    message: String,
    val position: SourcePosition,
) : RuntimeException("$message at ${position.line}:${position.column}")
