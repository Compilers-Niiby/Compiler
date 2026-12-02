package team.niiby.compiler.lexer

/** A place in the source: character [offset] from the start, [line] and [column], both counted from 1. */
data class SourcePosition(
    val offset: Int,
    val line: Int,
    val column: Int,
)

/** A range of the source text from [start] to [end]. */
data class SourceSpan(
    val start: SourcePosition,
    val end: SourcePosition,
)

/** One token of the source: its [type], its text ([lexeme]) and where it is ([span]). */
data class Token(
    val type: TokenType,
    val lexeme: String,
    val span: SourceSpan,
) {
    /** Line where the token starts. */
    val line: Int get() = span.start.line
    /** Column where the token starts. */
    val column: Int get() = span.start.column
}
