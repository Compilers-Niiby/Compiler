# Компилятор O команды Niiby

Учебный проект по разработке компилятора на Kotlin. Лексер разбивает исходный код языка O на токены, а синтаксический анализатор строит абстрактное синтаксическое дерево (AST). Семантический анализатор проверяет программу, оптимизатор упрощает AST. Генератор переводит дерево в инструкции Jasmin, из которых встроенный ассемблер собирает файлы `.class`.

- [Быстрый запуск](#быстрый-запуск)
- [Разбор кода](#разбор-кода)
- [UML-диаграммы классов](#uml-диаграммы-классов)
- [Диаграмма последовательности для режима разбора](#диаграмма-последовательности-для-режима-разбора)
- [Реализованная грамматика](#реализованная-грамматика)
- [Проверка](#проверка)

## Требования

- JDK 25
- Maven 3.9 или новее либо Maven Wrapper из репозитория

Проект использует Kotlin 2.3.0 и собирается для Java 25. [Kotlin 2.3.0 поддерживает байткод Java 25](https://kotlinlang.org/docs/whatsnew23.html#kotlin-jvm-support-for-java-25). Чтобы выбрать установленный JDK 25 на macOS:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
```

В IntelliJ IDEA выберите JDK 25 как SDK проекта и среду запуска Maven. При первой сборке Maven загрузит компилятор Kotlin и зависимости для тестов.

## Быстрый запуск

```bash
make test
make runFile examples/hello-sum.o HelloSum  # Собрать и запустить программу на O
make run                         # Разбить examples/counter.o на токены
make parse                       # Разобрать examples/counter.o и вывести AST
make parse FILE=examples/inheritance.o # Разобрать классы и наследование
make help
```

Примеры разделены по возможностям языка. В `counter.o` показан простой счётчик, остальные примеры и ожидаемые результаты приведены ниже. В `extensions.o` дополнительно показаны `for`, приоритеты, скобки и унарный минус. Методная запись операций также поддерживается и проверяется отдельными тестами.

Для Windows (PowerShell) из корня проекта:

```powershell
.\mvnw.cmd test
.\mvnw.cmd -q compile exec:java '-Dexec.args=--analyze examples/optimization.o'
.\mvnw.cmd -q compile exec:java '-Dexec.args=--optimize examples/optimization.o'
.\mvnw.cmd -q compile exec:java '-Dexec.args=--analyze examples/semantic-error.o'
```

`--run`, `--generate` и `--jasmin` используют общий путь: исходный AST -> семантическая проверка -> оптимизация AST -> повторное разрешение типов и вызовов для новых узлов -> текст Jasmin. Режимы `--run` и `--generate` затем собирают JVM-байткод.

`--analyze` проверяет имена, типы, вызовы и наследование без изменения AST. `--optimize` после проверки сворачивает константы, упрощает постоянные условия и удаляет недостижимый код, затем выводит преобразованное дерево. `--parse` и `--analyze` показывают исходное дерево. В `semantic-error.o` показана ошибка возврата Boolean вместо Integer.

## Режимы командной строки

По умолчанию программа выводит токены:

```bash
make run FILE=path/to/program.o
make tokens FILE=path/to/program.o OUT=results/program.tokens
make stdin
```

Чтобы разобрать файл и вывести или сохранить AST:

```bash
make parse FILE=path/to/program.o
make ast FILE=path/to/program.o OUT=results/program.ast
```

По умолчанию `FILE` указывает на `examples/counter.o`. Команда `make tokens` сохраняет результат в `tokens.txt`, а `make ast` записывает дерево в `ast.txt`.

Точка входа принимает аргументы `[--tokens|--parse|--analyze|--optimize] [source-file]`. Если файл не указан, программа читает стандартный ввод:

```bash
printf 'class Empty is end\n' | mvn -q compile exec:java -Dexec.args="--parse"
mvn -q compile exec:java -Dexec.args="--help"
```

В выводе AST у каждого узла указаны строка и столбец его начала:

```text
Program @ 1:1
  Class Empty @ 1:1
    Type Empty @ 1:7
```

Вызов через Kotlin API: `Parser(Lexer(source).tokenize()).parse()`. Каждый узел AST хранит полный диапазон исходного текста, включая смещения и конечную позицию.

### Генерация и запуск байткода JVM

```bash
make runFile examples/hello-sum.o HelloSum
# Для файлов из examples можно указать только имя
make runFile control-flow.o ControlFlow 4
# Для пути с пробелами используйте FILE
make runFile FILE='path with spaces/program.o' CLASS=Start
```

`make runFile` передаёт исходник и имя начального класса режиму `--run`. Формат CLI: `--run source.o ClassName [arguments...]`. Компилятор собирает классы во временную папку и запускает конструктор выбранного класса с обычным вводом и выводом. Завершение конструктора завершает программу. Метод O с именем `main` не имеет специального значения.

| Пример | Начальный класс и аргументы | Что показывает | Вывод |
| --- | --- | --- | --- |
| [counter.o](examples/counter.o) | `Counter` | Минимальная программа: поле, конструктор, метод | `10` |
| [hello-sum.o](examples/hello-sum.o) | `HelloSum` | Консольный ввод/вывод и строки | Ввод `7 5` → сумма `12` |
| [control-flow.o](examples/control-flow.o) | `ControlFlow 4` / `ControlFlow 0` | `while`, присваивание, обе ветви `if/else` | `6` / `0` |
| [inheritance.o](examples/inheritance.o) | `Inheritance` | Наследуемое поле, виртуальный вызов через базовый тип, ковариантный результат, перегрузки методов и конструкторов | `1`, `5`, `3`, `9`, `4` |
| [collections.o](examples/collections.o) | `Collections` | Вложенные массивы, `get`/`set`, `toList`, `head`/`tail`/`append`, перегрузка по `List[T]` | `2`, `5`, `3`, `5`, `7`, `9`, `true` |
| [numbers.o](examples/numbers.o) | `Numbers` | Числовые преобразования, целочисленное и вещественное деление, остаток, логические методы | `3`, `2.5`, `2`, `2.5`, `1`, `false`, `true`, `true`, `0`, `true` |
| [recursion.o](examples/recursion.o) | `Recursion 5` / `Recursion 0` | Предварительное объявление, рекурсивный факториал, ранний возврат | `120` / `1` |
| [optimization.o](examples/optimization.o) | `Optimization` | Свёртка констант, упрощение условия, удаление ложного цикла и кода после `return` | `15` |
| [extensions.o](examples/extensions.o) | `Extensions` | Расширения команды: `for`, инфиксные операции, приоритеты, скобки и унарный минус | `12`, `-9`, `true` |

Числа и логические значения в таблице выводятся каждое на своей строке. `hello-sum.o` дополнительно печатает приветствие и приглашение ко вводу. В `optimization.o` можно сравнить исходный и преобразованный AST командами `--analyze` и `--optimize`.

[semantic-error.o](examples/semantic-error.o) — единственный намеренно ошибочный пример: метод с результатом `Integer` возвращает `Boolean`. Команда `--analyze` должна сообщить семантическую ошибку и завершиться с кодом `1`.

### Аргументы программы

После имени файла указывается начальный класс, затем аргументы его конструктора. Поддерживаются `Integer`, конечные значения `Real` и строго `true`/`false` для `Boolean`. Проверяются все сигнатуры с подходящим количеством параметров. Если подходит ровно одна, создаётся объект; если ни одной — ошибка аргументов; если несколько — ошибка неоднозначности. Например, `1` подходит одновременно для `this(Integer)` и `this(Real)`, а `1.5` — только для второго. Порядок объявлений не влияет на выбор. Без аргументов используется конструктор без параметров.

```bash
make runFile control-flow.o ControlFlow 4
make runFile recursion.o Recursion 5
# Для отрицательных аргументов используйте ARGS:
make runFile control-flow.o ControlFlow ARGS="-2"
# После --generate:
java -cp target/generated-classes Recursion 5
```

Для каждого класса генерируется JVM-оболочка `main(String[])`, которая выбирает и вызывает только конструктор. Ошибки аргументов и неоднозначность печатаются до создания объекта и завершают запуск с кодом 1. Конструкторы с объектными параметрами доступны из O, но не из командной строки.

Для сохранения байткода отдельно используйте `--generate`.

```bash
mvn -q compile exec:java -Dexec.args="--generate examples/hello-sum.o"
java -cp target/generated-classes HelloSum
```

Конструктор `HelloSum` печатает `Hello, world!`, читает два целых числа и выводит сумму. Введите числа через пробел или на отдельных строках. Можно также передать их через стандартный ввод.

```bash
printf '7 5\n' | java -cp target/generated-classes HelloSum
```

Встроенная функция `readInteger()` читает целое число, а `println(value)` печатает строку, число или логическое значение.

Режимы `--generate` и `--run` проверяют программу, генерируют текст Jasmin и передают его ассемблеру внутри компилятора. Jasmin подключён как зависимость Maven. Для программ с `readInteger()` компилятор также создаёт общий класс чтения ввода. Режим `--generate` сохраняет `.class` в `target/generated-classes`. Свою папку можно указать после имени исходника.

Чтобы сохранить текст инструкций в `target/jasmin`, используйте режим `--jasmin`.

```bash
mvn -q compile exec:java -Dexec.args="--jasmin examples/hello-sum.o"
```

Если имя класса совпадает с ключевым словом Jasmin, компилятор добавляет `$` перед именем в `.j` и `.class`. Команда `make runFile` учитывает это при запуске.

Чтобы посмотреть байткод счётчика из `examples/counter.o`, используйте `javap`.

```bash
mvn -q compile exec:java -Dexec.args="--generate examples/counter.o"
javap -c -classpath target/generated-classes Counter
```

Если у родительского класса объявлены конструкторы, для наследования нужен конструктор без параметров. Именно его вызывает сгенерированный конструктор дочернего класса.

## Поддерживаемый синтаксис

- Классы с необязательным наследованием и вложенными аргументами обобщённых типов
- Поля и локальные переменные с инициализацией `var name : expression`
- Конструкторы и методы с необязательными списками типизированных параметров
- Тела методов в форме `is ... end` или `=> expression`, предварительные объявления без тела
- Присваивание, `while`, `if`/`else`, `return` и `for name in expression loop ... end`
- Целочисленные, вещественные, логические и строковые литералы, имена, `this`, доступ к членам, цепочки вызовов и вызовы конструкторов с аргументами типов
- Арифметические операции, сравнения, унарные `+`/`-` и скобки

Парсер использует рекурсивный спуск. Операторы разбираются с учётом приоритета, а бинарные операции одного уровня группируются слева направо.

Локальные лекции объясняют синтаксический анализ и построение AST, но не содержат формальной спецификации языка O.

## Обработка ошибок

При лексической, синтаксической или семантической ошибке программа сообщает строку и столбец и завершается с кодом `1`. Ошибка чтения файла также возвращает код `1`. Неверные аргументы командной строки возвращают код `2`.

```text
Lexical error: Unexpected character '@' at 2:17
```

Сообщения о синтаксических ошибках описывают ожидаемую конструкцию и указывают позицию ошибки. Если отсутствует нужный токен, сообщение также называет неожиданный токен или конец ввода. Парсер останавливается на первой ошибке. Разрешение имён, проверка типов, повторных объявлений и возвращаемого типа относятся к семантическому анализу.

## Разбор кода

### Точка входа и передача данных

[`Main.kt`](src/main/kotlin/team/niiby/compiler/Main.kt) читает файл или стандартный ввод и вызывает `Lexer(source).tokenize()`. В режиме токенов функция `printTokens()` выводит тип, начальную позицию и лексему каждого токена. В режиме разбора токены передаются в `Parser`, после чего полученный узел `Program` передаётся в `AstPrinter`:

```kotlin
val tokens = Lexer(source).tokenize()
val program = Parser(tokens).parse()
val outline = AstPrinter().print(program)
print(outline)
```

Лексер распознаёт слова, числа и знаки. Парсер проверяет, как токены образуют объявления, инструкции и выражения. `AstPrinter` выводит дерево в текстовом виде. На этих этапах программа на языке O ещё не выполняется.

### Лексер: из исходного текста в токены

[`Lexer.kt`](src/main/kotlin/team/niiby/compiler/lexer/Lexer.kt) хранит исходную строку и текущую позицию: `index`, `line` и `column`. Функция `tokenize()` повторяет следующие действия:

1. `skipTrivia()` пропускает пробельные символы, комментарии `//` и `/* ... */`.
2. Запоминает начальную позицию следующего токена.
3. Читает токен через `scanIdentifier()`, `scanNumber()` или `scanSymbol()`.
4. `token()` сохраняет тип токена, исходный текст и диапазон позиций.
5. В конце исходного текста добавляет один токен `EOF` с пустой лексемой и диапазоном нулевой длины.

`scanIdentifier()` принимает букву или подчёркивание в начале имени, затем буквы, цифры и подчёркивания. Прочитанное слово проверяется по таблице `KEYWORDS`. Ключевые слова чувствительны к регистру; `true` и `false` превращаются в токены `BOOLEAN_LITERAL`.

`scanNumber()` читает целую часть, необязательную дробную часть и необязательную экспоненту. Точка входит в вещественный литерал только тогда, когда за ней идёт цифра. Поэтому `2.Plus(3)` разбирается как целое число с последующим обращением к члену. В экспоненте нужна хотя бы одна цифра: для `12e+` лексер выбросит `LexerException` на позиции `e`.

`scanSymbol()` сначала проверяет двухсимвольные операторы, например `:=`, `=>` и `<=`, затем одиночные символы. Это правило максимального захвата (maximal munch): выбирается самый длинный подходящий токен. Неизвестный символ вызывает `LexerException`; незакрытый блочный комментарий сообщает позицию своего начала.

`advance()` обновляет все поля текущей позиции. LF, CR и CRLF считаются переносами строки, причём CRLF увеличивает номер строки один раз. Типы токенов и позиций описаны в [`Token.kt`](src/main/kotlin/team/niiby/compiler/lexer/Token.kt), а полный набор типов токенов приведён в [`TokenType.kt`](src/main/kotlin/team/niiby/compiler/lexer/TokenType.kt).

### Парсер: из токенов в AST

[`Parser.kt`](src/main/kotlin/team/niiby/compiler/parser/Parser.kt) хранит список токенов и собственный `index`. Конструктор требует ровно один `EOF` в конце списка. Если через Kotlin API передан некорректный список, возникает `IllegalArgumentException`.

`parse()` разбирает один или несколько классов и возвращает `Program`. После разбора текущим токеном остаётся конечный `EOF`. Пустая программа вызывает ошибку. Если после класса есть другие токены, они должны образовать ещё одно полное объявление класса.

Правило выбирается по текущему токену. Члены класса разбираются функциями `parseVariable()` для `var`, `parseMethod()` для `method` и `parseConstructor()` для `this`. Каждая функция читает свою конструкцию и возвращает узел AST. Парсер написан вручную и сразу строит AST, без генератора парсера и промежуточного дерева разбора.

| Функции | Что читают и строят |
| --- | --- |
| `parseClass()` | Тип класса, необязательного родителя, члены и закрывающий `end` |
| `parseType()`, `parseTypeArguments()` | Имя типа и рекурсивно вложенные аргументы обобщённых типов |
| `parseVariable()` | `var name : expression` для поля или локальной переменной |
| `parseParameters()` | Необязательный список параметров; у каждого есть имя и тип |
| `parseMethod()` | Имя метода, параметры, необязательный возвращаемый тип и тело в виде блока или выражения |
| `parseConstructor()` | `this`, параметры и блок `is ... end` |
| `parseBlock()`, `parseStatement()` | Инструкции до `end` или до `else` при разборе ветви условия |
| `parseWhile()`, `parseFor()`, `parseIf()` | Условие или перебираемое выражение, вложенные блоки и закрывающие ключевые слова |
| `parseReturn()`, `canStartExpression()` | `return` и необязательное возвращаемое значение |
| `parseExpressionStatement()` | Выражение, за которым могут следовать `:=` и присваиваемое значение |
| `parseExpression()` и функции приоритетов | Вложенные узлы выражений с учётом приоритета операторов |

Вспомогательные функции управляют чтением токенов. `peek()` и `previous()` смотрят текущий и предыдущий токены; `advance()` читает токен и сдвигает позицию; `check()` проверяет тип без сдвига. `match()` читает необязательный токен, если он подошёл. `consume()` требует токен заданного типа или вызывает `fail()`. Функция `fail()` выбрасывает `ParserException` с позицией неожиданного токена.

Присваивание относится к инструкциям. Слева должен быть `NameExpression` без аргументов типов или `MemberExpression`. Цели вроде `1`, `Call()`, `(value)` и `this` отклоняются. Семантический анализ проверяет тип присваиваемого значения и запрещает изменение поля другого объекта.

### Приоритет выражений

`parseExpression()` вызывает `parseEquality()`. Каждый уровень передаёт разбор своих операндов следующему уровню с более высоким приоритетом:

| Приоритет, начиная с низшего | Функция | Синтаксис |
| --- | --- | --- |
| 1 | `parseEquality()` | `==` |
| 2 | `parseComparison()` | `<`, `>`, `<=`, `>=` |
| 3 | `parseAddition()` | `+`, `-` |
| 4 | `parseMultiplication()` | `*`, `/` |
| 5 | `parseUnary()` | Унарные `+`, `-` |
| 6 | `parsePostfix()` | Доступ к членам и вызовы |
| 7 | `parsePrimary()` | Литералы, имена с необязательными аргументами типов, `this` и выражения в скобках |

Бинарные операции четырёх уровней разбираются общей функцией `parseBinary()`. Она читает левый операнд, затем в цикле объединяет накопленное выражение с очередным оператором и правым операндом. Так получается левая ассоциативность: `a - b - c` превращается в `(a - b) - c`.

`parseUnary()` рекурсивно читает унарные операторы. `parsePostfix()` последовательно оборачивает выражение в узлы доступа к члену или вызова. Поэтому цепочка `this.factory().Build(2.Plus(3)).value` сохраняет всю вложенную структуру. Скобки создают узел `GroupedExpression`, который хранит группировку и её диапазон в исходном тексте.

Для `1 + 2 * 3` умножение становится правым дочерним узлом сложения:

```mermaid
flowchart TD
    plus["BinaryExpression: PLUS"] --> one["LiteralExpression: 1"]
    plus --> star["BinaryExpression: STAR"]
    star --> two["LiteralExpression: 2"]
    star --> three["LiteralExpression: 3"]
```

### Узлы AST и позиции в исходном тексте

[`Ast.kt`](src/main/kotlin/team/niiby/compiler/parser/Ast.kt) определяет классы данных Kotlin и интерфейсы `sealed`. Через `AstNode` каждый узел получает `SourceSpan`. Интерфейсы задают, где может находиться узел:

| Роль | Типы узлов |
| --- | --- |
| Структура программы и типов | `Program`, `ClassDeclaration`, `TypeReference`, `Parameter` |
| `MemberDeclaration` | `VariableDeclaration`, `MethodDeclaration`, `ConstructorDeclaration` |
| `Statement` | `VariableDeclaration`, `AssignmentStatement`, `WhileStatement`, `ForStatement`, `IfStatement`, `ReturnStatement`, `ExpressionStatement` |
| `MethodBody` | `Block`, `ExpressionBody` |
| `Expression` | `NameExpression`, `ThisExpression`, `LiteralExpression`, `MemberExpression`, `CallExpression`, `UnaryExpression`, `BinaryExpression`, `GroupedExpression` |

`VariableDeclaration` реализует и `MemberDeclaration`, и `Statement`, поэтому поля и локальные переменные используют один тип узла. `Block` реализует `MethodBody` и содержит инструкции. Тело метода хранится как `Block` или `ExpressionBody`; у предварительного объявления оно равно `null`. Тело конструктора всегда хранится как `Block`. В `TypeReference.arguments` находятся вложенные ссылки на типы, а в `NameExpression.typeArguments` хранятся аргументы типов у имени в выражении.

Литералы сохраняют тип токена и исходную лексему. Парсер не преобразует большое целое число в машинный целочисленный тип и не вычисляет выражения. Вызов `Counter(0)` остаётся узлом `CallExpression(NameExpression("Counter"), ...)`. Чтобы определить, вызывается ли конструктор, нужно разрешить имя `Counter`.

`SourcePosition` хранит смещение в исходной строке Kotlin, начиная с нуля, и номера строки и столбца, начиная с единицы. `SourceSpan` задаёт полуоткрытый диапазон: позиция `start` входит в него, а `end` исключается. Диапазон токена охватывает исходную лексему, а диапазон узла AST охватывает соответствующую конструкцию. Классы, конструкторы, методы с блоком и инструкции управления потоком включают закрывающий `end` в свой диапазон. Диапазон `Block` охватывает только его инструкции; у пустого блока он имеет нулевую длину на позиции завершающего токена.

[`AstPrinter.kt`](src/main/kotlin/team/niiby/compiler/parser/AstPrinter.kt) рекурсивно обходит дерево через `appendNode()`. Для каждого узла выбирает подпись и дочерние узлы, добавляет по два пробела на уровень вложенности и выводит начальную строку и столбец. Сам AST также хранит смещения и конечные позиции, которые не попадают в текстовый вывод.

### Разбор примера

Этот исходный код также используется в тесте вывода AST:

```text
class Example is
    method value => 1 + 2 * 3
end
```

Лексер выдаёт последовательность токенов:

```text
CLASS IDENTIFIER IS METHOD IDENTIFIER FAT_ARROW
INTEGER_LITERAL PLUS INTEGER_LITERAL STAR INTEGER_LITERAL END EOF
```

Парсер строит класс с методом, тело которого задано выражением. `AstPrinter` выводит:

```text
Program @ 1:1
  Class Example @ 1:1
    Type Example @ 1:7
    Method value @ 2:5
      Expression body @ 2:18
        Binary PLUS @ 2:21
          Literal 1 @ 2:21
          Binary STAR @ 2:25
            Literal 2 @ 2:25
            Literal 3 @ 2:29
```

## UML-диаграммы классов

### Компоненты компилятора

Диаграмма показывает структуру токенов и классы, которые строят и выводят AST. Сплошные стрелки обозначают хранимые ссылки, пунктирные показывают зависимости.

```mermaid
classDiagram
    direction LR
    class Lexer {
        -String source
        -Int index
        +tokenize() List~Token~
    }
    class Parser {
        -List~Token~ tokens
        -Int index
        +parse() Program
    }
    class Token {
        +TokenType type
        +String lexeme
        +SourceSpan span
    }
    class TokenType {
        <<enumeration>>
    }
    class SourceSpan {
        +SourcePosition start
        +SourcePosition end
    }
    class SourcePosition {
        +Int offset
        +Int line
        +Int column
    }
    class Program {
        +List~ClassDeclaration~ classes
        +SourceSpan span
    }
    class AstPrinter {
        +print(Program) String
    }
    Lexer ..> Token : создаёт
    Parser --> Token : читает токены
    Token --> TokenType : тип
    Token --> SourceSpan : диапазон
    SourceSpan --> SourcePosition : начало и конец
    Parser ..> Program : строит
    Program --> SourceSpan : диапазон
    AstPrinter ..> Program : обходит
```

### Структура AST

Здесь показаны объявления, тела методов и связи с инструкциями. Все реализации выражений и инструкций перечислены в таблице выше. Каждый тип на диаграмме реализует `AstNode` напрямую или через интерфейс.

```mermaid
classDiagram
    direction TB
    class MemberDeclaration {
        <<interface>>
    }
    class Statement {
        <<interface>>
    }
    class MethodBody {
        <<interface>>
    }
    class Expression {
        <<interface>>
    }
    Program "1" *-- "1..*" ClassDeclaration : классы
    ClassDeclaration "1" *-- "0..*" MemberDeclaration : члены
    ClassDeclaration --> TypeReference : тип и необязательный родитель
    MemberDeclaration <|.. VariableDeclaration
    MemberDeclaration <|.. MethodDeclaration
    MemberDeclaration <|.. ConstructorDeclaration
    Statement <|.. VariableDeclaration
    VariableDeclaration --> Expression : инициализатор
    MethodDeclaration --> Parameter : параметры
    MethodDeclaration --> TypeReference : необязательный возвращаемый тип
    MethodDeclaration "1" *-- "0..1" MethodBody : тело
    ConstructorDeclaration --> Parameter : параметры
    ConstructorDeclaration "1" *-- "1" Block : тело
    MethodBody <|.. Block
    MethodBody <|.. ExpressionBody
    Block "1" *-- "0..*" Statement : инструкции
    ExpressionBody "1" *-- "1" Expression : выражение
    Parameter --> TypeReference : тип
```

Стрелка `<|..` означает реализацию интерфейса классом данных. Связь `*--` обозначает вложенность узлов AST, а числа рядом со связями показывают количество дочерних узлов, которое создаёт парсер.

## Диаграмма последовательности для режима разбора

Последовательность соответствует запуску `Main.kt` с аргументом `--parse`. В режиме токенов программа завершается после их вывода, без вызовов парсера и принтера AST. Ошибки чтения файла обрабатываются до запуска лексера.

```mermaid
sequenceDiagram
    actor User as Пользователь
    participant CLI as MainKt
    participant Input as Файл или stdin
    participant L as Lexer
    participant P as Parser
    participant A as AstPrinter
    User->>CLI: --parse [source-file]
    CLI->>Input: readText()
    Input-->>CLI: Исходный текст String
    CLI->>L: Lexer(source)
    CLI->>L: tokenize()
    alt Лексическая ошибка
        L-->>CLI: Исключение LexerException
        CLI-->>User: Сообщение в stderr (код выхода 1)
    else Токены готовы
        L-->>CLI: Список Token с EOF в конце
        CLI->>P: Parser(tokens)
        Note over P: Конструктор проверяет единственный конечный EOF
        CLI->>P: parse()
        Note over P: parseClass() вызывает вложенные правила и строит узлы
        alt Синтаксическая ошибка
            P-->>CLI: Исключение ParserException
            CLI-->>User: Сообщение в stderr (код выхода 1)
        else Корректная программа
            P-->>CLI: Program
            CLI->>A: print(program)
            A->>A: appendNode(program, 0)
            A-->>CLI: Текстовое дерево AST, String
            CLI-->>User: Дерево AST в stdout
        end
    end
```

Например, `var value : end` внутри класса успешно разбивается на токены, но `parseVariable()` ожидает выражение после `:`. Парсер обнаруживает ошибку на `end`, и программа выводит сообщение о синтаксической ошибке вместо AST.

## Реализованная грамматика

Ниже правила реализованного синтаксиса в форме EBNF. Квадратные скобки обозначают необязательную часть, фигурные скобки обозначают повторение, а текст в кавычках соответствует токену исходного кода. `identifier`, `literal` и `EOF` поступают от лексера. Литералы бывают целочисленными, вещественными, логическими и строковыми.

```ebnf
program       = { classDecl }, EOF ;
classDecl     = "class", type, [ "extends", type ], "is",
                { variable | constructor | method }, "end" ;
type          = identifier, [ "[", type, { ",", type }, "]" ] ;
variable      = "var", identifier, ":", expression ;
parameters    = "(", [ parameter, { ",", parameter } ], ")" ;
parameter     = identifier, ":", type ;
constructor   = "this", [ parameters ], "is", body, "end" ;
method        = "method", identifier, [ parameters ], [ ":", type ],
                [ "is", body, "end" | "=>", expression ] ;
body          = { variable | statement } ;
statement     = assignment | whileStmt | ifStmt | forStmt
                | returnStmt | expression ;
assignment    = assignable, ":=", expression ;
whileStmt     = "while", expression, "loop", body, "end" ;
ifStmt        = "if", expression, "then", body,
                [ "else", body ], "end" ;
forStmt       = "for", identifier, "in", expression, "loop", body, "end" ;
returnStmt    = "return", [ expression ] ;

expression    = equality ;
equality      = comparison, { "==", comparison } ;
comparison    = addition, { ( "<" | ">" | "<=" | ">=" ), addition } ;
addition      = product, { ( "+" | "-" ), product } ;
product       = unary, { ( "*" | "/" ), unary } ;
unary         = ( "+" | "-" ), unary | postfix ;
postfix       = primary, { ".", identifier | arguments } ;
primary       = literal | type | "this" | "(", expression, ")" ;
arguments     = "(", [ expression, { ",", expression } ], ")" ;
```

`assignable` обозначает имя без аргументов типов или выражение доступа к члену. Это ограничение проверяет `parseExpressionStatement()`. Форма `type` в выражении создаёт `NameExpression` с необязательными аргументами типов. Квадратные скобки в исходном коде используются для аргументов типов; индексация массивов в эту грамматику не входит.

Лексер пропускает пробельные символы и комментарии, включая переносы строк. Поэтому границы инструкций определяются по токенам. Значение после `return` читается всякий раз, когда следующий токен может начать выражение, даже на следующей строке. Возврат без значения заканчивается перед `end`, `else` или другим токеном, который не может начать выражение.

Синтаксис типизированных параметров, обобщённых типов, методов с блоками, присваивания членам и цикла `for` выбран на основе существующего лексера и примеров проекта. Инфиксные операции и for сохранены как расширения команды. Анализатор поддерживает встроенные Array[T] и List[T], но отклоняет пользовательские обобщённые классы. Пустая программа допустима для разбора, анализа и генерации; запуск требует существующего начального класса. Метод без тела — предварительное объявление: в том же классе ниже должно быть ровно одно определение с теми же именем, типами параметров и возвращаемым типом. Имена параметров могут различаться. Продолжение разбора после ошибки остаётся для следующих этапов.

## Проверка

Запустить тесты можно командами `make test`, `mvn test` или `.\mvnw.cmd test` на Windows. Набор включает следующие проверки:

| Файл тестов | Что проверяется |
| --- | --- |
| [`LexerTest.kt`](src/test/kotlin/team/niiby/compiler/lexer/LexerTest.kt) | Ключевые слова, литералы, символы, комментарии, позиции и лексические ошибки |
| [`ParserTest.kt`](src/test/kotlin/team/niiby/compiler/parser/ParserTest.kt) | Структура AST, объявления, вложенные циклы и условия, приоритеты, цепочки вызовов, диапазоны, EOF и синтаксические ошибки |
| [`AstPrinterTest.kt`](src/test/kotlin/team/niiby/compiler/parser/AstPrinterTest.kt) | Точный вывод дерева и позиции узлов для разобранного примера |
| [`AnalyzerTest.kt`](src/test/kotlin/team/niiby/compiler/analyzer/AnalyzerTest.kt) | Имена, типы, вызовы, наследование, предварительные объявления, коллекции и неизменность AST |
| [`OptimizerTest.kt`](src/test/kotlin/team/niiby/compiler/analyzer/OptimizerTest.kt) | Свёртка констант, упрощение управления, недостижимый код и сохранение областей видимости |
| [`JvmGeneratorTest.kt`](src/test/kotlin/team/niiby/compiler/generator/JvmGeneratorTest.kt) | Сборка через Jasmin, загрузка и запуск классов, ввод и вывод, наследование, перегрузки, длинные переходы и эквивалентность выполнения до и после оптимизации |
| [`CliTest.kt`](src/test/kotlin/team/niiby/compiler/CliTest.kt) | Выбор начального класса, аргументы конструкторов, неоднозначность, строгий Boolean, предварительные объявления и пустая программа |

Все положительные примеры проходят параметризованный тест: компиляция в Jasmin, сборка `.class`, запуск с `-Xverify:all` и сравнение точного вывода. Для `control-flow.o` проверены выполнение и пропуск цикла, для `recursion.o` — рекурсивный и базовый случаи. Отрицательный пример проверяется на семантическую ошибку. Отдельные тесты парсера проверяют структуру AST и диапазоны узлов, а тесты генератора - особенности JVM и сохранение поведения после оптимизации.

## Структура репозитория

```text
examples/
  counter.o                   Минимальная программа; пример по умолчанию
  hello-sum.o              Консольный ввод и вывод
  control-flow.o           Цикл и ветвление
  inheritance.o            Наследование и перегрузки
  collections.o            Массивы и списки
  numbers.o                Числовые и логические методы
  recursion.o              Рекурсия и предварительное объявление
  optimization.o           Преобразования AST
  extensions.o             for и инфиксные выражения
  semantic-error.o         Намеренная ошибка типа возврата
src/main/kotlin/team/niiby/compiler/
  Main.kt                  Режимы командной строки
  lexer/                   Лексер, токены и позиции в исходном тексте
  analyzer/                Семантический анализ и оптимизация AST
  generator/               Генерация байткода JVM
  parser/
    Ast.kt                 Классы данных AST
    Parser.kt              Парсер на основе рекурсивного спуска
    ParserException.kt     Синтаксические ошибки
    AstPrinter.kt          Текстовое представление AST
src/test/kotlin/team/niiby/compiler/
  lexer/                   Тесты лексера
  parser/                  Тесты парсера и вывода AST
Makefile                   Команды сборки, проверки и запуска
pom.xml                    Конфигурация Maven
```

PDF лекций и презентация по лексеру хранятся локально как справочные материалы и игнорируются Git.
