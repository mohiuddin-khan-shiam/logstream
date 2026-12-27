# Security Policy

## Supported Versions

| Version | Supported |
| --- | --- |
| `0.1.x` | Yes |

## Reporting a Vulnerability

Please do **not** open a public GitHub issue for security vulnerabilities. Report suspected issues privately using GitHub Security Advisories.

Include:
- Affected file/component and version.
- Minimal reproducing log input or CLI invocation.
- Expected vs. actual behavior and potential impact.

## Design Notes

- The flat-JSON parser intentionally rejects nested objects and arrays to avoid deep recursion / stack exhaustion on untrusted log lines.
- No shell execution, dynamic code loading, or network I/O is performed.
