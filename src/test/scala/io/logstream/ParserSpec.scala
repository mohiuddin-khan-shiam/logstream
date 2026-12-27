package io.logstream

import munit.FunSuite

class ParserSpec extends FunSuite {

  test("parseFlatJson parses strings, escapes, numbers, booleans, and null") {
    val line =
      """{"timestamp":"2026-04-01T10:00:00Z","method":"POST","path":"/api/v1/items","status":201,"latency_ms":42.5,"ok":true,"debug":false,"err":null,"msg":"line1\n\"quoted\""}"""
    val parsed = Parser.parseFlatJson(line)
    assert(parsed.isRight, s"Expected Right but got $parsed")
    val fields = parsed.toOption.get
    assertEquals(fields("method"), Parser.JsonValue.Str("POST"))
    assertEquals(fields("status"), Parser.JsonValue.Num(201.0))
    assertEquals(fields("latency_ms"), Parser.JsonValue.Num(42.5))
    assertEquals(fields("ok"), Parser.JsonValue.Bool(true))
    assertEquals(fields("debug"), Parser.JsonValue.Bool(false))
    assertEquals(fields("err"), Parser.JsonValue.Null)
    assertEquals(fields("msg"), Parser.JsonValue.Str("line1\n\"quoted\""))
  }

  test("parseFlatJson handles empty object and rejects nested objects or malformed input") {
    assertEquals(Parser.parseFlatJson("{}"), Right(Map.empty))
    assert(Parser.parseFlatJson("""{"nested":{"a":1}}""").isLeft)
    assert(Parser.parseFlatJson("""{"arr":[1,2]}""").isLeft)
    assert(Parser.parseFlatJson("""{"unterminated":"abc""").isLeft)
    assert(Parser.parseFlatJson("""{"trailing":1,}""").isLeft)
    assert(Parser.parseFlatJson("""{"a":1} extra""").isLeft)
    assert(Parser.parseFlatJson("[1,2,3]").isLeft)
  }

  test("parseLine parses JSON-lines with ISO-8601 and epoch timestamps") {
    val isoLine =
      """{"ts":"2026-04-01T10:00:00Z","method":"get","url":"/health","status_code":200,"duration_ms":12.3,"bytes":64,"level":"info"}"""
    val res1 = Parser.parseLine(isoLine, 1)
    assert(res1.isRight)
    val ev1 = res1.toOption.get
    assertEquals(ev1.method, "GET")
    assertEquals(ev1.path, "/health")
    assertEquals(ev1.status, 200)
    assertEquals(ev1.latencyMs, Some(12.3))
    assertEquals(ev1.bytes, Some(64L))
    assertEquals(ev1.level, LogLevel.Info)
    assert(!ev1.isError)

    val epochLine = """{"timestamp":1775037600,"method":"POST","path":"/checkout","status":503}"""
    val res2 = Parser.parseLine(epochLine, 2)
    assert(res2.isRight)
    val ev2 = res2.toOption.get
    assertEquals(ev2.timestampEpochMs, 1775037600000L)
    assertEquals(ev2.level, LogLevel.Error)
    assert(ev2.isError)
  }

  test("parseLine parses Common Log Format and Combined Log Format with optional latency") {
    val clf =
      """127.0.0.1 - frank [10/Oct/2000:13:55:36 +0000] "GET /apache_pb.gif HTTP/1.0" 200 2326"""
    val ev1 = Parser.parseLine(clf, 1).toOption.get
    assertEquals(ev1.method, "GET")
    assertEquals(ev1.path, "/apache_pb.gif")
    assertEquals(ev1.status, 200)
    assertEquals(ev1.bytes, Some(2326L))
    assertEquals(ev1.latencyMs, None)

    val combined =
      """10.0.0.5 - - [10/Oct/2000:13:56:00 +0000] "POST /login HTTP/1.1" 500 - "-" "curl/8.0" 148.5ms"""
    val ev2 = Parser.parseLine(combined, 2).toOption.get
    assertEquals(ev2.method, "POST")
    assertEquals(ev2.path, "/login")
    assertEquals(ev2.status, 500)
    assertEquals(ev2.bytes, None)
    assertEquals(ev2.latencyMs, Some(148.5))
    assert(ev2.isError)
  }

  test("parseLines skips blank and comment lines and records parse errors with line numbers") {
    val lines = Vector(
      "# comment line",
      "",
      """{"ts":"2026-04-01T10:00:00Z","method":"GET","path":"/a","status":200}""",
      "not a valid log line",
      """{"method":"GET","path":"/missing-ts"}"""
    )
    val batch = Parser.parseLines(lines)
    assertEquals(batch.events.size, 1)
    assertEquals(batch.events.head.lineNumber, 3)
    assertEquals(batch.errors.size, 2)
    assertEquals(batch.errors.map(_.lineNumber), Vector(4, 5))
  }

}
