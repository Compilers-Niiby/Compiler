package team.niiby.compiler.generator

import team.niiby.compiler.lexer.SourcePosition

/**
 * Error during code generation or assembly.
 * Takes a message and the [position] in the source; the message ends with `line:column`.
 */
class GenerationException(message: String, position: SourcePosition) :
    RuntimeException("$message at ${position.line}:${position.column}")
