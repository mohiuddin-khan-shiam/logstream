# logstream

Type-safe, immutable, pure Scala 3.4 log-aggregation and windowed anomaly-detection pipeline library and CLI with **zero external runtime dependencies**.

> **Local Verification Status:** `NOT EXECUTED LOCALLY (SDK unavailable — CI-pending)`
> Neither `scala` nor `sbt` is installed on the authoring Windows machine. All source files, MUnit tests, and formatting rules have been hand-audited and wired to GitHub Actions CI (`sbt scalafmtCheckAll test` on JDK 21).

## Features

- **Zero-dependency log parsing (`io.logstream.Parser`)**
  - Pure Scala flat-JSON parser supporting escapes, unicode `\uXXXX`, numbers, booleans, and `null` (safely rejects nested objects/arrays and malformed JSON).
  - Common Log Format (CLF) and Combined Log Format parser with optional trailing latency tokens (`42.5` or `42.5ms`).
  - Automatic format detection, blank/comment line skipping, and structured `ParseError` tracking with 1-based line numbers.
- **Pure functional time-windowing (`io.logstream.Windowing`)**
  - Tumbling and sliding window aggregation aligned cleanly with `Math.floorDiv`.
  - Computes request count, 5xx/error count, 4xx client error count, error rate, total bytes, top 5 paths, and linear-interpolation latency percentiles (`p50`, `p95`, `p99`, `max`, `mean`).
- **Online Z-score & EWMA anomaly detection (`io.logstream.AnomalyDetector`)**
  - Evaluates each window strictly against *prior* windows (no future leakage).
  - Detects `RateSpike`, `ErrorBurst`, and `LatencySpike` with `Low` / `Medium` / `High` severity classification.
  - Handles zero-variance flat baselines gracefully without division by zero.
- **Structured reporting & CLI (`io.logstream.Reporter`, `io.logstream.Main`)**
  - Emits self-contained JSON (custom escaping, zero deps) or Markdown tables.
  - Supports `--fail-on-anomaly` for CI/CD alerting pipelines (exit code `2`).

## Project Layout

```text
logstream/
├── build.sbt
├── .scalafmt.conf
├── project/
│   ├── build.properties
│   └── plugins.sbt
├── examples/
│   └── access.log
├── src/
│   ├── main/scala/io/logstream/
│   │   ├── Model.scala
│   │   ├── Parser.scala
│   │   ├── Windowing.scala
│   │   ├── AnomalyDetector.scala
│   │   ├── Reporter.scala
│   │   └── Main.scala
│   └── test/scala/io/logstream/
│       ├── ParserSpec.scala
│       ├── WindowingSpec.scala
│       └── AnomalyDetectorSpec.scala
└── .github/workflows/
    ├── ci.yml
    └── maintenance.yml
```

## Quick Start

Requires **JDK 21** and **sbt 1.10+**.

```bash
# Run unit tests
sbt test

# Check formatting
sbt scalafmtCheckAll

# Analyze the bundled sample log (Markdown output)
sbt "run --input examples/access.log --window-sec 60 --format markdown"

# Emit JSON report and exit 2 if anomalies are detected
sbt "run --input examples/access.log --window-sec 60 --slide-sec 30 --format json --fail-on-anomaly"

# Read from stdin
cat examples/access.log | sbt "run --input - --format json"
```

## CLI Options

| Flag | Default | Description |
| --- | --- | --- |
| `--input <path\|->` | `-` | Input log file path or `-` for stdin |
| `--output <path>` | stdout | Write report to file |
| `--format <markdown\|json>` | `markdown` | Output report format |
| `--log-format <auto\|json\|clf>` | `auto` | Input log parser mode |
| `--window-sec <n>` | `60` | Window size in seconds |
| `--slide-sec <n>` | tumbling | Slide interval in seconds |
| `--z-threshold <x>` | `2.5` | Z-score anomaly threshold |
| `--ewma-alpha <x>` | `0.3` | EWMA smoothing factor in `(0, 1]` |
| `--min-baseline <n>` | `3` | Minimum prior windows before flagging |
| `--error-threshold <x>` | `0.10` | Minimum error-rate spike in `[0, 1]` |
| `--fail-on-anomaly` | `false` | Exit with code `2` when anomalies are detected |
| `--version` | — | Print version and exit |
| `-h`, `--help` | — | Show usage and exit |

## Exit Codes

- `0`: Completed without errors (or anomalies detected without `--fail-on-anomaly`).
- `1`: Invalid CLI arguments or I/O error.
- `2`: Anomalies detected while `--fail-on-anomaly` is enabled.

## License

MIT — © 2026 S. M. Mohiuddin Khan Shiam. See [LICENSE](LICENSE).
