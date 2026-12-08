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

### Use a local-network address

To make Chat reachable on your LAN, use your machine's current local IP address, for example:

```sh
../.local/use-jdk.sh 25 -- ./mvnw spring-boot:run \
  '-Dspring-boot.run.arguments=--server.address=192.168.1.13 --server.port=8081'
```

Open `http://192.168.1.13:8081/` from devices on the same network. The browser client supports this plain-HTTP LAN address using secure random bytes for guest and request UUIDs even when the browser does not expose `crypto.randomUUID()`.

## Try the milestone

1. Open three tabs. Each starts in General with a distinct guest label.
2. Move the third tab to Java. Send a message from either General tab. Both General tabs should receive it once. The Java tab's message pane should stay empty.
3. Switch rooms and back. Each room visit starts with an empty message pane. Submit an over-limit message to see an error visible only to the sender.
4. In one open tab, switch its network offline and then online. The tab rejoins its selected Room. Messages sent during the gap are skipped. Refreshing the original tab restores its selected Room, display name, and interface language.

## Try a display name

1. In the chat header, select **Change name** next to the assigned `Guest N` label. Cancelling leaves the label in place.
2. Choose a name of 1–24 characters. The dialog reserves names containing `Guest`, numbered names such as `Гость 7`, and names claimed by another Session, regardless of capitalization. A name such as `Гостья` is eligible. You can try again after a rejected submission.
3. After a successful save, the option disappears. Other connected participants see the updated label on messages already on screen, in the Room roster and pending Invitations, and in their Conversation with you.
4. Refresh or reconnect the original tab to keep the name and rename lock. A new tab gets its own guest label. After 24 hours continuously offline, the chosen name becomes available to others. When you return in the original tab, you can claim a new name and resume any Conversation that is still open.

## Try Russian wording preferences

1. Open **Change name** and expand **Russian wording** below the name field. With a Russian interface, the section is **Как писать о вас**, with the explanation **Для сообщений на русском**. The optional radio choices are **Выиграл**, **Выиграла**, and **Без указания рода**, each with a Russian example. Leaving the section closed keeps neutral wording. The app does not infer the choice from your name.
2. Select a form and save your name. Cancel an edit or try a reserved name first: neither attempt should save the draft form. After naming, **Russian wording** (**Форма сообщений**) remains next to your identity. Use it to change the form at any time without changing your name. You can also use it before choosing a name.
3. Open two tabs and choose different forms. Start a Conversation and finish a game. In Russian, each part of the result follows the person it describes: for example, **Ася победила. Саша сдался.** Neutral choices use **Победа: Ася**, **Поражение: Саша**, or **Сдача: Саша**. English messages keep their existing wording.
4. While a result is visible, change either person's form. Both tabs should update the Russian system text, including when they are in different Rooms. Send a typed message such as **Я выиграл!** and check that its text stays exactly as written.
5. Refresh or reconnect the original tab, switch interface languages, and restart the server with the same database. The saved form should remain. A fresh tab starts neutral; a Session that has been continuously offline for 24 hours also returns to neutral. In the name dialog, switching interface language should retain the draft name and selected form.
6. With a narrow window or browser zoom, expand the choices and check that the examples and save/cancel actions remain reachable by scrolling. Use Tab and the arrow keys to select the radio choices, and check that cancelling returns focus to the control that opened the dialog.

Room messages are live and ephemeral. If a Room send loses its confirmation, the tab retains its text and offers a manual retry in the original room. A Room retry can create a second message if the server already accepted the first send.

## Try a private Conversation

1. Open two tabs in the same Room. In one tab select **Conversation**, find the other guest, and choose **Invite**. In the other tab, open **Conversation** and choose **Accept**.
2. Exchange private messages. Switch Rooms or refresh one of the original tabs. The Conversation remains accessible from that tab and its messages are restored after reconnect.
3. Disconnect one tab, then select **Exit** in the other. The transcript clears and the app deletes the Conversation’s message rows. Reconnect the other tab to see and dismiss its end notice. Send a fresh Invitation to start over with an empty transcript.

The app uses SQLite at `data/conversations.sqlite` relative to its working directory. Set `CHAT_DATABASE` to use a different file. Use one running Local Chat instance per database. Open Conversations and unexpired display-name reservations survive restarts. A Conversation closes automatically after both guests have been disconnected for 24 hours, and unacknowledged end notices expire after seven days.

From `chat-app/`, run `node --test src/test/js/*.test.cjs` to check browser presence, language preference migration, bilingual card labels, counts, assigned names, local times, and subject-specific Russian wording. These tests use Node's built-in test runner.

