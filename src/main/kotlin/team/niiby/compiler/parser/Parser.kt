package team.niiby.compiler.parser

import team.niiby.compiler.lexer.SourceSpan
import team.niiby.compiler.lexer.Token
import team.niiby.compiler.lexer.TokenType

/**
 * Builds the abstract syntax tree of an O program by recursive descent.
 * Takes the token list from the lexer, which must end with exactly one EOF token.
 */
class Parser(private val tokens: List<Token>) {
    private var index = 0

    init {
        require(tokens.isNotEmpty() && tokens.last().type == TokenType.EOF) {
            "The token stream must end with EOF"
        }
        require(tokens.dropLast(1).none { it.type == TokenType.EOF }) {
            "EOF must appear only at the end of the token stream"
        }
    }

    /**
     * Parses classes until EOF.
     * Returns the root node [Program]; throws [ParserException] on a syntax error.
     */
    fun parse(): Program {
        val classes = mutableListOf<ClassDeclaration>()
        while (!check(TokenType.EOF)) {
            classes.add(parseClass())
        }
        return Program(classes, SourceSpan(classes.firstOrNull()?.span?.start ?: peek().span.start,
            classes.lastOrNull()?.span?.end ?: peek().span.end))
    }

    /**
     * Parses `class Name [extends Parent] is … end`, choosing each member by its first token.
     * Returns the [ClassDeclaration] with its fields, methods and constructors.
     */
    private fun parseClass(): ClassDeclaration {
        val start = consume(TokenType.CLASS, "'class'")
        val type = parseType()
        val parent = if (match(TokenType.EXTENDS)) parseType() else null
        consume(TokenType.IS, "'is' before class members")
        val members = mutableListOf<MemberDeclaration>()
        while (!check(TokenType.END)) {
            members.add(
                when (peek().type) {
                    TokenType.VAR -> parseVariable()
                    TokenType.METHOD -> parseMethod()
                    TokenType.THIS -> parseConstructor()
                    TokenType.EOF -> fail("Expected 'end' to close the class")
                    else -> fail("Expected a field, method, constructor, or 'end'")
                },
            )
        }
        val end = consume(TokenType.END, "'end' after class members")
        return ClassDeclaration(type, parent, members, SourceSpan(start.span.start, end.span.end))
    }

    /**
     * Parses a type name with optional type arguments, such as `Integer` or `List[Real]`.
     * Returns a [TypeReference].
     */
    private fun parseType(): TypeReference {
        val name = consume(TokenType.IDENTIFIER, "a type name")
        val arguments = parseTypeArguments()
        return TypeReference(name.lexeme, arguments, SourceSpan(name.span.start, previous().span.end))
    }

    /**
     * Parses type arguments in square brackets, if present.
     * Returns them as a list, or an empty list when there are none.
     */
    private fun parseTypeArguments(): List<TypeReference> {
        if (!match(TokenType.LEFT_BRACKET)) return emptyList()
        val arguments = mutableListOf<TypeReference>()
        do {
            arguments.add(parseType())
        } while (match(TokenType.COMMA))
        consume(TokenType.RIGHT_BRACKET, "']' after type arguments")
        return arguments
    }

    /**
     * Parses `var name : initializer`.
     * Returns a [VariableDeclaration], used both for fields and for local variables.
     */
    private fun parseVariable(): VariableDeclaration {
        val start = consume(TokenType.VAR, "'var'")
        val name = consume(TokenType.IDENTIFIER, "a variable name")
        consume(TokenType.COLON, "':' before a variable initializer")
        val initializer = parseExpression()
        return VariableDeclaration(name.lexeme, initializer, SourceSpan(start.span.start, initializer.span.end))
    }

