package io.logstream

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.time.Instant
import scala.io.Source
import scala.util.Try
import scala.util.Using

object Main {

  val Version = "0.1.0"

  enum OutputFormat {
    case Markdown
    case Json
  }

  final case class CliOptions(
    input: String = "-",
    output: Option[String] = None,
    outputFormat: OutputFormat = OutputFormat.Markdown,
    logFormat: Option[LogFormat] = None,
    windowSec: Long = 60L,
    slideSec: Option[Long] = None,
    zThreshold: Double = 2.5,
    ewmaAlpha: Double = 0.3,
    minBaseline: Int = 3,
    errorThreshold: Double = 0.10,
    failOnAnomaly: Boolean = false,
    showHelp: Boolean = false,
    showVersion: Boolean = false
  )

  private val Usage =
    """Usage: logstream [options]
      |
      |Options:
      |  --input <path|->          Input log file path or '-' for stdin (default: -)
      |  --output <path>           Write report to file instead of stdout
      |  --format <markdown|json>  Report format (default: markdown)
      |  --log-format <auto|json|clf>
      |                            Input log format (default: auto)
      |  --window-sec <n>          Window duration in seconds (default: 60)
      |  --slide-sec <n>           Slide step in seconds (default: tumbling)
      |  --z-threshold <x>         Z-score anomaly threshold (default: 2.5)
      |  --ewma-alpha <x>          EWMA smoothing factor in (0, 1] (default: 0.3)
      |  --min-baseline <n>        Minimum prior windows before flagging (default: 3)
      |  --error-threshold <x>     Minimum error-rate spike in [0, 1] (default: 0.10)
      |  --fail-on-anomaly         Exit with code 2 when anomalies are detected
      |  --version                 Print version and exit
      |  -h, --help                Show this help text and exit
      |""".stripMargin

  def main(args: Array[String]): Unit =
    parseArgs(args) match {
      case Left(err) =>
        System.err.println(s"Error: $err")
        System.err.println(Usage)
        System.exit(1)
      case Right(opts) if opts.showHelp =>
        println(Usage)
      case Right(opts) if opts.showVersion =>
        println(s"logstream $Version")
      case Right(opts) =>
        run(opts) match {
          case Right(hasAnomalies) =>
            if (opts.failOnAnomaly && hasAnomalies) System.exit(2)
          case Left(err) =>
            System.err.println(s"Error: $err")
            System.exit(1)
        }
    }

  def parseArgs(args: Array[String]): Either[String, CliOptions] = {
    def loop(idx: Int, acc: CliOptions): Either[String, CliOptions] =
      if (idx >= args.length) {
        Right(acc)
      } else {
        args(idx) match {
          case "-h" | "--help" =>
            Right(acc.copy(showHelp = true))
          case "--version" =>
            Right(acc.copy(showVersion = true))
          case "--fail-on-anomaly" =>
            loop(idx + 1, acc.copy(failOnAnomaly = true))
          case flag @ (
                "--input" | "--output" | "--format" | "--log-format" | "--window-sec" |
                "--slide-sec" | "--z-threshold" | "--ewma-alpha" | "--min-baseline" |
                "--error-threshold"
              ) =>
            if (idx + 1 >= args.length) {
              Left(s"Missing value for $flag")
            } else {
              val value = args(idx + 1)
              applyOption(acc, flag, value).flatMap(next => loop(idx + 2, next))
            }
          case unknown =>
            Left(s"Unknown option: $unknown")
        }
      }

    loop(0, CliOptions()).flatMap(validateOptions)
  }

