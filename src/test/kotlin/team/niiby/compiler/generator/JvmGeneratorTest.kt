package team.niiby.compiler.generator

import java.io.ByteArrayOutputStream
import jasmin.ClassFile
import team.niiby.compiler.analyzer.Analyzer
import team.niiby.compiler.analyzer.Optimizer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import team.niiby.compiler.analyzer.SemanticException
import team.niiby.compiler.lexer.Lexer
import team.niiby.compiler.parser.Parser

class JvmGeneratorTest {
    private fun generate(source: String) = JvmGenerator().generate(Parser(Lexer(source).tokenize()).parse())

    private class GeneratedClasses(private val files: Map<String, ByteArray>) : ClassLoader(getPlatformClassLoader()) {
        override fun findClass(name: String): Class<*> {
            val bytes = files["$name.class"] ?: throw ClassNotFoundException(name)
            return defineClass(name, bytes, 0, bytes.size)
        }
    }

    @Test
    fun `HelloSum launches on the JVM and sums both console inputs`(@TempDir output: Path) {
        val lines = runExample("hello-sum.o", "HelloSum", output, "-7 12\n")
        assertEquals(listOf("Hello, world!", "Enter two integers:", "Sum:", "5"), lines)
    }

    @Test
    fun `examples exercise control flow collections dispatch and recursion`(@TempDir output: Path) {
        val greenhousePrompt = "Enter the starting temperature and the number of hours:"
        assertEquals(
            listOf(greenhousePrompt, "Forecast:", "18.0", "Seedlings can stay overnight."),
            runExample("greenhouse-night.o", "GreenhouseNight", output.resolve("warm"), "16 4\n"),
        )
        assertEquals(
            listOf(greenhousePrompt, "Forecast:", "11.0", "Move the seedlings to the warm bench."),
            runExample("greenhouse-night.o", "GreenhouseNight", output.resolve("cold"), "10 2\n"),
        )
        assertEquals(
            listOf("Clinic delivery:", "14", "Grocery delivery:", "9", "Total with return trip:", "27"),
            runExample("courier-routes.o", "CourierRoutes", output.resolve("courier")),
        )
        assertEquals(
            listOf(
                "Quays:", "2", "Crates in storage:", "22", "Crates in reserve after the first batch:", "9",
                "First count from the east quay:", "4", "Sealed reserve batches:", "2",
            ),
            runExample("harbor-inventory.o", "HarborInventory", output.resolve("harbor")),
        )
        assertEquals(
            listOf(
                "Night log entries for five sessions:", "9", "Extra setup hours:", "3.75",
                "Whole extra setup minutes:", "225", "Observatory can open:", "true",
            ),
            runExample("observatory-schedule.o", "ObservatorySchedule", output.resolve("observatory")),
        )
    }

