package io.logstream

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import scala.util.Try

object Parser {

  sealed trait JsonValue {
    def asString: Option[String] = this match {
      case JsonValue.Str(v) => Some(v)
      case _                => None
    }

    def asDouble: Option[Double] = this match {
      case JsonValue.Num(v) => Some(v)
      case JsonValue.Str(v) => v.trim.toDoubleOption
      case _                => None
    }

    def asLong: Option[Long] = this match {
      case JsonValue.Num(v) if v.isWhole => Some(v.toLong)
      case JsonValue.Str(v)              => v.trim.toLongOption
      case _                             => None
    }
  }

  object JsonValue {
    final case class Str(value: String) extends JsonValue
    final case class Num(value: Double) extends JsonValue
    final case class Bool(value: Boolean) extends JsonValue
    case object Null extends JsonValue
  }

  private val ClfTimestampFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd/MMM/yyyy:HH:mm:ss Z", Locale.ENGLISH)

  private val ClfPattern =
    """^(\S+)\s+(\S+)\s+(\S+)\s+\[([^\]]+)\]\s+"([^"]*)"\s+(\d{3})\s+(\d+|-)(?:\s+"([^"]*)"\s+"([^"]*)")?(?:\s+(\d+(?:\.\d+)?)(?:ms)?)?\s*$""".r

  def parseLines(
    lines: Iterable[String],
    format: Option[LogFormat] = None
  ): ParseBatch = {
    val events = Vector.newBuilder[LogEvent]
    val errors = Vector.newBuilder[ParseError]
    var lineNo = 0

    lines.foreach { raw =>
      lineNo += 1
      val trimmed = raw.trim
      if (trimmed.nonEmpty && !trimmed.startsWith("#")) {
        parseLine(trimmed, lineNo, format) match {
          case Right(event) => events += event
          case Left(err)    => errors += err
        }
      }
    }

    ParseBatch(events.result(), errors.result())
  }

  def parseLine(
    line: String,
    lineNumber: Int,
    format: Option[LogFormat] = None
  ): Either[ParseError, LogEvent] = {
    val trimmed = line.trim
    if (trimmed.isEmpty) {
      Left(ParseError(lineNumber, line, "Empty log line"))
    } else {
      val resolved = format.getOrElse {
        if (trimmed.startsWith("{")) LogFormat.JsonLines
        else LogFormat.CommonLogFormat
      }
      val result = resolved match {
        case LogFormat.JsonLines       => parseJsonLog(trimmed, lineNumber)
        case LogFormat.CommonLogFormat => parseClfLog(trimmed, lineNumber)
      }
      result.left.map(reason => ParseError(lineNumber, line, reason))
    }
  }

  def parseFlatJson(line: String): Either[String, Map[String, JsonValue]] =
    new FlatJsonParser(line).parseObject()

  private def parseJsonLog(line: String, lineNumber: Int): Either[String, LogEvent] =
    for {
      fields <- parseFlatJson(line)
      tsMs <- extractTimestamp(fields)
    } yield {
      val method = firstString(fields, "method", "http_method").getOrElse("UNKNOWN").toUpperCase
      val path = firstString(fields, "path", "url", "uri", "endpoint").getOrElse("/")
      val status = firstInt(fields, "status", "status_code", "code").getOrElse(200)
      val latency = firstDouble(fields, "latency_ms", "duration_ms", "latency", "rt")
      val bytes = firstLong(fields, "bytes", "size", "body_bytes_sent")
      val level = firstString(fields, "level", "severity")
        .map(LogLevel.parse)
        .getOrElse(LogLevel.fromStatus(status))
      val message = firstString(fields, "message", "msg")

      LogEvent(
        timestampEpochMs = tsMs,
        method = method,
        path = path,
        status = status,
        latencyMs = latency,
        bytes = bytes,
        level = level,
        message = message,
        rawLine = line,
        lineNumber = lineNumber
      )
    }

  private def parseClfLog(line: String, lineNumber: Int): Either[String, LogEvent] =
    line match {
      case ClfPattern(_, _, _, rawTs, request, statusStr, bytesStr, _, _, latencyStr) =>
        for {
          tsMs <- parseClfTimestamp(rawTs)
          status <- statusStr.toIntOption.toRight(s"Invalid HTTP status: $statusStr")
        } yield {
          val (method, path) = splitRequestLine(request)
          val bytes =
            if (bytesStr == "-") None
            else bytesStr.toLongOption
          val latency = Option(latencyStr).flatMap(_.toDoubleOption)
          val level = LogLevel.fromStatus(status)

          LogEvent(
            timestampEpochMs = tsMs,
            method = method,
            path = path,
            status = status,
            latencyMs = latency,
            bytes = bytes,
            level = level,
            message = None,
            rawLine = line,
            lineNumber = lineNumber
          )
        }
      case _ =>
        Left("Line does not match Common Log Format")
    }

