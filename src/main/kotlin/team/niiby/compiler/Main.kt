package team.niiby.compiler

import team.niiby.compiler.analyzer.Analyzer
import team.niiby.compiler.analyzer.Optimizer
import team.niiby.compiler.analyzer.SemanticException
import team.niiby.compiler.generator.GenerationException
import team.niiby.compiler.generator.JasminGenerator
import team.niiby.compiler.generator.JvmGenerator
import team.niiby.compiler.generator.jvmClassName
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import kotlin.io.path.readText
import kotlin.system.exitProcess
import team.niiby.compiler.lexer.Lexer
import team.niiby.compiler.lexer.LexerException
import team.niiby.compiler.lexer.Token
import team.niiby.compiler.parser.AstPrinter
import team.niiby.compiler.parser.Parser
import team.niiby.compiler.parser.ParserException
import team.niiby.compiler.parser.Program

/** Usage text printed for --help and for invalid command-line options. */
private const val USAGE = "Usage: compiler [--tokens|--parse|--analyze|--optimize] [source-file]\n" +
    "       compiler (--generate|--jasmin) [source-file] [output-directory]\n" +
    "       compiler --run source-file class-name [program-arguments...]"
/** Command-line modes; each runs the pipeline up to a different stage. */
private val MODES = setOf("--tokens", "--parse", "--analyze", "--optimize", "--generate", "--jasmin", "--run")
/** Default folder for `.class` files written by --generate. */
private const val DEFAULT_CLASS_OUTPUT = "target/generated-classes"
/** Default folder for `.j` files written by --jasmin. */
private const val DEFAULT_JASMIN_OUTPUT = "target/jasmin"

/**
 * Entry point of the compiler. Takes a mode, a source file (or standard input) and mode-specific arguments.
 * Prints the result of the chosen stage; exits with code 1 on a compilation error and 2 on invalid options.
 */
fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--help"))) {
        println(USAGE)
        println("Most modes can read O code from standard input. The default mode is --tokens.")
        println("--generate assembles JVM class files with Jasmin. The default output is $DEFAULT_CLASS_OUTPUT.")
        println("--jasmin writes the assembly source to $DEFAULT_JASMIN_OUTPUT by default.")
        return
    }

    val option = args.firstOrNull()?.takeIf { it in MODES }
    val mode = option ?: "--tokens"
    val operands = if (option == null) args.toList() else args.drop(1)
    val files = if (mode == "--run") operands.take(1) else operands
    val programArguments = if (mode == "--run") operands.drop(2) else emptyList()
    val writesOutput = mode == "--generate" || mode == "--jasmin"
    val maxFiles = if (writesOutput) 2 else 1
    if (files.size > maxFiles || files.any { it.startsWith("--") } || mode == "--run" && (operands.size < 2 || operands[1].startsWith("--"))) {
        System.err.println(USAGE)
        exitProcess(2)
    }

    try {
        val source = if (files.isEmpty()) {
            System.`in`.bufferedReader().readText()
        } else {
            Path.of(files.first()).readText()
        }
        val tokens = Lexer(source).tokenize()
        if (mode != "--tokens") {
            val program = Parser(tokens).parse()
            when (mode) {
                "--generate" -> {
                    val output = Path.of(files.getOrNull(1) ?: DEFAULT_CLASS_OUTPUT)
                    writeGeneratedFiles(output, JvmGenerator().generate(program))
                }
                "--jasmin" -> {
                    val output = Path.of(files.getOrNull(1) ?: DEFAULT_JASMIN_OUTPUT)
                    val sources = JasminGenerator().generate(program).mapValues { (_, source) -> source.toByteArray() }
                    writeGeneratedFiles(output, sources)
                }
                "--run" -> {
                    val status = runProgram(program, operands[1], programArguments)
                    if (status != 0) exitProcess(status)
                }
                else -> {
                    if (mode != "--parse") Analyzer().analyze(program)
                    print(AstPrinter().print(if (mode == "--optimize") Optimizer().optimize(program) else program))
                }
            }
        } else printTokens(tokens)
    } catch (error: SemanticException) {
        System.err.println("Semantic error: ${error.message}")
        exitProcess(1)
    } catch (error: LexerException) {
        System.err.println("Lexical error: ${error.message}")
        exitProcess(1)
    } catch (error: ParserException) {
        System.err.println("Syntax error: ${error.message}")
        exitProcess(1)
    } catch (error: GenerationException) {
        System.err.println("Generation error: ${error.message}")
        exitProcess(1)
    } catch (error: IOException) {
        val kind = if (writesOutput || mode == "--run") "I/O" else "Input"
        System.err.println("$kind error: ${error.message}")
        exitProcess(1)
    } catch (error: InvalidPathException) {
        System.err.println("Input error: ${error.message}")
        exitProcess(1)
    }
}

/**
 * Compiles [program], writes its classes to a temporary folder and runs [initialClass] on the JVM with [arguments].
 * Returns the exit code of the program; the temporary folder is deleted afterwards.
 */
private fun runProgram(program: Program, initialClass: String, arguments: List<String>): Int {
    val generated = JvmGenerator().generate(program)
    if (program.classes.none { it.type.name == initialClass }) {
        throw GenerationException("Unknown initial class '$initialClass'", program.span.start)
    }
    val entryPoint = jvmClassName(initialClass)
    val output = Files.createTempDirectory("o-run-")
    try {
        writeGeneratedFiles(output, generated)
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        return ProcessBuilder(listOf(java.toString(), "-cp", output.toString(), entryPoint) + arguments).inheritIO().start().waitFor()
    } finally {
        for (name in generated.keys) Files.deleteIfExists(output.resolve(name))
        Files.deleteIfExists(output)
    }
}

/**
 * Writes [generated] files (name to contents) into the [output] folder.
 * Writes them to a temporary folder first and then moves them, so no half-written file is left.
 */
private fun writeGeneratedFiles(output: Path, generated: Map<String, ByteArray>) {
    Files.createDirectories(output)
    val staging = Files.createTempDirectory(output, ".compiler-")
    try {
        for ((name, bytes) in generated) Files.write(staging.resolve(name), bytes, CREATE_NEW, WRITE)
        for (name in generated.keys) Files.move(staging.resolve(name), output.resolve(name), REPLACE_EXISTING)
    } finally {
        for (name in generated.keys) Files.deleteIfExists(staging.resolve(name))
        Files.deleteIfExists(staging)
    }
}

/** Prints [tokens] as a table: type, line:column and lexeme, with special characters escaped. */
private fun printTokens(tokens: List<Token>) {
    println("%-20s %-18s %s".format("TYPE", "POSITION", "LEXEME"))
    println("-".repeat(62))
    for (token in tokens) {
        val displayedLexeme = token.lexeme
            .replace("\\", "\\\\")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        println(
            "%-20s %-18s %s".format(
                token.type,
                "${token.line}:${token.column}",
                if (displayedLexeme.isEmpty()) "<empty>" else displayedLexeme,
            ),
        )
    }
}