  private def applyOption(
    acc: CliOptions,
    flag: String,
    value: String
  ): Either[String, CliOptions] =
    flag match {
      case "--input"  => Right(acc.copy(input = value))
      case "--output" => Right(acc.copy(output = Some(value)))
      case "--format" =>
        value.trim.toLowerCase match {
          case "markdown" | "md" => Right(acc.copy(outputFormat = OutputFormat.Markdown))
          case "json"            => Right(acc.copy(outputFormat = OutputFormat.Json))
          case other             => Left(s"Unsupported report format: $other")
        }
      case "--log-format" =>
        value.trim.toLowerCase match {
          case "auto" => Right(acc.copy(logFormat = None))
          case "json" | "jsonl" =>
            Right(acc.copy(logFormat = Some(LogFormat.JsonLines)))
          case "clf" =>
            Right(acc.copy(logFormat = Some(LogFormat.CommonLogFormat)))
          case other =>
            Left(s"Unsupported log format: $other")
        }
      case "--window-sec" =>
        value.toLongOption
          .toRight(s"Invalid integer for --window-sec: $value")
          .map(n => acc.copy(windowSec = n))
      case "--slide-sec" =>
        value.toLongOption
          .toRight(s"Invalid integer for --slide-sec: $value")
          .map(n => acc.copy(slideSec = Some(n)))
      case "--z-threshold" =>
        value.toDoubleOption
          .toRight(s"Invalid number for --z-threshold: $value")
          .map(x => acc.copy(zThreshold = x))
      case "--ewma-alpha" =>
        value.toDoubleOption
          .toRight(s"Invalid number for --ewma-alpha: $value")
          .map(x => acc.copy(ewmaAlpha = x))
      case "--min-baseline" =>
        value.toIntOption
          .toRight(s"Invalid integer for --min-baseline: $value")
          .map(n => acc.copy(minBaseline = n))
      case "--error-threshold" =>
        value.toDoubleOption
          .toRight(s"Invalid number for --error-threshold: $value")
          .map(x => acc.copy(errorThreshold = x))
      case other =>
        Left(s"Unsupported option: $other")
    }

  private def validateOptions(opts: CliOptions): Either[String, CliOptions] =
    if (opts.showHelp || opts.showVersion) Right(opts)
    else if (opts.windowSec <= 0L) Left("--window-sec must be positive")
    else if (opts.slideSec.exists(_ <= 0L)) Left("--slide-sec must be positive")
    else if (opts.zThreshold <= 0.0) Left("--z-threshold must be positive")
    else if (opts.ewmaAlpha <= 0.0 || opts.ewmaAlpha > 1.0)
      Left("--ewma-alpha must be in (0, 1]")
    else if (opts.minBaseline < 1) Left("--min-baseline must be at least 1")
    else if (opts.errorThreshold < 0.0 || opts.errorThreshold > 1.0)
      Left("--error-threshold must be in [0, 1]")
    else Right(opts)

  private def run(opts: CliOptions): Either[String, Boolean] =
    for {
      lines <- readLines(opts.input)
      config = AnomalyConfig(
        zScoreThreshold = opts.zThreshold,
        ewmaAlpha = opts.ewmaAlpha,
        minBaselineWindows = opts.minBaseline,
        errorRateSpikeThreshold = opts.errorThreshold
      )
      batch = Parser.parseLines(lines, opts.logFormat)
      report = AnomalyDetector.analyze(
        batch = batch,
        windowSizeMs = opts.windowSec * 1000L,
        slideMs = opts.slideSec.map(_ * 1000L),
        config = config,
        generatedAtEpochMs = Instant.now().toEpochMilli
      )
      rendered = opts.outputFormat match {
        case OutputFormat.Markdown => Reporter.renderMarkdown(report)
        case OutputFormat.Json     => Reporter.renderJson(report)
      }
      _ <- writeOutput(opts.output, rendered)
    } yield report.anomalies.nonEmpty

  private def readLines(input: String): Either[String, Vector[String]] =
    if (input == "-") {
      Try(Source.stdin.getLines().toVector).toEither.left.map(_.getMessage)
    } else {
      Using(Source.fromFile(input, StandardCharsets.UTF_8.name())) { source =>
        source.getLines().toVector
      }.toEither.left.map(err => s"Failed to read '$input': ${err.getMessage}")
    }

  private def writeOutput(outputPath: Option[String], content: String): Either[String, Unit] =
    outputPath match {
      case None =>
        print(content)
        if (!content.endsWith("\n")) println()
        Right(())
      case Some(path) =>
        Try {
          Files.writeString(Paths.get(path), content, StandardCharsets.UTF_8)
          ()
        }.toEither.left.map(err => s"Failed to write '$path': ${err.getMessage}")
    }

}