    /**
     * Parses a method header and its body: `is … end`, `=> expression`, or none for a forward declaration.
     * Returns a [MethodDeclaration]; its body is null for a forward declaration.
     */
    private fun parseMethod(): MethodDeclaration {
        val start = consume(TokenType.METHOD, "'method'")
        val name = consume(TokenType.IDENTIFIER, "a method name")
        val parameters = parseParameters()
        val returnType = if (match(TokenType.COLON)) parseType() else null
        val body: MethodBody? = when {
            match(TokenType.IS) -> {
                val block = parseBlock()
                consume(TokenType.END, "'end' after the method body")
                block
            }
            match(TokenType.FAT_ARROW) -> {
                val arrow = previous()
                val expression = parseExpression()
                ExpressionBody(expression, SourceSpan(arrow.span.start, expression.span.end))
            }
            peek().type in setOf(TokenType.METHOD, TokenType.VAR, TokenType.THIS, TokenType.END, TokenType.EOF) -> null
            else -> fail("Expected 'is', '=>', or a declaration after the method header")
        }
        return MethodDeclaration(
            name.lexeme,
            parameters,
            returnType,
            body,
            SourceSpan(start.span.start, previous().span.end),
        )
    }

    /**
     * Parses `this(parameters) is … end`.
     * Returns a [ConstructorDeclaration].
     */
    private fun parseConstructor(): ConstructorDeclaration {
        val start = consume(TokenType.THIS, "'this'")
        val parameters = parseParameters()
        consume(TokenType.IS, "'is' before the constructor body")
        val body = parseBlock()
        val end = consume(TokenType.END, "'end' after the constructor body")
        return ConstructorDeclaration(parameters, body, SourceSpan(start.span.start, end.span.end))
    }

    /**
     * Parses a parenthesized list of `name : Type` parameters, if present.
     * Returns the parameters, or an empty list when there are no parentheses.
     */
    private fun parseParameters(): List<Parameter> {
        if (!match(TokenType.LEFT_PAREN)) return emptyList()
        val parameters = mutableListOf<Parameter>()
        if (!check(TokenType.RIGHT_PAREN)) {
            do {
                val name = consume(TokenType.IDENTIFIER, "a parameter name")
                consume(TokenType.COLON, "':' before a parameter type")
                val type = parseType()
                parameters.add(Parameter(name.lexeme, type, SourceSpan(name.span.start, type.span.end)))
            } while (match(TokenType.COMMA))
        }
        consume(TokenType.RIGHT_PAREN, "')' after parameters")
        return parameters
    }

    /**
     * Parses statements until `end`, or also until `else` when [stopAtElse] is true.
     * Returns them as a [Block]; does not consume the closing token.
     */
    private fun parseBlock(stopAtElse: Boolean = false): Block {
        val start = peek().span.start
        val statements = mutableListOf<Statement>()
        while (!check(TokenType.END) && !(stopAtElse && check(TokenType.ELSE))) {
            if (check(TokenType.EOF)) fail("Expected 'end' to close the block")
            statements.add(parseStatement())
        }
        val end = statements.lastOrNull()?.span?.end ?: start
        return Block(statements, SourceSpan(start, end))
    }

    /**
     * Chooses the statement by its first token: `var`, `while`, `for`, `if`, `return`, or else an expression.
     * Returns the parsed [Statement].
     */
    private fun parseStatement(): Statement = when (peek().type) {
        TokenType.VAR -> parseVariable()
        TokenType.WHILE -> parseWhile()
        TokenType.FOR -> parseFor()
        TokenType.IF -> parseIf()
        TokenType.RETURN -> parseReturn()
        else -> parseExpressionStatement()
    }

    /**
     * Parses `while condition loop … end`.
     * Returns a [WhileStatement] with the condition and the body.
     */
    private fun parseWhile(): WhileStatement {
        val start = consume(TokenType.WHILE, "'while'")
        val condition = parseExpression()
        consume(TokenType.LOOP, "'loop' after a while condition")
        val body = parseBlock()
        val end = consume(TokenType.END, "'end' after the while body")
        return WhileStatement(condition, body, SourceSpan(start.span.start, end.span.end))
    }