The integration tests exercise HTTP resources and STOMP frames through Spring's application context, using in-memory WebSocket sessions. The SQLite tests use temporary files to exercise rollback, targeted deletion, restart recovery, and cleanup deadlines.

## Play Fool in two tabs

1. Open Local Chat in two tabs in the same Room. Choose **Conversation** in the first tab and **Invite** the other guest. In the second tab, open **Conversation** and choose **Accept**.
2. With both players online, choose **Play Fool** in either tab. Choose **Accept** in the other tab to deal six cards to each player. The compact opponent area sits above the green table; your area contains your Hand below it. Each area shows its player's name and role. Your card count is numeric; the opponent's count appears as small face-down cards, with a numeric count for screen readers.
   Look for the T on the table. The face-down deck lies horizontally across the top of the enlarged, upright bottom card. Its exposed suit sets the trump. Switch one tab to **Русский** and compare the same card and stock count in both languages.
   The player whose action is due has a pastel lavender background, a stronger outline and a turn label; the other area says **Waiting**. The highlight follows the accepted game state immediately, including while an earlier card is still landing. Screen readers announce each actual turn change once, without repeating it for unrelated updates or moving keyboard focus. Choose **Hide table** to retain compact summaries with names, roles, counts and turn status; **Resign** remains available without showing your cards. On phones, check that the opponent → table → your Hand order remains, with wrapping text and a scrollable game panel. In short landscape or at high browser zoom, check that the open and folded game, game offers, and finished result with **Play again** remain reachable by scrolling.
3. In the attacking tab, select a card. In the defending tab, cover it with a higher card of the same suit, use a trump against a non-trump, or choose **Take**. Played cards form a loose pile with the latest card upright on top. After **Take**, the attacker can add cards matching ranks on the table up to the bout limit or choose **Stop adding**. The defender picks up the whole table and the same attacker leads again. The turn highlight stays with the attacker while adding cards or finishing the pickup. **Take**, **Done** and **Stop adding** appear beside the status in your area; **Resign** stays separate.
   After the server accepts a play, watch the card fly onto the pile over roughly 700 milliseconds. Your card starts at its position in your hand; the opponent's enters from the far edge of the green table. The moving card and its shadow stay clipped to the table's rounded outline, and the card lands upright without a bounce. A rejected play leaves the card in your hand.
   Play the next legal card while an earlier throw is still moving. Both flights should continue immediately and land in play order. When a played card ends the bout, its landing finishes before the pile clears. Dealing, drawing, pickup and clearing have no flight animation.
   As the players draw, the stock count falls. With one card left, only the face-up trump remains. After the final draw, the count reads zero and the pile disappears.
4. Send a **Private message** while playing. Refresh either original tab to resume the same deal. An active game also survives a server restart using the same database. A disconnect cancels a pending game offer.
   Disconnect either tab during an active game. The offline player's area shows **Offline** with a pale platinum background in both that player's retained view and the connected opponent's view. If that player's action is due, the turn outline and text remain; platinum takes precedence over the lavender background. Your game controls are disabled while your connection is lost. Reconnect and check that the current game and online appearance return.
   Refresh, reconnect, return from a background tab, or resize the table during a flight. Interrupted throws should stop and the current cards should appear directly in their resting positions, without replay. Enable the device's reduced-motion preference and check that accepted cards appear directly on the pile too.
5. Play to the end or choose **Resign** to concede. Both turn highlights clear when the Game ends, and the result view appears. In Russian, the neutral default names both players: **Игра окончена. Победа: Гость 1. Сдача: Гость 2.** after resignation, or **Игра окончена. Победа: Гость 1. Поражение: Гость 2.** after a normal loss. A selected Russian wording form changes only that person’s clause. Check that both tabs identify the same winner and loser, using their current names. Draw and English result wording stay unchanged. Choose **Play again** and accept in the other tab for a fresh deal. **Exit** ends the Conversation and deletes its transcript and game.

## Try English and Russian together

1. Open two tabs in the same Room. Both start in English. In the first tab, open **Change name**, type a partial name, and choose **Русский** in the dialog. Check that the dialog stays open and keeps the text. Cancel and compare the same participant’s assigned name in both tabs, for example **Гость 1** and **Guest 1**.
2. Send a Room message, then submit a draft longer than 2,000 characters. Use the header selector to switch languages. Check that the error and the earlier message’s timestamp update while the message and draft keep their original text.
3. Start a Conversation and a game using the walkthrough above. Choose **Русский** in one tab and **English** in the other. Compare the same played card on both tables. For example, the queen of hearts appears as **Д♥** with the accessible name **дама червей** in Russian and **Q♥** with **Queen of hearts** in English.
4. Switch languages during a turn. Check the same hand and turn, including **Беру** for taking a card, **Бито** after a successful defense, and **Больше не подкидывать** to finish adding cards to a pickup. Refresh the Russian tab and reopen the Conversation to see the same deal. Open Local Chat in a fresh tab and check that it starts in English.
5. Try sending a private draft containing 2,001 copies of 🙂. Switch languages while the length error is visible, then remove one 🙂. The error should clear immediately. Send the corrected draft and check that it arrives in the other tab.


