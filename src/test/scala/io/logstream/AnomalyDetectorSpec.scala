package io.logstream

import munit.FunSuite

class AnomalyDetectorSpec extends FunSuite {

  private def makeWindow(
    startMs: Long,
    requests: Int,
    errors: Int,
    p95Ms: Double = 50.0
  ): TimeWindowStats =
    TimeWindowStats(
      windowStartMs = startMs,
      windowEndMs = startMs + 60000L,
      requestCount = requests,
      errorCount = errors,
      clientErrorCount = 0,
      errorRate = if (requests == 0) 0.0 else errors.toDouble / requests.toDouble,
      bytesTotal = requests.toLong * 256L,
      latency = Some(LatencyPercentiles(p95Ms * 0.5, p95Ms, p95Ms * 1.1, p95Ms * 1.2, p95Ms * 0.6)),
      topPaths = Vector(("/api", requests))
    )

  test("detect identifies rate spike, error burst, and latency spike") {
    val windows = Vector(
      makeWindow(0L, 10, 0, 40.0),
      makeWindow(60000L, 11, 0, 42.0),
      makeWindow(120000L, 9, 0, 38.0),
      makeWindow(180000L, 10, 0, 41.0),
      makeWindow(240000L, 60, 30, 320.0)
    )

    val anomalies = AnomalyDetector.detect(windows, AnomalyConfig(zScoreThreshold = 2.5))
    val kinds = anomalies.map(_.kind).toSet
    assert(kinds.contains(AnomalyKind.RateSpike), s"Expected RateSpike in $anomalies")
    assert(kinds.contains(AnomalyKind.ErrorBurst), s"Expected ErrorBurst in $anomalies")
    assert(kinds.contains(AnomalyKind.LatencySpike), s"Expected LatencySpike in $anomalies")
    assert(anomalies.forall(_.windowStartMs == 240000L))
  }

  test("detect handles flat zero-variance baselines without division by zero") {
    val windows = Vector(
      makeWindow(0L, 10, 0, 50.0),
      makeWindow(60000L, 10, 0, 50.0),
      makeWindow(120000L, 10, 0, 50.0),
      makeWindow(180000L, 35, 10, 150.0)
    )

    val anomalies = AnomalyDetector.detect(windows, AnomalyConfig(minBaselineWindows = 3))
    val kinds = anomalies.map(_.kind).toSet
    assert(kinds.contains(AnomalyKind.RateSpike))
    assert(kinds.contains(AnomalyKind.ErrorBurst))
    assert(kinds.contains(AnomalyKind.LatencySpike))
    assert(anomalies.forall(a => !a.score.isNaN && !a.score.isInfinite))
  }

  test("detect returns no anomalies for steady traffic or insufficient baseline") {
    val steady = Vector(
      makeWindow(0L, 10, 0, 50.0),
      makeWindow(60000L, 11, 0, 52.0),
      makeWindow(120000L, 9, 0, 49.0),
      makeWindow(180000L, 10, 0, 51.0)
    )
    assertEquals(AnomalyDetector.detect(steady), Vector.empty)
    assertEquals(AnomalyDetector.detect(steady.take(2)), Vector.empty)
  }

  test("Reporter renders valid JSON and Markdown summaries") {
    val windows = Vector(
      makeWindow(0L, 10, 0, 40.0),
      makeWindow(60000L, 10, 0, 40.0),
      makeWindow(120000L, 10, 0, 40.0),
      makeWindow(180000L, 40, 20, 200.0)
    )
    val report = AnomalyReport(
      generatedAtEpochMs = 240000L,
      totalEvents = 70,
      parseErrors = 1,
      windowSizeMs = 60000L,
      slideMs = 60000L,
      windows = windows,
      anomalies = AnomalyDetector.detect(windows)
    )

    val json = Reporter.renderJson(report)
    assert(json.contains("\"totalEvents\": 70"))
    assert(json.contains("\"RateSpike\""))
    assert(json.contains("\"ErrorBurst\""))

    val md = Reporter.renderMarkdown(report)
    assert(md.contains("# LogStream Anomaly Report"))
    assert(md.contains("| Window Start | Kind | Severity |"))
  }

  test("Main.parseArgs handles valid flags and rejects invalid inputs") {
    val parsed = Main.parseArgs(
      Array(
        "--input",
        "examples/access.log",
        "--format",
        "json",
        "--window-sec",
        "30",
        "--slide-sec",
        "15",
        "--fail-on-anomaly"
      )
    )
    assert(parsed.isRight)
    val opts = parsed.toOption.get
    assertEquals(opts.input, "examples/access.log")
    assertEquals(opts.outputFormat, Main.OutputFormat.Json)
    assertEquals(opts.windowSec, 30L)
    assertEquals(opts.slideSec, Some(15L))
    assert(opts.failOnAnomaly)

    assert(Main.parseArgs(Array("--window-sec", "0")).isLeft)
    assert(Main.parseArgs(Array("--ewma-alpha", "1.5")).isLeft)
    assert(Main.parseArgs(Array("--unknown")).isLeft)
  }

}
