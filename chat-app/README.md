# Local Chat

A browser chat demo with a Java 25 and Spring Boot backend. It runs on IPv4 loopback and serves the UI and WebSocket endpoint from the same origin.

## Run locally

Install JDK 25 and point `JAVA_HOME` at its installation directory in the terminal where you’ll run Maven.

### macOS with Homebrew

```sh
brew install openjdk@25
export JAVA_HOME="$(brew --prefix openjdk@25)/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
```

If your JDK 25 is already registered with macOS, use `export JAVA_HOME="$(/usr/libexec/java_home -F -v 25)"` instead. These exports apply to the current terminal session.

### Build and launch

Run these commands from the repository root. Check that `./mvnw --version` reports Java 25 before continuing.

```sh
cd chat-app
./mvnw --version
./mvnw test
./mvnw spring-boot:run
```

The first build downloads Maven and its dependencies. On Windows, use `mvnw.cmd` in place of `./mvnw`. Open [Local Chat](http://127.0.0.1:8080) after the server starts. If port 8080 is already in use, see [Choose a startup port](#choose-a-startup-port).

On macOS, you can also select JDK 25 and launch Maven in one command from `chat-app/`.

```sh
../.local/use-jdk.sh 25 -- ./mvnw spring-boot:run
```

The switcher checks your registered and Homebrew JDKs and falls back to a JDK home at `.local/jdks/25/`. For a custom installation, set `JAVA_25_HOME` to its JDK home.

If Maven reports Java 11, or the Spring Boot plugin fails with an `UnsupportedClassVersionError` mentioning `61.0` and `55.0`, recheck `JAVA_HOME` and run `./mvnw --version` again from the same terminal. The wrapper selects the Maven version and uses the Java installation selected by your environment.

### Choose a startup port

The default port is `8080`. If startup reports `Port 8080 was already in use`, choose a free port such as `8081`. Run the following commands from `chat-app/` and open [Local Chat on port 8081](http://127.0.0.1:8081).

If your terminal already uses JDK 25, pass the port through the Maven Wrapper.

```sh
./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8081
```

To select JDK 25 and set the port in the same command, use the JDK switcher.

```sh
../.local/use-jdk.sh 25 -- ./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8081
```

You can also set the port for a single launch with an environment variable.

```sh
CHAT_PORT=8081 ../.local/use-jdk.sh 25 -- ./mvnw spring-boot:run
```

If you supply both, `--server.port` takes precedence over `CHAT_PORT`. With a packaged JAR, pass the option directly as `java -jar target/chat-app-0.1.0-SNAPSHOT.jar --server.port=8081`.

## Try the milestone

1. Open three tabs. Each starts in General with a distinct guest label.
2. Move the third tab to Java. Send a message from either General tab. Both General tabs should receive it once. The Java tab's message pane should stay empty.
3. Switch rooms and back. Each room visit starts with an empty message pane. Submit an over-limit message to see an error visible only to the sender.
4. In one open tab, switch its network offline and then online. The tab rejoins its selected Room. Messages sent during the gap are skipped. Refreshing starts again in General and keeps the tab’s display name.

## Try a display name

1. In the chat header, select **Change name** next to the assigned `Guest N` label. Cancelling leaves the label in place.
2. Choose a name of 1–24 characters. The dialog rejects names containing `Guest` and names already reserved by another Session, regardless of capitalization. You can try again after a rejected submission.
3. After a successful save, the option disappears. Other connected participants see the updated label on messages already on screen, in the Room roster and pending Invitations, and in their Conversation with you.
4. Refresh or reconnect the original tab to keep the name and rename lock. A new tab gets its own guest label. After 24 hours continuously offline, the chosen name becomes available to others. When you return in the original tab, you can claim a new name and resume any Conversation that is still open.

Room messages are live and ephemeral. If a Room send loses its confirmation, the tab retains its text and offers a manual retry in the original room. A Room retry can create a second message if the server already accepted the first send.

## Try a private Conversation

1. Open two tabs in the same Room. In one tab select **Conversation**, find the other guest, and choose **Invite**. In the other tab, open **Conversation** and choose **Accept**.
2. Exchange private messages. Switch Rooms or refresh one of the original tabs. The Conversation remains accessible from that tab and its messages are restored after reconnect.
3. Disconnect one tab, then select **Exit** in the other. The transcript clears and the app deletes the Conversation’s message rows. Reconnect the other tab to see and dismiss its end notice. Send a fresh Invitation to start over with an empty transcript.

The app uses SQLite at `data/conversations.sqlite` relative to its working directory. Set `CHAT_DATABASE` to use a different file. Use one running Local Chat instance per database. Open Conversations and unexpired display-name reservations survive restarts. A Conversation closes automatically after both guests have been disconnected for 24 hours, and unacknowledged end notices expire after seven days.

The integration tests exercise HTTP resources and STOMP frames through Spring's application context, using in-memory WebSocket sessions. The SQLite tests use temporary files to exercise rollback, targeted deletion, restart recovery, and cleanup deadlines.
