package team.niiby.compiler.lexer

/**
 * Takes the character after a backslash in a string literal.
 * Returns the character it stands for, or null if the escape is not supported.
 */
internal fun escapedStringCharacter(character: Char): Char? = when (character) {
    '"', '\\' -> character
    'n' -> '\n'
    'r' -> '\r'
    't' -> '\t'
    else -> null
}

/**
 * Takes a string literal as written in the source, with quotes.
 * Returns its text without the quotes and with escape sequences replaced.
 */
internal fun decodeStringLiteral(lexeme: String): String = buildString {
    var index = 1
    while (index < lexeme.lastIndex) {
        val character = lexeme[index++]
        append(if (character == '\\') checkNotNull(escapedStringCharacter(lexeme[index++])) else character)
    }
}
