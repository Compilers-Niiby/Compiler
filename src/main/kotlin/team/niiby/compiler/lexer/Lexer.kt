package team.niiby.compiler.lexer

/**
 * Splits O source text into tokens.
 * Takes the whole source as a string; [tokenize] returns the token list.
 */
class Lexer(private val source: String) {
    private var index = 0
    private var line = 1
    private var column = 1

    /**
     * Scans the whole source, skipping spaces and comments.
     * Returns all tokens in order, ending with an EOF token; throws [LexerException] on invalid input.
     */
    fun tokenize(): List<Token> = buildList {
        while (true) {
            skipTrivia()
            if (isAtEnd()) {
                val position = position()
                add(Token(TokenType.EOF, "", SourceSpan(position, position)))
                break
            }

            val start = position()
            val token = when {
                current().isIdentifierStart() -> scanIdentifier(start)
                current().isDigit() -> scanNumber(start)
                current() == '"' -> scanString(start)
                else -> scanSymbol(start)
            }
            add(token)
        }
    }

    /** Skips whitespace, line comments and block comments before the next token. */
    private fun skipTrivia() {
        while (!isAtEnd()) {
            when {
                current().isWhitespace() -> advance()
                current() == '/' && peek() == '/' -> skipLineComment()
                current() == '/' && peek() == '*' -> skipBlockComment()
                else -> return
            }
        }
    }

    /** Skips a `//` comment up to the end of the line. */
    private fun skipLineComment() {
        advance()
        advance()
        while (!isAtEnd() && current() != '\n' && current() != '\r') {
            advance()
        }
    }

    /** Skips a block comment; throws [LexerException] if it is not closed. */
    private fun skipBlockComment() {
        val start = position()
        advance()
        advance()
        while (!isAtEnd()) {
            if (current() == '*' && peek() == '/') {
                advance()
                advance()
                return
            }
            advance()
        }
        throw LexerException("Unterminated block comment", start)
    }

    /**
     * Reads a word that begins at [start].
     * Returns a keyword token if the word is in [KEYWORDS], otherwise an IDENTIFIER token.
     */
    private fun scanIdentifier(start: SourcePosition): Token {
        advance()
        while (!isAtEnd() && current().isIdentifierPart()) {
            advance()
        }

        val lexeme = source.substring(start.offset, index)
        val type = KEYWORDS[lexeme] ?: TokenType.IDENTIFIER
        return token(type, lexeme, start)
    }

    /**
     * Reads a number that begins at [start].
     * Returns a REAL_LITERAL if it has a fraction or an exponent, otherwise an INTEGER_LITERAL.
     */
    private fun scanNumber(start: SourcePosition): Token {
        while (!isAtEnd() && current().isDigit()) {
            advance()
        }

        var isReal = false
        if (!isAtEnd() && current() == '.' && peek()?.isDigit() == true) {
            isReal = true
            advance()
            while (!isAtEnd() && current().isDigit()) {
                advance()
            }
        }

        if (!isAtEnd() && (current() == 'e' || current() == 'E')) {
            isReal = true
            val exponentStart = position()
            advance()
            if (!isAtEnd() && (current() == '+' || current() == '-')) {
                advance()
            }
            if (isAtEnd() || !current().isDigit()) {
                throw LexerException("Exponent must contain at least one digit", exponentStart)
            }
            while (!isAtEnd() && current().isDigit()) {
                advance()
            }
        }

        val lexeme = source.substring(start.offset, index)
        val type = if (isReal) TokenType.REAL_LITERAL else TokenType.INTEGER_LITERAL
        return token(type, lexeme, start)
    }

    /**
     * Reads a string literal that begins at [start], checking escape sequences.
     * Returns a STRING_LITERAL token with the quotes kept; throws [LexerException] if it is not closed.
     */
    private fun scanString(start: SourcePosition): Token {
        advance()
        while (!isAtEnd() && current() != '\n' && current() != '\r') {
            when (current()) {
                '"' -> {
                    advance()
                    return token(TokenType.STRING_LITERAL, source.substring(start.offset, index), start)
                }
                '\\' -> {
                    val escape = position()
                    advance()
                    if (isAtEnd() || current() == '\n' || current() == '\r') break
                    if (escapedStringCharacter(current()) == null) {
                        throw LexerException("Invalid string escape '\\${current()}'", escape)
                    }
                }
            }
            advance()
        }
        throw LexerException("Unterminated string literal", start)
    }

