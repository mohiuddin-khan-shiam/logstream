package io.logstream

object AnomalyDetector {

  def analyze(
    batch: ParseBatch,
    windowSizeMs: Long,
    slideMs: Option[Long] = None,
    config: AnomalyConfig = AnomalyConfig(),
    generatedAtEpochMs: Long = 0L
  ): AnomalyReport = {
    val effectiveSlideMs = slideMs.getOrElse(windowSizeMs)
    val windows =
      if (effectiveSlideMs == windowSizeMs) {
        Windowing.aggregateTumbling(batch.events, windowSizeMs)
      } else {
        Windowing.aggregateSliding(batch.events, windowSizeMs, effectiveSlideMs)
      }

    val anomalies = detect(windows, config)
    AnomalyReport(
      generatedAtEpochMs = generatedAtEpochMs,
      totalEvents = batch.events.size,
      parseErrors = batch.errors.size,
      windowSizeMs = windowSizeMs,
      slideMs = effectiveSlideMs,
      windows = windows,
      anomalies = anomalies
    )
  }

  def detect(
    windows: Vector[TimeWindowStats],
    config: AnomalyConfig = AnomalyConfig()
  ): Vector[Anomaly] = {
    val ordered = windows.sortBy(_.windowStartMs)
    if (ordered.size <= config.minBaselineWindows) {
      return Vector.empty
    }

    val alpha = config.ewmaAlpha
    val findings = Vector.newBuilder[Anomaly]

    var countHistory = Vector.empty[Double]
    var errorHistory = Vector.empty[Double]
    var latencyHistory = Vector.empty[Double]

    var countEwma: Option[Double] = None
    var errorEwma: Option[Double] = None
    var latencyEwma: Option[Double] = None

    ordered.foreach { win =>
      val reqCount = win.requestCount.toDouble
      val errRate = win.errorRate
      val p95Opt = win.latency.map(_.p95)

      if (
        countHistory.size >= config.minBaselineWindows &&
        win.requestCount >= config.minRequestsPerWindow
      ) {
        evaluateRateSpike(win, reqCount, countHistory, countEwma.getOrElse(reqCount), config)
          .foreach(findings += _)

        evaluateErrorBurst(win, errRate, errorHistory, errorEwma.getOrElse(errRate), config)
          .foreach(findings += _)

        p95Opt.foreach { p95 =>
          if (latencyHistory.size >= config.minBaselineWindows) {
            evaluateLatencySpike(win, p95, latencyHistory, latencyEwma.getOrElse(p95), config)
              .foreach(findings += _)
          }
        }
      }

      countHistory = countHistory :+ reqCount
      errorHistory = errorHistory :+ errRate
      countEwma = Some(updateEwma(countEwma, reqCount, alpha))
      errorEwma = Some(updateEwma(errorEwma, errRate, alpha))

      p95Opt.foreach { p95 =>
        latencyHistory = latencyHistory :+ p95
        latencyEwma = Some(updateEwma(latencyEwma, p95, alpha))
      }
    }

    findings.result()
  }

  def mean(values: Vector[Double]): Double =
    if (values.isEmpty) 0.0
    else values.sum / values.size.toDouble

  def sampleStdDev(values: Vector[Double]): Double =
    if (values.size < 2) {
      0.0
    } else {
      val avg = mean(values)
      val variance = values.map(v => math.pow(v - avg, 2)).sum / (values.size - 1).toDouble
      math.sqrt(variance)
    }

  def zScore(observed: Double, baseline: Vector[Double]): Double = {
    val std = sampleStdDev(baseline)
    if (std == 0.0) 0.0
    else (observed - mean(baseline)) / std
  }