  private def splitRequestLine(request: String): (String, String) = {
    val parts = request.trim.split("\\s+")
    if (parts.length >= 2) (parts(0).toUpperCase, parts(1))
    else if (parts.length == 1 && parts(0).nonEmpty) ("UNKNOWN", parts(0))
    else ("UNKNOWN", "/")
  }

  private def parseClfTimestamp(raw: String): Either[String, Long] =
    Try(OffsetDateTime.parse(raw.trim, ClfTimestampFormatter).toInstant.toEpochMilli).toEither.left
      .map(err => s"Invalid CLF timestamp '$raw': ${err.getMessage}")

  private def extractTimestamp(fields: Map[String, JsonValue]): Either[String, Long] = {
    val valueOpt = fields
      .get("timestamp")
      .orElse(fields.get("ts"))
      .orElse(fields.get("time"))

    valueOpt match {
      case Some(JsonValue.Str(s)) => parseTimestampString(s)
      case Some(JsonValue.Num(n)) =>
        if (n.isNaN || n.isInfinite) Left("Invalid numeric timestamp")
        else if (math.abs(n) < 1e11) Right((n * 1000.0).round)
        else Right(n.round)
      case Some(_) => Left("Unsupported timestamp field type")
      case None    => Left("Missing required timestamp field (timestamp, ts, or time)")
    }
  }

  private def parseTimestampString(raw: String): Either[String, Long] = {
    val trimmed = raw.trim
    Try(Instant.parse(trimmed).toEpochMilli)
      .orElse(Try(OffsetDateTime.parse(trimmed).toInstant.toEpochMilli))
      .toEither
      .left
      .flatMap { _ =>
        trimmed.toDoubleOption match {
          case Some(n) if math.abs(n) < 1e11 => Right((n * 1000.0).round)
          case Some(n)                       => Right(n.round)
          case None                          => Left(s"Unparseable timestamp: '$raw'")
        }
      }
  }

  private def firstString(fields: Map[String, JsonValue], keys: String*): Option[String] =
    keys.iterator.flatMap(k => fields.get(k).flatMap(_.asString)).nextOption()

  private def firstDouble(fields: Map[String, JsonValue], keys: String*): Option[Double] =
    keys.iterator.flatMap(k => fields.get(k).flatMap(_.asDouble)).nextOption()

  private def firstLong(fields: Map[String, JsonValue], keys: String*): Option[Long] =
    keys.iterator.flatMap(k => fields.get(k).flatMap(_.asLong)).nextOption()

  private def firstInt(fields: Map[String, JsonValue], keys: String*): Option[Int] =
    firstLong(fields, keys*).filter(v => v >= Int.MinValue && v <= Int.MaxValue).map(_.toInt)

  private final class FlatJsonParser(input: String) {
    private var pos = 0
    private val len = input.length

    def parseObject(): Either[String, Map[String, JsonValue]] = {
      skipWhitespace()
      if (pos >= len || input.charAt(pos) != '{') {
        Left("Expected JSON object starting with '{'")
      } else {
        pos += 1
        skipWhitespace()
        if (pos < len && input.charAt(pos) == '}') {
          pos += 1
          skipWhitespace()
          if (pos == len) Right(Map.empty)
          else Left(s"Unexpected trailing characters at index $pos")
        } else {
          parseMembers(Map.empty)
        }
      }
    }

    private def parseMembers(
      acc: Map[String, JsonValue]
    ): Either[String, Map[String, JsonValue]] = {
      skipWhitespace()
      for {
        key <- parseString()
        _ <- expectChar(':')
        value <- parseValue()
        result <- {
          val updated = acc.updated(key, value)
          skipWhitespace()
          if (pos >= len) {
            Left("Unterminated JSON object")
          } else {
            input.charAt(pos) match {
              case ',' =>
                pos += 1
                parseMembers(updated)
              case '}' =>
                pos += 1
                skipWhitespace()
                if (pos == len) Right(updated)
                else Left(s"Unexpected trailing characters at index $pos")
              case other =>
                Left(s"Expected ',' or '}' at index $pos, found '$other'")
            }
          }
        }
      } yield result
    }

