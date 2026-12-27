package io.logstream

enum LogFormat {
  case JsonLines
  case CommonLogFormat
}

enum LogLevel(val severity: Int) {
  case Debug extends LogLevel(10)
  case Info extends LogLevel(20)
  case Warn extends LogLevel(30)
  case Error extends LogLevel(40)
}

object LogLevel {

  def parse(value: String): LogLevel =
    value.trim.toLowerCase match {
      case "debug" | "trace"   => LogLevel.Debug
      case "info" | "notice"   => LogLevel.Info
      case "warn" | "warning"  => LogLevel.Warn
      case "error" | "fatal"   => LogLevel.Error
      case "critical" | "crit" => LogLevel.Error
      case _                   => LogLevel.Info
    }

  def fromStatus(status: Int): LogLevel =
    if (status >= 500) LogLevel.Error
    else if (status >= 400) LogLevel.Warn
    else LogLevel.Info

}

final case class LogEvent(
  timestampEpochMs: Long,
  method: String,
  path: String,
  status: Int,
  latencyMs: Option[Double],
  bytes: Option[Long],
  level: LogLevel,
  message: Option[String],
  rawLine: String,
  lineNumber: Int
) {

  def isError: Boolean =
    status >= 500 || level == LogLevel.Error

  def isClientError: Boolean =
    status >= 400 && status < 500

}

final case class ParseError(
  lineNumber: Int,
  rawLine: String,
  reason: String
)

final case class ParseBatch(
  events: Vector[LogEvent],
  errors: Vector[ParseError]
)

final case class LatencyPercentiles(
  p50: Double,
  p95: Double,
  p99: Double,
  max: Double,
  mean: Double
)

final case class TimeWindowStats(
  windowStartMs: Long,
  windowEndMs: Long,
  requestCount: Int,
  errorCount: Int,
  clientErrorCount: Int,
  errorRate: Double,
  bytesTotal: Long,
  latency: Option[LatencyPercentiles],
  topPaths: Vector[(String, Int)]
)

enum AnomalyKind {
  case RateSpike
  case ErrorBurst
  case LatencySpike
}

enum AnomalySeverity {
  case Low
  case Medium
  case High
}

final case class Anomaly(
  windowStartMs: Long,
  windowEndMs: Long,
  kind: AnomalyKind,
  severity: AnomalySeverity,
  metric: String,
  observed: Double,
  baseline: Double,
  score: Double,
  threshold: Double,
  description: String
)

final case class AnomalyConfig(
  zScoreThreshold: Double = 2.5,
  ewmaAlpha: Double = 0.3,
  minBaselineWindows: Int = 3,
  errorRateSpikeThreshold: Double = 0.10,
  latencyRatioThreshold: Double = 2.0,
  minRequestsPerWindow: Int = 1
) {
  require(zScoreThreshold > 0.0, "zScoreThreshold must be positive")
  require(ewmaAlpha > 0.0 && ewmaAlpha <= 1.0, "ewmaAlpha must be in (0, 1]")
  require(minBaselineWindows >= 1, "minBaselineWindows must be at least 1")

  require(
    errorRateSpikeThreshold >= 0.0 && errorRateSpikeThreshold <= 1.0,
    "errorRateSpikeThreshold must be in [0, 1]"
  )

  require(latencyRatioThreshold >= 1.0, "latencyRatioThreshold must be >= 1.0")
  require(minRequestsPerWindow >= 1, "minRequestsPerWindow must be at least 1")
}

final case class AnomalyReport(
  generatedAtEpochMs: Long,
  totalEvents: Int,
  parseErrors: Int,
  windowSizeMs: Long,
  slideMs: Long,
  windows: Vector[TimeWindowStats],
  anomalies: Vector[Anomaly]
)
