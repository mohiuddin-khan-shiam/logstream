package io.logstream

object Windowing {

  def aggregateTumbling(
    events: Vector[LogEvent],
    windowSizeMs: Long
  ): Vector[TimeWindowStats] = {
    require(windowSizeMs > 0L, "windowSizeMs must be positive")
    if (events.isEmpty) {
      Vector.empty
    } else {
      val grouped = events.groupBy { ev =>
        Math.floorDiv(ev.timestampEpochMs, windowSizeMs) * windowSizeMs
      }
      grouped.toVector
        .sortBy(_._1)
        .map { case (startMs, bucket) =>
          summarizeWindow(startMs, startMs + windowSizeMs, bucket)
        }
    }
  }

  def aggregateSliding(
    events: Vector[LogEvent],
    windowSizeMs: Long,
    slideMs: Long
  ): Vector[TimeWindowStats] = {
    require(windowSizeMs > 0L, "windowSizeMs must be positive")
    require(slideMs > 0L, "slideMs must be positive")
    if (events.isEmpty) {
      Vector.empty
    } else {
      val assignments =
        for {
          ev <- events
          startMs <- windowStartsFor(ev.timestampEpochMs, windowSizeMs, slideMs)
        } yield (startMs, ev)

      assignments
        .groupMap(_._1)(_._2)
        .toVector
        .sortBy(_._1)
        .map { case (startMs, bucket) =>
          summarizeWindow(startMs, startMs + windowSizeMs, bucket)
        }
    }
  }

  def percentile(sortedValues: Vector[Double], q: Double): Double = {
    require(sortedValues.nonEmpty, "sortedValues must be non-empty")
    require(q >= 0.0 && q <= 1.0, "q must be in [0, 1]")
    if (sortedValues.size == 1) {
      sortedValues.head
    } else {
      val pos = q * (sortedValues.size - 1)
      val lower = math.floor(pos).toInt
      val upper = math.ceil(pos).toInt
      val weight = pos - lower
      sortedValues(lower) + weight * (sortedValues(upper) - sortedValues(lower))
    }
  }

  def summarizeWindow(
    windowStartMs: Long,
    windowEndMs: Long,
    events: Vector[LogEvent]
  ): TimeWindowStats = {
    val count = events.size
    val errorCount = events.count(_.isError)
    val clientErrorCount = events.count(_.isClientError)
    val errorRate =
      if (count == 0) 0.0
      else errorCount.toDouble / count.toDouble
    val bytesTotal = events.iterator.flatMap(_.bytes).sum

    val latencies = events.flatMap(_.latencyMs).filter(v => !v.isNaN && !v.isInfinite).sorted
    val latencyStats =
      if (latencies.isEmpty) {
        None
      } else {
        val mean = latencies.sum / latencies.size.toDouble
        Some(
          LatencyPercentiles(
            p50 = percentile(latencies, 0.50),
            p95 = percentile(latencies, 0.95),
            p99 = percentile(latencies, 0.99),
            max = latencies.last,
            mean = mean
          )
        )
      }

    val topPaths = events
      .groupBy(_.path)
      .view
      .mapValues(_.size)
      .toVector
      .sortBy { case (path, hits) => (-hits, path) }
      .take(5)

    TimeWindowStats(
      windowStartMs = windowStartMs,
      windowEndMs = windowEndMs,
      requestCount = count,
      errorCount = errorCount,
      clientErrorCount = clientErrorCount,
      errorRate = errorRate,
      bytesTotal = bytesTotal,
      latency = latencyStats,
      topPaths = topPaths
    )
  }

  private def windowStartsFor(
    timestampMs: Long,
    windowSizeMs: Long,
    slideMs: Long
  ): Vector[Long] = {
    val lastStart = Math.floorDiv(timestampMs, slideMs) * slideMs
    val rawFirst = Math.floorDiv(timestampMs - windowSizeMs + 1L, slideMs) * slideMs
    val firstStart =
      if (rawFirst + windowSizeMs <= timestampMs) rawFirst + slideMs
      else rawFirst

    val builder = Vector.newBuilder[Long]
    var current = firstStart
    while (current <= lastStart) {
      builder += current
      current += slideMs
    }
    builder.result()
  }

}
