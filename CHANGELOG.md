# Changelog

All notable changes to `logstream` are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.0] - 2026-12-27

### Added
- Immutable Scala 3.4 domain models (`Model.scala`).
- Zero-dependency flat-JSON and Common/Combined Log Format parser (`Parser.scala`).
- Pure functional tumbling and sliding time-window aggregator with linear-interpolation latency percentiles (`Windowing.scala`).
- Online Z-score and EWMA anomaly detector covering rate spikes, error bursts, and latency spikes (`AnomalyDetector.scala`).
- Zero-dependency JSON and Markdown report renderers (`Reporter.scala`).
- Command-line entry point with `--fail-on-anomaly` exit code support (`Main.scala`).
- MUnit test suites covering parsing, windowing, anomaly detection, reporting, and CLI argument parsing.
- GitHub Actions CI (`ci.yml`) and scheduled maintenance check (`maintenance.yml`).