    private fun runExample(source: String, entryPoint: String, output: Path, input: String = ""): List<String> {
        val demo = Files.readString(Path.of("examples", source))
        Files.createDirectories(output)
        for ((name, bytes) in generate(demo)) Files.write(output.resolve(name), bytes)

        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(java, "-Xverify:all", "-cp", output.toString(), entryPoint)
            .redirectErrorStream(true)
            .start()
        try {
            process.outputStream.bufferedWriter().use { it.write(input) }
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "$entryPoint did not finish")
            val lines = process.inputStream.bufferedReader().use { it.readLines() }
            assertEquals(0, process.exitValue(), lines.joinToString("\n"))
            return lines
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    @Test
    fun `mixed Real and Integer parameters preserve JVM slots`() {
        val files = generate("class Numbers is method sum(a : Real, b : Integer) : Real => a + b end")
        assertEquals(setOf("Numbers.class"), files.keys)

        val type = GeneratedClasses(files).loadClass("Numbers")
        val result = type.getMethod("sum", Double::class.java, Int::class.java)
            .invoke(type.getConstructor().newInstance(), 1.5, 2)
        assertEquals(3.5, result)
    }

    @Test
    fun `inherited fields and covariant method results keep virtual dispatch`() {
        val classes = GeneratedClasses(
            generate(
                """
                class Parent is
                    var total : baseValue
                    var baseValue : 3
                    method score : Class => total
                end
                class Child extends Parent is
                    method score : Integer => total + 1
                end
                """.trimIndent(),
            ),
        )

        val parent = classes.loadClass("Parent")
        val child = classes.loadClass("Child")
        val instance = child.getConstructor().newInstance()
        assertTrue(child.declaredMethods.any { it.name == "score" && it.isBridge && it.isSynthetic })
        assertEquals(4, parent.getMethod("score").invoke(instance))
    }

    @Test
    fun `branch frames merge references to generated classes`() {
        val classes = GeneratedClasses(
            generate(
                """
                class Root is method value : Integer => 0 end
                class Left extends Root is method value : Integer => 1 end
                class Right extends Root is method value : Integer => 2 end
                class Choice is
                    method choose(flag : Boolean) : Integer is
                        var object : Root()
                        if flag then
                            object := Left()
                        else
                            object := Right()
                        end
                        return object.value
                    end
                end
                """.trimIndent(),
            ),
        )

        val choice = classes.loadClass("Choice")
        val choose = choice.getMethod("choose", Boolean::class.java)
        val instance = choice.getConstructor().newInstance()
        assertEquals(1, choose.invoke(instance, true))
        assertEquals(2, choose.invoke(instance, false))
    }

    @Test
    fun `arrays and erased list constructors execute with the declared element types`() {
        val classes = GeneratedClasses(
            generate(
                """
                class Box is
                    var value : 0
                    this(values : List[Integer]) is value := values.head end
                    this(values : List[Boolean]) is value := values.head.toInteger end
                    method read : Integer => value
                end
                class Use is
                    method run : Integer is
                        var values : Array[Boolean](2)
                        values.set(0, true)
                        var sum : 0
                        for flag in values.toList loop
                            sum := sum + flag.toInteger
                        end
                        return Box(List[Integer](4)).read + Box(List[Boolean](true)).read + sum
                    end
                end
                """.trimIndent(),
            ),
        )

        val use = classes.loadClass("Use")
        assertEquals(6, use.getMethod("run").invoke(use.getConstructor().newInstance()))
    }

    @Test
    fun `Jasmin keywords can be used as class names and Object method names remain callable`() {
        val files = generate(
            """
            class public is
                method notify is return end
                method value : Integer is notify() return 42 end
            end
            class Use extends public is method run : Integer => public().value end
            """.trimIndent(),
        )

        assertEquals(setOf("\$public.class", "Use.class"), files.keys)
        val use = GeneratedClasses(files).loadClass("Use")
        assertEquals("\$public", use.superclass.name)
        assertEquals(42, use.getMethod("run").invoke(use.getConstructor().newInstance()))
    }

    @Test
    fun `Jasmin source assembles strings with escapes and Unicode`() {
        val source = """class Message is method value : AnyRef => "Привет \"мир\"!\n🌍" end"""
        val program = Parser(Lexer(source).tokenize()).parse()
        val assembly = JasminGenerator().generate(program).getValue("Message.j")
        assertTrue(".method public value()Ljava/lang/Object;" in assembly)
        assertTrue("ldc_w" in assembly)

        val type = GeneratedClasses(JvmGenerator().generate(program)).loadClass("Message")
        assertEquals("Привет \"мир\"!\n🌍", type.getMethod("value").invoke(type.getConstructor().newInstance()))
    }

    @Test
    fun `conditions can skip blocks beyond short branch range`() {
        val assignments = 5_600
        val source = buildString {
            appendLine("class WideBranch is method score(flag : Boolean) : Integer is")
            appendLine("var count : 0 if flag then")
            repeat(assignments) { appendLine("count := count + 1") }
            appendLine("end return count end end")
        }
        val type = GeneratedClasses(generate(source)).loadClass("WideBranch")
        val score = type.getMethod("score", Boolean::class.java)
        val instance = type.getConstructor().newInstance()

        assertEquals(0, score.invoke(instance, false))
        assertEquals(assignments, score.invoke(instance, true))
    }

    @Test
    fun `optimized generation preserves values side effects scopes and return paths`() {
        val program = Parser(Lexer("""
            class Flow is
                var calls : 0
                method tick : Integer is calls := calls.Plus(1) return calls end
                method constant : Integer is
                    if 2.Less(3) then return 2.Plus(3.Mult(4)) else return 99 end
                end
                method viaLoop : Integer is while (true) loop return constant() end return 88 end
                method forever : Integer is while true loop end end
                method run(flag : Boolean) : Integer is
                    var total : tick()
                    if false then total := tick() end
                    while false loop tick() end
                    if true then var hidden : tick() total := total.Plus(hidden) end
                    var hidden : 4
                    if flag then return total.Plus(viaLoop()).Plus(hidden) else return calls end
                end
            end
        """.trimIndent()).tokenize()).parse()
        val before = team.niiby.compiler.parser.AstPrinter().print(program)
        val rawSources = ClassGenerator(program, Analyzer().resolve(program)).generate()
        val raw = rawSources.mapKeys { (filename, _) -> filename.removeSuffix(".j") + ".class" }
            .mapValues { (filename, source) ->
                val assembler = ClassFile()
                source.byteInputStream().use { assembler.readJasmin(it, filename, false) }
                assertEquals(0, assembler.errorCount())
                ByteArrayOutputStream().also(assembler::write).toByteArray()
            }
        val optimized = JvmGenerator().generate(program)
        for (files in listOf(raw, optimized)) {
            val type = GeneratedClasses(files).loadClass("Flow")
            assertEquals(Int::class.java, type.getMethod("forever").returnType)
            val run = type.getMethod("run", Boolean::class.java)
            assertEquals(21, run.invoke(type.getConstructor().newInstance(), true))
            assertEquals(2, run.invoke(type.getConstructor().newInstance(), false))
            assertEquals(14, type.getMethod("viaLoop").invoke(type.getConstructor().newInstance()))
        }
        assertEquals(before, team.niiby.compiler.parser.AstPrinter().print(program))
        val assembly = JasminGenerator().generate(program).getValue("Flow.j")
        val constantMethod = assembly.substringAfter(".method public constant()I").substringBefore(".end method")
        assertTrue("14" in constantMethod)
        assertTrue("iadd" !in constantMethod && "imul" !in constantMethod)
        Analyzer().analyze(Optimizer().optimize(program))
    }

    @Test
    fun `dead code still receives semantic checks before generation`() {
        for (body in listOf(
            "if false then missing() end",
            "while false loop var x : missing end",
            "return missing()",
        )) assertThrows(SemanticException::class.java) {
            generate("class Invalid is method run is $body end end")
        }
    }

    @Test
    fun `generation reports semantic errors and missing parent constructors`() {
        assertThrows(SemanticException::class.java) {
            generate("class Invalid is method wrong : Integer => true end")
        }
        val error = assertThrows(GenerationException::class.java) {
            generate("class Parent is this(value : Integer) is end end\nclass Child extends Parent is end")
        }
        assertEquals("Superclass 'Parent' needs a parameterless constructor at 2:1", error.message)
    }
}
