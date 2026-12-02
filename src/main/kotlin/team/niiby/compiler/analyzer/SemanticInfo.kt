package team.niiby.compiler.analyzer

import java.util.IdentityHashMap
import team.niiby.compiler.parser.AstNode
import team.niiby.compiler.parser.ConstructorDeclaration
import team.niiby.compiler.parser.Expression
import team.niiby.compiler.parser.MethodDeclaration

/** Type of an expression or method that produces no value. */
internal const val NO_VALUE_TYPE = "<no-value>"
/** Type of a string literal. */
internal const val STRING_VALUE_TYPE = "java.lang.String"

/**
 * Decisions of the analyzer for the code generator, keyed by AST node identity.
 * The generator reads these tables instead of computing types and calls again.
 */
internal class SemanticInfo {
    /** Type of every expression. */
    val types = IdentityHashMap<Expression, String>()
    /** Field each field read or assignment refers to. */
    val fields = IdentityHashMap<AstNode, ResolvedField>()
    /** Method each call refers to, after overload resolution. */
    val methods = IdentityHashMap<AstNode, ResolvedMethod>()
    /** Constructor each object creation refers to. */
    val constructors = IdentityHashMap<AstNode, ResolvedConstructor>()
    /** Calls of the built-in console functions. */
    val consoleCalls = IdentityHashMap<AstNode, ConsoleCall>()
}

/** The built-in console functions: `readInteger()` and `println(value)`. */
internal enum class ConsoleCall { READ_INTEGER, PRINTLN }

/** A field: the class that declares it, its name and its type. */
internal data class ResolvedField(val owner: String, val name: String, val type: String)
/** A method: the class that declares it and its declaration. */
internal data class ResolvedMethod(val owner: String, val declaration: MethodDeclaration)
/** A constructor: its class and declaration, or null for the default constructor. */
internal data class ResolvedConstructor(val owner: String, val declaration: ConstructorDeclaration?)