  private def evaluateRateSpike(
    win: TimeWindowStats,
    observed: Double,
    history: Vector[Double],
    ewma: Double,
    config: AnomalyConfig
  ): Option[Anomaly] = {
    val baselineMean = mean(history)
    val std = sampleStdDev(history)
    val z = if (std > 0.0) (observed - baselineMean) / std else 0.0
    val flatSpike = std == 0.0 && baselineMean > 0.0 && observed >= baselineMean * 2.0

    if (z >= config.zScoreThreshold || flatSpike) {
      val score = if (flatSpike) math.max(config.zScoreThreshold, observed / baselineMean) else z
      val desc = f"Request volume $observed%.0f exceeded baseline mean $baselineMean%.2f " +
        f"(EWMA $ewma%.2f, z=$z%.2f)"
      Some(
        Anomaly(
          windowStartMs = win.windowStartMs,
          windowEndMs = win.windowEndMs,
          kind = AnomalyKind.RateSpike,
          severity = classifySeverity(score, config.zScoreThreshold),
          metric = "request_count",
          observed = observed,
          baseline = baselineMean,
          score = score,
          threshold = config.zScoreThreshold,
          description = desc
        )
      )
    } else {
      None
    }
  }

  private def evaluateErrorBurst(
    win: TimeWindowStats,
    observed: Double,
    history: Vector[Double],
    ewma: Double,
    config: AnomalyConfig
  ): Option[Anomaly] = {
    val baselineMean = mean(history)
    val std = sampleStdDev(history)
    val z = if (std > 0.0) (observed - baselineMean) / std else 0.0
    val ewmaDelta = observed - ewma
    val zTriggered = z >= config.zScoreThreshold && observed >= config.errorRateSpikeThreshold
    val ewmaTriggered =
      ewmaDelta >= config.errorRateSpikeThreshold && observed >= config.errorRateSpikeThreshold

    if (zTriggered || ewmaTriggered) {
      val score =
        if (zTriggered) z
        else {
          val ratio = ewmaDelta / math.max(config.errorRateSpikeThreshold, 1e-6)
          math.max(config.zScoreThreshold, ratio * config.zScoreThreshold)
        }
      val obsPct = observed * 100.0
      val basePct = baselineMean * 100.0
      val ewmaPct = ewma * 100.0
      val desc = f"Error rate $obsPct%.1f%% spiked above baseline $basePct%.1f%% " +
        f"(EWMA $ewmaPct%.1f%%, z=$z%.2f)"
      Some(
        Anomaly(
          windowStartMs = win.windowStartMs,
          windowEndMs = win.windowEndMs,
          kind = AnomalyKind.ErrorBurst,
          severity = classifySeverity(score, config.zScoreThreshold),
          metric = "error_rate",
          observed = observed,
          baseline = baselineMean,
          score = score,
          threshold = config.zScoreThreshold,
          description = desc
        )
      )
    } else {
      None
    }
  }

  private def evaluateLatencySpike(
    win: TimeWindowStats,
    observed: Double,
    history: Vector[Double],
    ewma: Double,
    config: AnomalyConfig
  ): Option[Anomaly] = {
    val baselineMean = mean(history)
    val std = sampleStdDev(history)
    val z = if (std > 0.0) (observed - baselineMean) / std else 0.0
    val ratio = if (baselineMean > 0.0) observed / baselineMean else 1.0
    val zTriggered = z >= config.zScoreThreshold && ratio >= 1.25
    val ratioTriggered = std == 0.0 && baselineMean > 0.0 && ratio >= config.latencyRatioThreshold

    if (zTriggered || ratioTriggered) {
      val score = if (ratioTriggered) math.max(config.zScoreThreshold, ratio) else z
      val desc = f"p95 latency $observed%.1fms exceeded baseline $baselineMean%.1fms " +
        f"(EWMA $ewma%.1fms, ratio=${ratio}%.2fx, z=$z%.2f)"
      Some(
        Anomaly(
          windowStartMs = win.windowStartMs,
          windowEndMs = win.windowEndMs,
          kind = AnomalyKind.LatencySpike,
          severity = classifySeverity(score, config.zScoreThreshold),
          metric = "p95_latency_ms",
          observed = observed,
          baseline = baselineMean,
          score = score,
          threshold = config.zScoreThreshold,
          description = desc
        )
      )
    } else {
      None
    }
  }

  private def updateEwma(previous: Option[Double], current: Double, alpha: Double): Double =
    previous match {
      case Some(prev) => alpha * current + (1.0 - alpha) * prev
      case None       => current
    }

  private def classifySeverity(score: Double, threshold: Double): AnomalySeverity =
    if (score >= threshold * 1.6) AnomalySeverity.High
    else if (score >= threshold * 1.2) AnomalySeverity.Medium
    else AnomalySeverity.Low

}
