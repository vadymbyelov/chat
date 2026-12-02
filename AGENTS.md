# Repository Guidelines

## Project layout

Start at `.local/RMI/index.html` for the catalog of *Mastering RMI* examples. Each example has its own Ant project. The `jboss/` directory alongside the examples contains the server bundled for `helloejb`.

- Java sources live in each example's `src/main/`. In `chat/src/main/masteringrmi/chat/`, `interfaces/` contains shared remote contracts, `server/` implements them, and `client/` contains the GUI and headless test client.
- `src/resources/` holds runtime properties, security policies, and applet HTML. JAR manifests live in `src/etc/`. Check `src/docs/index.html` for example-specific launch instructions.
- `lib/` holds build tools. Examples with additional runtime JARs keep them in `src/lib/`. Ant writes generated files to `build/` and `dist/`.

## Build and run

For the modern browser chat, use JDK 25 and run `./mvnw test` or `./mvnw spring-boot:run` from `chat-app/`. See `chat-app/README.md` for setup and verification.

From `.local/RMI/chat`, run `ant -buildfile src/build/build.xml main` to package the server and test client in `dist/bin/`. Chat needs a compiler that accepts Java 1.4 syntax and a JDK with `rmic`. On Windows, set `JAVA_HOME` to that JDK and run `build.bat main` from `src/build/` to use the bundled Ant.

To run the standalone serialization example with a current JDK, start at the repository root.

```sh
cd .local/RMI/marshaling
mkdir -p build/classes
javac -encoding ISO-8859-1 -d build/classes src/main/masteringrmi/marshaling/Main.java
java -cp build/classes masteringrmi.marshaling.Main
```

## Java style

Use three spaces per indentation level and place class and method opening braces on their own lines. Use `UpperCamelCase` for types, `lowerCamelCase` for methods and fields, and the `Impl` suffix for remote implementations such as `TopicServerImpl`. Follow the surrounding formatting when editing.

## Testing

The examples use manual checks and define no unit-test framework or coverage threshold. The serialization example should print `11=11`, `null=null`, and `1=1` in order.

For chat, start `java -jar server.jar` in `chat/dist/bin/`. Once the server reports registration, run `java -jar test.jar 2 10 1` from the same directory in another terminal. Two clients subscribe to topic 1 and one sends ten messages. Check for `Clients removed` followed by timing results.

## Commits and pull requests

This checkout has no Git history. Use a short imperative subject such as `Fix chat listener cleanup`. In a pull request, name the affected example, describe the behavior change, and include the verification command and its result. Link a related issue when available.

## Agent skills

### Issue tracker

Issues and specs use local Markdown under `.scratch/`.
See `docs/agents/issue-tracker.md`.

### Domain docs

The repository uses a single-context layout with `GLOSSARY.md`
and `docs/adr/` at the root. See `docs/agents/domain.md`.
