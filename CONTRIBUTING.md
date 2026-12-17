# Contributing to pi-java-sdk

Thanks for your interest in improving pi-java-sdk! We welcome bug reports,
feature requests, documentation improvements, and pull requests.

## Getting Started

1. Fork the repository and clone your fork.
2. Install **Java 17+** and **Maven 3.6+**.
3. Run the test suite:

   ```bash
   mvn clean test
   ```

4. Make your changes on a feature branch:

   ```bash
   git checkout -b feat/short-description
   ```

## Development Guidelines

- Keep wire formats, session JSONL format, stop reasons, and public API names
  aligned with the TypeScript pi SDK where applicable.
- Prefer established JVM libraries over hand-written infrastructure
  (Jackson for JSON/YAML, OkHttp + okhttp-sse for HTTP/SSE, java-diff-utils for
  diffs, ImageIO/TwelveMonkeys for images, AWS SDK v2 for Bedrock).
- Java 17: avoid newer language features (no pattern matching for switch,
  no records with custom serialization features unavailable in 17).
- Add or update tests for every bug fix or feature. All tests must pass before
  submitting a pull request.
- Do not commit generated files (`target/`), `.DS_Store`, or IDE configuration.
- Keep changes focused; avoid unrelated formatting churn.

## Building and Verifying

```bash
mvn clean test
mvn clean package
```

`mvn package` builds the main jar plus sources and Javadoc jars.

## Commit Messages

We use [Conventional Commits](https://www.conventionalcommits.org/):

```
feat(provider): add ... 
fix(tools): resolve ...
docs: update ...
test: cover ...
chore: update ...
```

Keep the subject in the imperative mood and under ~72 characters. Reference
issues or pull requests in the body when relevant.

## Pull Requests

- Describe **what** changed, **why**, and **how it was tested**.
- Link related issues (`Fixes #123`).
- Ensure CI is green and the PR checklist is complete.
- Be responsive to review feedback; small, incremental updates are easier to
  review.

## Reporting Issues

- Use the issue templates and include minimal reproduction steps, expected vs
  actual behavior, Java/Maven versions, and relevant logs (redact secrets).
- For security vulnerabilities, follow [SECURITY.md](SECURITY.md) instead of
  opening a public issue.

## Code of Conduct

By participating, you agree to abide by our
[Code of Conduct](CODE_OF_CONDUCT.md).

## License

By contributing, you agree that your contributions will be licensed under the
project's [MIT License](LICENSE).