    /**
     * Parses `for name in collection loop … end`.
     * Returns a [ForStatement] with the loop variable, the collection and the body.
     */
    private fun parseFor(): ForStatement {
        val start = consume(TokenType.FOR, "'for'")
        val variable = consume(TokenType.IDENTIFIER, "a for-loop variable")
        consume(TokenType.IN, "'in' after the for-loop variable")
        val iterable = parseExpression()
        consume(TokenType.LOOP, "'loop' after the iterable")
        val body = parseBlock()
        val end = consume(TokenType.END, "'end' after the for body")
        return ForStatement(variable.lexeme, iterable, body, SourceSpan(start.span.start, end.span.end))
    }

    /**
     * Parses `if condition then … [else …] end`.
     * Returns an [IfStatement]; its else branch is null when there is no `else`.
     */
    private fun parseIf(): IfStatement {
        val start = consume(TokenType.IF, "'if'")
        val condition = parseExpression()
        consume(TokenType.THEN, "'then' after an if condition")
        val thenBranch = parseBlock(stopAtElse = true)
        val elseBranch = if (match(TokenType.ELSE)) parseBlock() else null
        val end = consume(TokenType.END, "'end' after the if branches")
        return IfStatement(condition, thenBranch, elseBranch, SourceSpan(start.span.start, end.span.end))
    }

    /**
     * Parses `return`, with a value only if the next token can start an expression.
     * Returns a [ReturnStatement].
     */
    private fun parseReturn(): ReturnStatement {
        val start = consume(TokenType.RETURN, "'return'")
        val value = if (canStartExpression(peek().type)) parseExpression() else null
        return ReturnStatement(value, SourceSpan(start.span.start, value?.span?.end ?: start.span.end))
    }

    /**
     * Parses an expression; if `:=` follows, the expression becomes the target of an assignment.
     * Returns an [AssignmentStatement] or an [ExpressionStatement].
     */
    private fun parseExpressionStatement(): Statement {
        val expression = parseExpression()
        if (!match(TokenType.ASSIGN)) return ExpressionStatement(expression, expression.span)
        if (expression !is MemberExpression &&
            !(expression is NameExpression && expression.typeArguments.isEmpty())
        ) {
            throw ParserException("Expected a variable or member as the assignment target", expression.span.start)
        }
        val value = parseExpression()
        return AssignmentStatement(expression, value, SourceSpan(expression.span.start, value.span.end))
    }

    /**
     * Parses a full expression, starting from the weakest operator level.
     * Returns the root node of the expression.
     */
    private fun parseExpression(): Expression = parseEquality()

    /** Parses `==`, the weakest binary operator. Returns the expression node. */
    private fun parseEquality(): Expression = parseBinary(::parseComparison, TokenType.EQUAL_EQUAL)

    /** Parses `<`, `>`, `<=` and `>=`. Returns the expression node. */
    private fun parseComparison(): Expression = parseBinary(
        ::parseAddition,
        TokenType.LESS,
        TokenType.GREATER,
        TokenType.LESS_EQUAL,
        TokenType.GREATER_EQUAL,
    )

    /** Parses `+` and `-`. Returns the expression node. */
    private fun parseAddition(): Expression = parseBinary(::parseMultiplication, TokenType.PLUS, TokenType.MINUS)

    /** Parses `*` and `/`, which bind tighter than `+` and `-`. Returns the expression node. */
    private fun parseMultiplication(): Expression = parseBinary(::parseUnary, TokenType.STAR, TokenType.SLASH)

    /**
     * Parses a left-associative chain of [operators], reading each side with [operand] (the next, tighter level).
     * Returns a [BinaryExpression] tree, or the single operand when no operator follows.
     */
    private fun parseBinary(operand: () -> Expression, vararg operators: TokenType): Expression {
        var expression = operand()
        while (peek().type in operators) {
            val operator = advance()
            val right = operand()
            expression = BinaryExpression(
                expression,
                operator.type,
                right,
                SourceSpan(expression.span.start, right.span.end),
            )
        }
        return expression
    }

