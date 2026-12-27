package io.logstream

import java.time.Instant

object Reporter {

  def renderJson(report: AnomalyReport): String = {
    val windowsJson = report.windows.map(renderWindowJson).mkString(",\n    ")
    val anomaliesJson = report.anomalies.map(renderAnomalyJson).mkString(",\n    ")
    val windowsBlock = if (report.windows.isEmpty) "[]" else s"[\n    $windowsJson\n  ]"
    val anomaliesBlock = if (report.anomalies.isEmpty) "[]" else s"[\n    $anomaliesJson\n  ]"

    s"""{
       |  "generatedAt": "${escapeJson(formatTimestampIso(report.generatedAtEpochMs))}",
       |  "totalEvents": ${report.totalEvents},
       |  "parseErrors": ${report.parseErrors},
       |  "windowSizeMs": ${report.windowSizeMs},
       |  "slideMs": ${report.slideMs},
       |  "windowCount": ${report.windows.size},
       |  "anomalyCount": ${report.anomalies.size},
       |  "windows": $windowsBlock,
       |  "anomalies": $anomaliesBlock
       |}""".stripMargin
  }

  def renderMarkdown(report: AnomalyReport): String = {
    val sb = new StringBuilder
    sb.append("# LogStream Anomaly Report\n\n")
    sb.append(s"- **Generated:** `${formatTimestampIso(report.generatedAtEpochMs)}`\n")
    sb.append(s"- **Total Events:** ${report.totalEvents}\n")
    sb.append(s"- **Parse Errors:** ${report.parseErrors}\n")
    sb.append(
      s"- **Window / Slide:** ${report.windowSizeMs / 1000L}s / ${report.slideMs / 1000L}s\n"
    )
    sb.append(s"- **Windows Analyzed:** ${report.windows.size}\n")
    sb.append(s"- **Anomalies Detected:** ${report.anomalies.size}\n\n")

    sb.append("## Window Metrics\n\n")
    if (report.windows.isEmpty) {
      sb.append("_No valid log events fell into any window._\n\n")
    } else {
      sb.append(
        "| Window Start | Requests | Errors | Error Rate | p50 (ms) | p95 (ms) | p99 (ms) |\n"
      )
      sb.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: |\n")
      report.windows.foreach { w =>
        val errPct = f"${w.errorRate * 100.0}%.1f%%"
        val p50 = w.latency.map(l => f"${l.p50}%.1f").getOrElse("-")
        val p95 = w.latency.map(l => f"${l.p95}%.1f").getOrElse("-")
        val p99 = w.latency.map(l => f"${l.p99}%.1f").getOrElse("-")
        val start = formatTimestampIso(w.windowStartMs)
        sb.append(
          s"| `$start` | ${w.requestCount} | ${w.errorCount} | $errPct | $p50 | $p95 | $p99 |\n"
        )
      }
      sb.append("\n")
    }

    sb.append("## Anomalies\n\n")
    if (report.anomalies.isEmpty) {
      sb.append("No anomalies detected.\n")
    } else {
      sb.append(
        "| Window Start | Kind | Severity | Metric | Observed | Baseline | Score | Details |\n"
      )
      sb.append("| --- | --- | --- | --- | ---: | ---: | ---: | --- |\n")
      report.anomalies.foreach { a =>
        val start = formatTimestampIso(a.windowStartMs)
        val obs = f"${a.observed}%.3f"
        val base = f"${a.baseline}%.3f"
        val score = f"${a.score}%.2f"
        val desc = a.description.replace("|", "\\|")
        sb.append(
          s"| `$start` | `${a.kind}` | `${a.severity}` | `${a.metric}` | $obs | $base | $score | $desc |\n"
        )
      }
    }

    sb.toString()
  }

  def formatTimestampIso(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).toString

  def escapeJson(value: String): String = {
    val sb = new StringBuilder(value.length + 8)
    value.foreach {
      case '"'           => sb.append("\\\"")
      case '\\'          => sb.append("\\\\")
      case '\b'          => sb.append("\\b")
      case '\f'          => sb.append("\\f")
      case '\n'          => sb.append("\\n")
      case '\r'          => sb.append("\\r")
      case '\t'          => sb.append("\\t")
      case ch if ch < 32 => sb.append(f"\\u${ch.toInt}%04x")
      case ch            => sb.append(ch)
    }
    sb.toString()
  }

  private def renderWindowJson(w: TimeWindowStats): String = {
    val latencyJson = w.latency match {
      case None => "null"
      case Some(l) =>
        f"""{"p50": ${l.p50}%.3f, "p95": ${l.p95}%.3f, "p99": ${l.p99}%.3f, "max": ${l.max}%.3f, "mean": ${l.mean}%.3f}"""
    }
    val pathsJson = w.topPaths
      .map { case (path, count) =>
        s"""{"path": "${escapeJson(path)}", "count": $count}"""
      }
      .mkString("[", ", ", "]")

    s"""{"windowStart": "${escapeJson(
        formatTimestampIso(w.windowStartMs)
      )}", "windowEnd": "${escapeJson(
        formatTimestampIso(w.windowEndMs)
      )}", "requestCount": ${w.requestCount}, "errorCount": ${w.errorCount}, "clientErrorCount": ${w.clientErrorCount}, "errorRate": ${formatDouble(
        w.errorRate
      )}, "bytesTotal": ${w.bytesTotal}, "latency": $latencyJson, "topPaths": $pathsJson}"""
  }

  private def renderAnomalyJson(a: Anomaly): String =
    s"""{"windowStart": "${escapeJson(
        formatTimestampIso(a.windowStartMs)
      )}", "windowEnd": "${escapeJson(
        formatTimestampIso(a.windowEndMs)
      )}", "kind": "${a.kind}", "severity": "${a.severity}", "metric": "${escapeJson(
        a.metric
      )}", "observed": ${formatDouble(a.observed)}, "baseline": ${formatDouble(
        a.baseline
      )}, "score": ${formatDouble(a.score)}, "threshold": ${formatDouble(
        a.threshold
      )}, "description": "${escapeJson(a.description)}"}"""

  private def formatDouble(value: Double): String =
    if (value.isNaN || value.isInfinite) "0.0"
    else f"$value%.4f"

}
