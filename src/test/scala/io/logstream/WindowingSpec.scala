package io.logstream

import munit.FunSuite

class WindowingSpec extends FunSuite {

  private def makeEvent(
    tsMs: Long,
    path: String = "/api",
    status: Int = 200,
    latencyMs: Option[Double] = None,
    bytes: Option[Long] = Some(100L)
  ): LogEvent =
    LogEvent(
      timestampEpochMs = tsMs,
      method = "GET",
      path = path,
      status = status,
      latencyMs = latencyMs,
      bytes = bytes,
      level = LogLevel.fromStatus(status),
      message = None,
      rawLine = "",
      lineNumber = 1
    )

  test("percentile computes linear interpolation accurately") {
    val values = Vector(10.0, 20.0, 30.0, 40.0, 50.0)
    assertEqualsDouble(Windowing.percentile(values, 0.0), 10.0, 1e-9)
    assertEqualsDouble(Windowing.percentile(values, 0.5), 30.0, 1e-9)
    assertEqualsDouble(Windowing.percentile(values, 0.95), 48.0, 1e-9)
    assertEqualsDouble(Windowing.percentile(values, 1.0), 50.0, 1e-9)
    assertEqualsDouble(Windowing.percentile(Vector(42.0), 0.99), 42.0, 1e-9)
  }

  test("aggregateTumbling groups events into fixed non-overlapping windows") {
    val events = Vector(
      makeEvent(1000L, "/a", 200, Some(10.0), Some(100L)),
      makeEvent(2000L, "/b", 500, Some(50.0), Some(200L)),
      makeEvent(61000L, "/a", 404, Some(20.0), Some(50L)),
      makeEvent(62000L, "/a", 200, Some(30.0), Some(50L))
    )

    val windows = Windowing.aggregateTumbling(events, 60000L)
    assertEquals(windows.size, 2)

    val w0 = windows(0)
    assertEquals(w0.windowStartMs, 0L)
    assertEquals(w0.windowEndMs, 60000L)
    assertEquals(w0.requestCount, 2)
    assertEquals(w0.errorCount, 1)
    assertEquals(w0.clientErrorCount, 0)
    assertEqualsDouble(w0.errorRate, 0.5, 1e-9)
    assertEquals(w0.bytesTotal, 300L)
    assertEqualsDouble(w0.latency.get.p50, 30.0, 1e-9)

    val w1 = windows(1)
    assertEquals(w1.windowStartMs, 60000L)
    assertEquals(w1.requestCount, 2)
    assertEquals(w1.errorCount, 0)
    assertEquals(w1.clientErrorCount, 1)
    assertEquals(w1.topPaths.head, ("/a", 2))
  }

  test("aggregateSliding places boundary events in overlapping windows") {
    val events = Vector(makeEvent(5000L, "/hit", 200, Some(15.0)))
    val windows = Windowing.aggregateSliding(events, windowSizeMs = 10000L, slideMs = 5000L)

    assertEquals(
      windows.map(w => (w.windowStartMs, w.windowEndMs)),
      Vector((0L, 10000L), (5000L, 15000L))
    )
    assert(windows.forall(_.requestCount == 1))
  }

  test("aggregateTumbling returns empty vector for empty input") {
    assertEquals(Windowing.aggregateTumbling(Vector.empty, 60000L), Vector.empty)
  }

}
