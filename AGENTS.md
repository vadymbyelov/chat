# Repository Guidelines

## Project layout

- `chat-app/src/main/java/dev/localchat/` holds the Spring Boot backend.
- `chat-app/src/main/resources/` holds the application configuration and browser client.
- `chat-app/src/test/java/dev/localchat/` holds the Java tests. Standalone browser prototypes live in `chat-app/prototypes/`.

## Build and run

Use JDK 25 and run `./mvnw spring-boot:run` from `chat-app/`. See `chat-app/README.md` for setup and verification.

## Java style

Use three spaces per indentation level and place class and method opening braces on their own lines. Use `UpperCamelCase` for types and `lowerCamelCase` for methods and fields. Follow the surrounding formatting when editing.

## Testing

Run `./mvnw test` from `chat-app/` with JDK 25. Follow the browser walkthroughs in `chat-app/README.md` for manual verification.

## Commits and pull requests

Use a short imperative subject such as `Fix chat listener cleanup`. In a pull request, name the affected component, describe the behavior change, and include the verification command and its result. Link a related issue when available.

## Agent skills

### Issue tracker

Issues and specs use local Markdown under `.scratch/`.
See `docs/agents/issue-tracker.md`.

### Domain docs

The repository uses a single-context layout with `GLOSSARY.md`
and `docs/adr/` at the root. See `docs/agents/domain.md`.
