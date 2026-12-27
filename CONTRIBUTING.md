# Contributing to `logstream`

Thank you for your interest in contributing!

## Development Workflow

1. Fork the repository and create a feature branch from `main`.
2. Keep runtime dependencies at zero (Scala 3 / JDK stdlib only).
3. Add or update MUnit tests in `src/test/scala/io/logstream/`.
4. Verify formatting and tests before opening a pull request:

```bash
sbt scalafmtCheckAll test
```

## Guidelines

- Prefer immutable case classes, pure functions, and explicit `Either`/`Option` error handling.
- Avoid throwing exceptions for expected input/parse errors.
- Keep commits focused and well-described.