    private def parseValue(): Either[String, JsonValue] = {
      skipWhitespace()
      if (pos >= len) {
        Left("Unexpected end of JSON input")
      } else {
        input.charAt(pos) match {
          case '"'           => parseString().map(JsonValue.Str.apply)
          case 't'           => expectLiteral("true", JsonValue.Bool(true))
          case 'f'           => expectLiteral("false", JsonValue.Bool(false))
          case 'n'           => expectLiteral("null", JsonValue.Null)
          case '{' | '['     => Left("Nested objects and arrays are not supported in flat JSON")
          case '-' | '0' | '1' | '2' | '3' | '4' | '5' | '6' | '7' | '8' | '9' =>
            parseNumber().map(JsonValue.Num.apply)
          case other =>
            Left(s"Unexpected character '$other' at index $pos")
        }
      }
    }

    private def parseString(): Either[String, String] = {
      if (pos >= len || input.charAt(pos) != '"') {
        return Left(s"Expected string opening quote at index $pos")
      }
      pos += 1
      val sb = new StringBuilder
      while (pos < len) {
        val ch = input.charAt(pos)
        pos += 1
        if (ch == '"') {
          return Right(sb.toString())
        } else if (ch == '\\') {
          if (pos >= len) {
            return Left("Unterminated escape sequence")
          }
          val esc = input.charAt(pos)
          pos += 1
          esc match {
            case '"'  => sb.append('"')
            case '\\' => sb.append('\\')
            case '/'  => sb.append('/')
            case 'b'  => sb.append('\b')
            case 'f'  => sb.append('\f')
            case 'n'  => sb.append('\n')
            case 'r'  => sb.append('\r')
            case 't'  => sb.append('\t')
            case 'u' =>
              if (pos + 4 > len) {
                return Left("Incomplete unicode escape sequence")
              }
              val hex = input.substring(pos, pos + 4)
              pos += 4
              Try(Integer.parseInt(hex, 16)).toOption match {
                case Some(code) => sb.append(code.toChar)
                case None       => return Left(s"Invalid unicode escape '\\u$hex'")
              }
            case other =>
              return Left(s"Invalid escape sequence '\\$other'")
          }
        } else if (ch < 0x20) {
          return Left(s"Unescaped control character in string at index ${pos - 1}")
        } else {
          sb.append(ch)
        }
      }
      Left("Unterminated JSON string")
    }

    private def parseNumber(): Either[String, Double] = {
      val start = pos
      if (pos < len && input.charAt(pos) == '-') pos += 1
      if (pos >= len) return Left(s"Invalid number at index $start")

      if (input.charAt(pos) == '0') {
        pos += 1
      } else if (input.charAt(pos).isDigit) {
        while (pos < len && input.charAt(pos).isDigit) pos += 1
      } else {
        return Left(s"Invalid number at index $start")
      }

      if (pos < len && input.charAt(pos) == '.') {
        pos += 1
        if (pos >= len || !input.charAt(pos).isDigit) {
          return Left(s"Invalid fractional number at index $start")
        }
        while (pos < len && input.charAt(pos).isDigit) pos += 1
      }

      if (pos < len && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
        pos += 1
        if (pos < len && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) pos += 1
        if (pos >= len || !input.charAt(pos).isDigit) {
          return Left(s"Invalid exponent in number at index $start")
        }
        while (pos < len && input.charAt(pos).isDigit) pos += 1
      }

      val token = input.substring(start, pos)
      token.toDoubleOption
        .filter(n => !n.isNaN && !n.isInfinite)
        .toRight(s"Invalid number '$token'")
    }

    private def expectChar(expected: Char): Either[String, Unit] = {
      skipWhitespace()
      if (pos < len && input.charAt(pos) == expected) {
        pos += 1
        Right(())
      } else {
        Left(s"Expected '$expected' at index $pos")
      }
    }

    private def expectLiteral(literal: String, value: JsonValue): Either[String, JsonValue] =
      if (input.startsWith(literal, pos)) {
        pos += literal.length
        Right(value)
      } else {
        Left(s"Expected literal '$literal' at index $pos")
      }

    private def skipWhitespace(): Unit =
      while (pos < len && isJsonWhitespace(input.charAt(pos))) {
        pos += 1
      }

    private def isJsonWhitespace(ch: Char): Boolean =
      ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r'

  }

}