    /**
     * Reads an operator or punctuation symbol at [start], trying two-character symbols first.
     * Returns its token; throws [LexerException] for an unknown character.
     */
    private fun scanSymbol(start: SourcePosition): Token {
        val twoCharacterType = when (source.substring(index, minOf(index + 2, source.length))) {
            ":=" -> TokenType.ASSIGN
            "=>" -> TokenType.FAT_ARROW
            "<=" -> TokenType.LESS_EQUAL
            ">=" -> TokenType.GREATER_EQUAL
            "==" -> TokenType.EQUAL_EQUAL
            else -> null
        }
        if (twoCharacterType != null) {
            advance()
            advance()
            return token(twoCharacterType, source.substring(start.offset, index), start)
        }

        val type = SINGLE_CHARACTER_TOKENS[current()]
            ?: throw LexerException("Unexpected character '${current()}'", start)
        advance()
        return token(type, source.substring(start.offset, index), start)
    }

    /** Builds a token of [type] with [lexeme] that spans from [start] to the current position. */
    private fun token(type: TokenType, lexeme: String, start: SourcePosition) =
        Token(type, lexeme, SourceSpan(start, position()))

    /** Returns the character at the current position. */
    private fun current(): Char = source[index]

    /** Returns the character [distance] positions ahead, or null past the end of the source. */
    private fun peek(distance: Int = 1): Char? = source.getOrNull(index + distance)

    /** Returns true when the whole source has been read. */
    private fun isAtEnd(): Boolean = index >= source.length

    /** Returns the current offset, line and column as a [SourcePosition]. */
    private fun position() = SourcePosition(index, line, column)

    /**
     * Moves one character forward and updates the line and column.
     * Treats LF, CR and CRLF as a single line break.
     */
    private fun advance() {
        if (isAtEnd()) return

        when (source[index]) {
            '\r' -> {
                index++
                if (!isAtEnd() && source[index] == '\n') index++
                line++
                column = 1
            }
            '\n' -> {
                index++
                line++
                column = 1
            }
            else -> {
                index++
                column++
            }
        }
    }

    /** Returns true if this character can start an identifier: a letter or `_`. */
    private fun Char.isIdentifierStart() = this == '_' || isLetter()

    /** Returns true if this character can continue an identifier: a letter, a digit or `_`. */
    private fun Char.isIdentifierPart() = this == '_' || isLetterOrDigit()

    private companion object {
        /** Reserved words of O mapped to their token types. */
        val KEYWORDS = mapOf(
            "class" to TokenType.CLASS,
            "extends" to TokenType.EXTENDS,
            "is" to TokenType.IS,
            "end" to TokenType.END,
            "var" to TokenType.VAR,
            "method" to TokenType.METHOD,
            "this" to TokenType.THIS,
            "while" to TokenType.WHILE,
            "loop" to TokenType.LOOP,
            "if" to TokenType.IF,
            "then" to TokenType.THEN,
            "else" to TokenType.ELSE,
            "return" to TokenType.RETURN,
            "true" to TokenType.BOOLEAN_LITERAL,
            "false" to TokenType.BOOLEAN_LITERAL,
            "for" to TokenType.FOR,
            "in" to TokenType.IN,
        )

        /** One-character symbols mapped to their token types. */
        val SINGLE_CHARACTER_TOKENS = mapOf(
            '(' to TokenType.LEFT_PAREN,
            ')' to TokenType.RIGHT_PAREN,
            '[' to TokenType.LEFT_BRACKET,
            ']' to TokenType.RIGHT_BRACKET,
            ',' to TokenType.COMMA,
            ':' to TokenType.COLON,
            '.' to TokenType.DOT,
            '+' to TokenType.PLUS,
            '-' to TokenType.MINUS,
            '*' to TokenType.STAR,
            '/' to TokenType.SLASH,
            '<' to TokenType.LESS,
            '>' to TokenType.GREATER,
        )
    }
}