    /**
     * Parses unary `+` or `-` before an operand.
     * Returns a [UnaryExpression], or the operand itself when there is no sign.
     */
    private fun parseUnary(): Expression {
        if (check(TokenType.PLUS) || check(TokenType.MINUS)) {
            val operator = advance()
            val operand = parseUnary()
            return UnaryExpression(operator.type, operand, SourceSpan(operator.span.start, operand.span.end))
        }
        return parsePostfix()
    }

    /**
     * Parses member access `.name` and calls `(arguments)` after a primary expression, repeatedly.
     * Returns the resulting [MemberExpression] or [CallExpression] chain.
     */
    private fun parsePostfix(): Expression {
        var expression = parsePrimary()
        while (true) {
            expression = when {
                match(TokenType.DOT) -> {
                    val name = consume(TokenType.IDENTIFIER, "a member name after '.'")
                    MemberExpression(expression, name.lexeme, SourceSpan(expression.span.start, name.span.end))
                }
                match(TokenType.LEFT_PAREN) -> {
                    val arguments = mutableListOf<Expression>()
                    if (!check(TokenType.RIGHT_PAREN)) {
                        do {
                            arguments.add(parseExpression())
                        } while (match(TokenType.COMMA))
                    }
                    val end = consume(TokenType.RIGHT_PAREN, "')' after arguments")
                    CallExpression(expression, arguments, SourceSpan(expression.span.start, end.span.end))
                }
                else -> return expression
            }
        }
    }

    /**
     * Parses a literal, a name with optional type arguments, `this`, or an expression in parentheses.
     * Returns the expression node; throws [ParserException] if no expression starts here.
     */
    private fun parsePrimary(): Expression = when (peek().type) {
        TokenType.INTEGER_LITERAL, TokenType.REAL_LITERAL, TokenType.BOOLEAN_LITERAL, TokenType.STRING_LITERAL -> {
            val literal = advance()
            LiteralExpression(literal.lexeme, literal.type, literal.span)
        }
        TokenType.IDENTIFIER -> {
            val name = advance()
            val arguments = parseTypeArguments()
            NameExpression(name.lexeme, arguments, SourceSpan(name.span.start, previous().span.end))
        }
        TokenType.THIS -> ThisExpression(advance().span)
        TokenType.LEFT_PAREN -> {
            val start = advance()
            val expression = parseExpression()
            val end = consume(TokenType.RIGHT_PAREN, "')' after the expression")
            GroupedExpression(expression, SourceSpan(start.span.start, end.span.end))
        }
        else -> fail("Expected an expression")
    }

    /** Returns true if a token of [type] can begin an expression. */
    private fun canStartExpression(type: TokenType): Boolean = when (type) {
        TokenType.INTEGER_LITERAL, TokenType.REAL_LITERAL, TokenType.BOOLEAN_LITERAL, TokenType.STRING_LITERAL,
        TokenType.IDENTIFIER, TokenType.THIS, TokenType.LEFT_PAREN, TokenType.PLUS, TokenType.MINUS,
        -> true
        else -> false
    }

    /** Returns the current token without consuming it. */
    private fun peek(): Token = tokens[index]

    /** Returns the most recently consumed token. */
    private fun previous(): Token = tokens[index - 1]

    /** Returns true if the current token has the given [type]. */
    private fun check(type: TokenType): Boolean = peek().type == type

    /** Consumes the current token and returns it. */
    private fun advance(): Token = tokens[index++]

    /**
     * Consumes the current token if it has the given [type].
     * Returns true if it was consumed.
     */
    private fun match(type: TokenType): Boolean {
        if (!check(type)) return false
        advance()
        return true
    }

    /**
     * Consumes the current token if it has the given [type] and returns it.
     * Otherwise throws [ParserException] that names what was [expected].
     */
    private fun consume(type: TokenType, expected: String): Token {
        if (check(type)) return advance()
        fail("Expected $expected")
    }

    /** Throws a [ParserException] with [message] at the position of the current token. */
    private fun fail(message: String): Nothing {
        val token = peek()
        val found = if (token.type == TokenType.EOF) "end of input" else "'${token.lexeme}'"
        throw ParserException("$message, found $found", token.span.start)
    }
}
