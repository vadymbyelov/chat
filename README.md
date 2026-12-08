# Local Chat

Local Chat is a browser-based chat app for experimenting with real-time messaging on your own machine. It uses Java 25, Spring Boot, STOMP over WebSocket, and SQLite.

## What you can try

- **Rooms.** Open two tabs in General or Java to exchange live messages. Room messages are ephemeral.
- **Private Conversations.** Invite another participant from the same Room. An open Conversation and its transcript survive reconnects and server restarts. Either participant can end it and delete its stored messages.
- **Two-player Fool.** Choose **Play Fool** in an open Conversation and accept the game offer in the other tab. Each player sees their own hand and can keep chatting throughout the deal. [Two-tab walkthrough](chat-app/README.md#play-fool-in-two-tabs)
- **Display names.** Choose a name once per session. The new name appears on existing messages, pending Invitations, and the Conversation title. A name becomes available again after its participant has been offline for 24 hours.

## Run locally

Install JDK 25, point `JAVA_HOME` at it, and start the app with the Maven Wrapper.

```sh
cd chat-app
./mvnw spring-boot:run
```

Open [Local Chat](http://127.0.0.1:8080/) in two browser tabs. Send a Room message, accept a private Invitation, then use **Change name** to see the new label in the other tab. Run `./mvnw test` from `chat-app/` to run the test suite.

## Project docs

- [Setup, configuration, and walkthroughs](chat-app/README.md)
- [Interactive HTML prototypes](chat-app/prototypes/)
- [Architecture decisions](docs/adr/) and [project glossary](GLOSSARY.md)