## Administration

Open `/admin` on the same origin and port as chat, for example [local administration](http://127.0.0.1:8080/admin). Sign in with the fixed username `admin`. Administration follows the server's configured network reachability; it does not change the default `127.0.0.1` bind address or publish the app. Administrator authentication is separate from a Participant's guest Session, name, Conversation, and Game.

### Set the first password

Create a private UTF-8 file outside the repository and any served directory, using a trusted editor. Put the password on one line, with an optional final newline. Restrict the file to the server operator, for example with `chmod 600 /absolute/private/admin-password`, and restrict access to its parent directory. The file accepts 1–1,024 characters and at most 4,096 bytes. Keep the password out of command arguments, shell history, source, chat, and logs.

From `chat-app/`, start the server with the file path:

```sh
CHAT_ADMIN_INITIAL_PASSWORD_FILE=/absolute/private/admin-password \
  ../.local/use-jdk.sh 25 -- ./mvnw spring-boot:run
```

The equivalent Spring setting is `chat.admin.initial-password-file`. On a database without Administrator credentials, startup reads the file and stores a salted PBKDF2-HMAC-SHA256 hash in SQLite. It stores no plaintext password. Subsequent starts preserve the existing hash and do not read or apply the initial password file. You can remove the startup setting and securely remove the bootstrap file after successful setup. Changing this setting alone never changes an existing password.

With a fresh database and no initial password file, chat runs normally, administration stays disabled, and startup emits an `Administration disabled` notice. An unreadable or invalid configured file also leaves administration disabled and emits a notice. Correct the configuration and restart to initialize credentials.

### Sign in and view the overview

The interface supports English and Russian, with a language preference separate from guest chat. The read-only overview shows server status and uptime, currently online Participants, all open Conversations including those with offline members, and unfinished Games. The unfinished count excludes finished Games and pending Game offers. **Refresh** fetches a new snapshot and updates the displayed refresh time; the page does not poll continuously.

**Activity totals** separately shows Games played, Conversation Invitations sent, and Conversation Invitations accepted. A Game counts once when its offer is accepted and a new deal starts, including each accepted rematch; it remains in the total when finished or when its Conversation closes. Invitation sends count only successful new Invitations, and acceptances count only successful Conversation creation. Rejected actions and replayed requests do not add to these totals.

The totals persist in SQLite through restarts and Conversation cleanup. **Counting since** identifies when tracking began for that database. Counters start at zero when this feature first initializes: earlier activity cannot be reconstructed because historical Invitations, rematches, and closed Conversations were not retained. Only events after tracking began contribute to the totals. The counters store aggregate numbers and their start time, without retaining Participant identities or message content.

Administrator logins use browser session cookies and expire after 30 minutes without an admin request. Restarting the server requires a new login. Multiple browsers or devices may sign in concurrently, each with its own expiry. **Sign out** immediately invalidates only that login. Tabs sharing a browser cookie share its login. There is no remember-me option or separate API token.

### Troubleshoot a saved-password popup or unavailable totals

If **Server overview** and **Sign out** are visible, Administrator authentication has succeeded. A floating Safari menu offering saved passwords is the browser's password chooser; press Escape to dismiss it. On submission the page moves focus away from credentials before clearing them, and keeps hidden login controls disabled and inert. Normal saved-password autocomplete remains available when signing in.

If activity totals show an em dash and a message asking for the latest application, the running backend may predate the updated browser assets. Restart the server with the latest application using the same port and database, then reload `/admin` and sign in again. Keep the stored password; a password reset is unnecessary. Missing or invalid counters display an em dash, while a genuine zero displays **0**.

### Recover or replace the password

Stop the server before recovery. The reset command takes the same exclusive database lock as the server and refuses to run against a database already in use. Create a new private password file as described above, then run this command from `chat-app/`, substituting the actual database and file paths:

```sh
../.local/use-jdk.sh 25 -- ./mvnw spring-boot:run \
  -Dstart-class=dev.localchat.AdminPasswordReset \
  '-Dspring-boot.run.arguments=/absolute/database.sqlite /absolute/private/admin-password'
```

Use the database selected by `CHAT_DATABASE` or `chat.conversations.database`; the default is `data/conversations.sqlite` relative to `chat-app/`. For the command above, use absolute paths without spaces. The recovery entry point receives the database as its first positional argument and a private password-file path as its second. When launched directly with a private interactive console, omitting the second argument prompts twice without echo; Maven typically has no such console, so use the file form above.

A successful reset atomically replaces the stored hash and its credential generation. It invalidates every previous Administrator login; restarting normally also starts with no active logins. Start the server using the regular run command, then sign in with the new password. The reset does not change guest data. Protect or securely remove the recovery file after use.

### Browser-session API

All endpoints are under `/api/admin`. Requests use the same origin and browser cookie as the administration page. Responses containing admin state use `Cache-Control: no-store`.

| Request | Behavior |
| --- | --- |
| `GET /api/admin/session` | Public login bootstrap; returns `authenticated`, `enabled`, and `csrfToken`, and creates a browser session cookie when needed. |
| `POST /api/admin/login` | Accepts JSON `username` and `password`; returns the session state and rotates cookie and CSRF token on success. |
| `GET /api/admin/overview` | Requires authentication; returns the current read-only snapshot. |
| `POST /api/admin/logout` | Requires authentication; invalidates this login and returns a fresh anonymous session state. |

The overview includes `totalGames`, `totalInvitationsSent`, and `totalInvitationsAccepted` as cumulative counts, plus `totalsSince` as their ISO 8601 tracking-start timestamp. These totals are independent of the current `openConversations` and `unfinishedGames` counts. Reading or refreshing the overview does not increment them.

Both POST requests require the current `csrfToken` in the `X-Admin-CSRF` header. Fetch the session state before logging in, retain the returned cookie, and use the rotated token after login. Cross-origin API requests are rejected. Unauthenticated overview requests return `401`; missing or incorrect CSRF tokens return `403`. Invalid credentials return `401`, disabled login returns `503`, and repeated login attempts are limited to ten per source address per five minutes (`429` with `Retry-After`). Cookies are HttpOnly and SameSite Strict, with Secure added for HTTPS requests.

### Try administration without changing guest chat

1. Start with a fresh temporary database and no bootstrap setting. Verify the startup notice, disabled administration in English and Russian, and working public chat.
2. Stop the server, configure a private initial password file, and restart with the same database. Visit `/admin`, try an incorrect password, then sign in successfully. Check that the password field clears after submission.
3. Keep two guest chat tabs connected. In another browser or private browsing context, sign in to administration too. Check the online Participant count and verify that admin login does not rename guests or change their Room, Conversation, or Game.
4. Start a Conversation and an unfinished Game. Choose **Refresh** and check their counts. Disconnect both guest tabs and refresh: the open Conversation and unfinished Game remain counted while the Participants go offline. Reconnect and finish the Game; refresh again and verify that it is excluded. End the Conversation and verify its count falls.
5. Switch administration between English and Russian, then use a narrow window or high browser zoom. Check labels, counts, refresh time, keyboard access, and the unchanged guest interface language. Leave the page idle and verify it makes no continuous overview requests.
6. Sign out in one browser and verify that the other browser stays signed in. After 30 minutes without admin activity, choose **Refresh** and verify that login is required again. Restart the server and verify that both old logins need to sign in again, with the existing password still accepted.
7. Stop the server and run the reset procedure. Restart normally; check that the old password fails, the new password works, and old browser logins cannot read the overview. Verify guest chat and persisted Conversations still work.

### Check activity totals

Use a fresh temporary database for exact values below, with administration configured as above. On an existing database, check the corresponding increases from its starting totals instead.

1. Sign in to administration and open two guest tabs. Send one Conversation Invitation from the first guest to the second. Refresh administration: Invitations sent is **1**, Invitations accepted is **0**, and Games played is **0**.
2. Accept the Invitation in the second tab. Refresh: Invitations accepted becomes **1**, while Invitations sent stays **1**.
3. Offer and accept a Game. Refresh: Games played becomes **1** and Unfinished Games becomes **1**. Finish or resign that Game: Games played stays **1**, while Unfinished Games becomes **0**.
4. Offer and accept a rematch. Refresh: Games played becomes **2** and Unfinished Games becomes **1**. The Conversation Invitation totals stay **1** each.
5. End the Conversation. Refresh: current Conversation and unfinished Game counts drop, while Games played remains **2** and both Invitation totals remain **1**. Restart with the same database and verify those totals and the Counting since date are unchanged.
6. Switch to Russian and check all three totals and the localized counting-start date. Refresh repeatedly and verify no totals change without new guest activity.
