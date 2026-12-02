package team.niiby.compiler.lexer

/** Every kind of token the lexer can produce: literals, keywords, symbols and EOF. */
enum class TokenType {
    IDENTIFIER,
    INTEGER_LITERAL,
    REAL_LITERAL,
    BOOLEAN_LITERAL,
    STRING_LITERAL,

    CLASS,
    EXTENDS,
    IS,
    END,
    VAR,
    METHOD,
    THIS,
    WHILE,
    LOOP,
    IF,
    THEN,
    ELSE,
    RETURN,

    FOR,
    IN,

    LEFT_PAREN,
    RIGHT_PAREN,
    LEFT_BRACKET,
    RIGHT_BRACKET,
    COMMA,
    COLON,
    DOT,

    ASSIGN,
    FAT_ARROW,
    PLUS,
    MINUS,
    STAR,
    SLASH,
    LESS,
    GREATER,
    LESS_EQUAL,
    GREATER_EQUAL,
    EQUAL_EQUAL,

    EOF,
}
