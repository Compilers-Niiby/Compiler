package team.niiby.compiler.parser

import team.niiby.compiler.lexer.SourceSpan
import team.niiby.compiler.lexer.TokenType

/** Base type of every node in the syntax tree. Every node keeps its [span] in the source. */
sealed interface AstNode {
    val span: SourceSpan
}

/** The root of the tree: all [classes] of the program. */
data class Program(
    val classes: List<ClassDeclaration>,
    override val span: SourceSpan,
) : AstNode

/** A type as written in the source: its [name] and type [arguments], such as `List[Integer]`. */
data class TypeReference(
    val name: String,
    val arguments: List<TypeReference>,
    override val span: SourceSpan,
) : AstNode

/** A class: its [type], optional [parent] after `extends`, and its [members]. */
data class ClassDeclaration(
    val type: TypeReference,
    val parent: TypeReference?,
    val members: List<MemberDeclaration>,
    override val span: SourceSpan,
) : AstNode

/** A member of a class: a field, a method or a constructor. */
sealed interface MemberDeclaration : AstNode
/** A statement inside a method or constructor body. */
sealed interface Statement : AstNode
/** An expression that produces a value. */
sealed interface Expression : AstNode
/** A method body: a [Block] or an [ExpressionBody]. */
sealed interface MethodBody : AstNode

/** `var name : initializer`, a field or a local variable whose type comes from the initializer. */
data class VariableDeclaration(
    val name: String,
    val initializer: Expression,
    override val span: SourceSpan,
) : MemberDeclaration, Statement

/** A method or constructor parameter: `name : Type`. */
data class Parameter(
    val name: String,
    val type: TypeReference,
    override val span: SourceSpan,
) : AstNode

/** A method: name, parameters, optional return type and body. The body is null for a forward declaration. */
data class MethodDeclaration(
    val name: String,
    val parameters: List<Parameter>,
    val returnType: TypeReference?,
    val body: MethodBody?,
    override val span: SourceSpan,
) : MemberDeclaration

/** A constructor `this(parameters) is … end`. */
data class ConstructorDeclaration(
    val parameters: List<Parameter>,
    val body: Block,
    override val span: SourceSpan,
) : MemberDeclaration

/** A sequence of statements. */
data class Block(
    val statements: List<Statement>,
    override val span: SourceSpan,
) : MethodBody, Statement

/** A short method body `=> expression`. */
data class ExpressionBody(
    val expression: Expression,
    override val span: SourceSpan,
) : MethodBody

/** `target := value`, where the target is a name or a member. */
data class AssignmentStatement(
    val target: Expression,
    val value: Expression,
    override val span: SourceSpan,
) : Statement

/** `while condition loop body end`. */
data class WhileStatement(
    val condition: Expression,
    val body: Block,
    override val span: SourceSpan,
) : Statement

/** `for variable in iterable loop body end`. */
data class ForStatement(
    val variable: String,
    val iterable: Expression,
    val body: Block,
    override val span: SourceSpan,
) : Statement

/** `if condition then … [else …] end`. The else branch is null when absent. */
data class IfStatement(
    val condition: Expression,
    val thenBranch: Block,
    val elseBranch: Block?,
    override val span: SourceSpan,
) : Statement

/** `return` with an optional value. */
data class ReturnStatement(
    val value: Expression?,
    override val span: SourceSpan,
) : Statement

/** An expression used as a statement, such as a call. */
data class ExpressionStatement(
    val expression: Expression,
    override val span: SourceSpan,
) : Statement

/** A name, such as a variable, a field, a method or a class, with optional type arguments. */
data class NameExpression(
    val name: String,
    val typeArguments: List<TypeReference>,
    override val span: SourceSpan,
) : Expression

/** The current object, `this`. */
data class ThisExpression(override val span: SourceSpan) : Expression

/** A literal value: integer, real, boolean or string, with its token kind. */
data class LiteralExpression(
    val lexeme: String,
    val kind: TokenType,
    override val span: SourceSpan,
) : Expression

/** Member access `receiver.name`. */
data class MemberExpression(
    val receiver: Expression,
    val name: String,
    override val span: SourceSpan,
) : Expression

/** A call: the callee and its arguments. */
data class CallExpression(
    val callee: Expression,
    val arguments: List<Expression>,
    override val span: SourceSpan,
) : Expression

/** A unary `+` or `-` applied to an operand. */
data class UnaryExpression(
    val operator: TokenType,
    val operand: Expression,
    override val span: SourceSpan,
) : Expression

/** A binary operation `left operator right`. */
data class BinaryExpression(
    val left: Expression,
    val operator: TokenType,
    val right: Expression,
    override val span: SourceSpan,
) : Expression

/** An expression in parentheses. */
data class GroupedExpression(
    val expression: Expression,
    override val span: SourceSpan,
) : Expression


