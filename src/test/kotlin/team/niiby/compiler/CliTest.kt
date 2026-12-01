package team.niiby.compiler

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Starts the compiler and generated constructor launcher in separate JVMs. */
class CliTest {
    @TempDir
    lateinit var directory: Path
    private data class Result(val exitCode: Int, val lines: List<String>)

    private fun compiler(vararg args: String, input: String = ""): Result {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(java, "-Xverify:all", "-cp", System.getProperty("java.class.path"),
            "team.niiby.compiler.MainKt", *args).redirectErrorStream(true).start()
        try {
            process.outputStream.bufferedWriter().use { it.write(input) }
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "compiler did not finish")
            val output = process.inputStream.bufferedReader().use { it.readText() }
            return Result(process.exitValue(), output.lines().filter { it.isNotEmpty() })
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun source(text: String): String = Files.createTempFile(directory, "program-", ".o").also {
        Files.writeString(it, text)
    }.toString()

    @Test
    fun `selected constructor runs without implicitly calling main`() {
        val file = source("class First is this is println(1) end end class Second is this is println(2) end method main is println(99) end end")
        assertEquals(Result(0, listOf("1")), compiler("--run", file, "First"))
        assertEquals(Result(0, listOf("2")), compiler("--run", file, "Second"))
        assertEquals(1, compiler("--run", file, "Missing").exitCode)
    }

    @Test
    fun `constructors receive typed arguments and may read console input`() {
        val file = source("class Start is this is println(readInteger().Plus(readInteger())) end this(a : Integer, b : Real, c : Boolean) is println(a) println(b) println(c) end end")
        assertEquals(Result(0, listOf("12")), compiler("--run", file, "Start", input = "7 5\n"))
        assertEquals(Result(0, listOf("-2", "1.5", "true")), compiler("--run", file, "Start", "-2", "1.5", "true"))
    }

    @Test
    fun `overload selection tries all signatures and detects ambiguity in either order`() {
        val integer = "this(v : Integer) is println(1) end"
        val real = "this(v : Real) is println(2) end"
        for (constructors in listOf("$integer $real", "$real $integer")) {
            val file = source("class Start is $constructors end")
            assertEquals(Result(0, listOf("2")), compiler("--run", file, "Start", "1.5"))
            val ambiguous = compiler("--run", file, "Start", "1")
            assertEquals(1, ambiguous.exitCode)
            assertTrue(ambiguous.lines.single().startsWith("Ambiguous constructor for Start"))
        }
        val file = source("class Start is $integer this(v : Boolean) is println(v) end end")
        assertEquals(Result(0, listOf("1")), compiler("--run", file, "Start", "7"))
        assertEquals(Result(0, listOf("false")), compiler("--run", file, "Start", "false"))
    }

    @Test
    fun `invalid booleans numbers and counts do not execute constructors`() {
        val file = source("class Start is this(v : Boolean) is println(v) end end")
        for (literal in listOf("true", "false")) {
            assertEquals(Result(0, listOf(literal)), compiler("--run", file, "Start", literal))
        }
        for (arguments in listOf(listOf("banana"), listOf("TRUE"), emptyList(), listOf("true", "false"))) {
            val result = compiler("--run", file, "Start", *arguments.toTypedArray())
            assertEquals(Result(1, listOf("No matching constructor for Start; expected (Boolean)")), result)
        }
        val real = source("class Start is this(v : Real) is println(v) end end")
        for (argument in listOf("x", "NaN", "Infinity", "1e309")) {
            assertEquals(1, compiler("--run", real, "Start", argument).exitCode)
        }
    }

    @Test
    fun `forward definition is emitted once and virtual dispatch is preserved`() {
        val file = source("""
            class Parent is
                method value(p : Integer) : Integer
                method call : Integer => value(3)
                method value(actual : Integer) : Integer => actual.Plus(1)
            end
            class Child extends Parent is method value(p : Integer) : Integer => p.Plus(2) end
            class Start is this is println(Child().call) end end
        """.trimIndent())
        assertEquals(Result(0, listOf("5")), compiler("--run", file, "Start"))
    }

    @Test
    fun `empty program can be analyzed and generated but cannot be launched`() {
        assertEquals(Result(0, listOf("Program @ 1:1")), compiler("--analyze", input = ""))
        val file = source("")
        assertEquals(0, compiler("--generate", file, directory.resolve("classes").toString()).exitCode)
        val missing = compiler("--run", file, "Start")
        assertEquals(1, missing.exitCode)
        assertTrue(missing.lines.single().contains("Unknown initial class 'Start'"))
        assertEquals(Result(0, emptyList()), compiler("--run", source("class Start is end"), "Start"))
    }

    @Test
    fun `compiler options and source errors are reported`() {
        assertEquals(2, compiler("--bogus", "unused.o").exitCode)
        assertEquals(2, compiler("--run").exitCode)
        assertEquals(2, compiler("--run", "unused.o").exitCode)
        assertEquals(2, compiler("--generate", "a.o", "out", "extra").exitCode)
        val missing = compiler("--run", directory.resolve("missing.o").toString(), "Start")
        assertEquals(1, missing.exitCode)
        assertTrue(missing.lines.single().startsWith("I/O error"))
        val semantic = compiler("--run", source("class Start is method value : Integer => true end"), "Start")
        assertEquals(1, semantic.exitCode)
        assertTrue(semantic.lines.single().startsWith("Semantic error: Expected Integer, found Boolean"))
    }
}
