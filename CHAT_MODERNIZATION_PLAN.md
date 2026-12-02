# Java Chat Modernization Plan

**Status** — Implemented. Live browser verification pending.

Modernize the chat example in `.local/RMI/chat` as a browser-based application with a Java backend. The first milestone runs on the developer's machine. Two browser tabs in the same room exchange messages, while a third tab in a different room receives neither message.

## Agreed architecture

Use Java 25 LTS, Spring Boot, the Maven Wrapper, and STOMP over WebSockets. Run one Spring Boot process with its in-memory message broker. Bind it to localhost and serve the browser client from the same origin as the HTTP API and WebSocket endpoint.

Use a new top-level `chat-app/` module. Take the room, message, and subscription behavior from the original example as the reference for the new implementation.

Use the full-height [Reading column layout](chat-app/prototypes/full-height-chat-prototype.html) for Room and Conversation. Keep navigation at the top, center the transcript and composer, and let the transcript scroll within the available height.

## Agreed milestone scope

The first-milestone guest-label rules below were superseded by the [display-name and Session decision](docs/adr/0002-display-name-sessions-and-conversation-identity.md).

- Seed two fixed rooms. Each tab views one room at a time. Room creation, participant lists, and join and leave notices are deferred.
- Assign each tab a distinct guest label. A tab keeps its label through a reconnect while the server is still running. The server assigns labels again after a restart.
- A newly opened or refreshed tab starts with a fresh guest label and joins the first room in the server's room list. An open tab restores its selected room on reconnect, including after a server restart.
- Track the participant's joined room on the server. Reject sends to any other room, including a room the participant just left.
- Deliver live messages to connected tabs. Clear the message pane on every room switch, including a return to a previously viewed room. Messages sent during a disconnect are skipped. Durable history and replay are deferred.
- Accept plain text with surrounding whitespace trimmed and a limit of 2,000 characters. Return validation errors privately to the sender.
- If a disconnect interrupts a send before delivery is confirmed, mark that send as unconfirmed and preserve its text. Only retry at the participant's request. The original send may already have reached other tabs.

## API and message flow

| Existing behavior | Proposed interface |
| --- | --- |
| List rooms with `TopicServer.getTopicInfos()` | `GET /api/rooms` returns room IDs and names. |
| Join or switch rooms with `TopicServer.subscribe()` | Clients connect to `/ws` and send a join request to `/app/rooms/{roomId}/join`. The server confirms the new room and allows subscriptions only to that room. |
| Publish with `Topic.publishMessage()` | Clients send JSON with `text` and a request ID to `/app/rooms/{roomId}/messages`. The server uses the request ID to correlate confirmation or validation errors on the sender's private destination. |
| Receive a `MessageListener` callback | Clients subscribe to `/topic/rooms/{roomId}` after joining. The server broadcasts accepted messages with `id`, `roomId`, `sender`, `text`, and `sentAt`. |

Use application-level signals for subscription readiness and send confirmation because the simple broker lacks STOMP receipts. Confirm a send when the server accepts it for broadcast. Individual recipients can disconnect before receiving it.

## Implementation checklist

1. [x] **Scaffold the module.** Include the Maven Wrapper, Java 25 build, and local launch instructions in `chat-app/`.
2. [x] **Implement rooms and live delivery.** Seed the two rooms in a stable order. Add the room list and STOMP endpoints. Enforce one active room for sends and subscriptions, including after a switch. Validate room IDs and text before broadcasting. Generate message IDs, timestamps, and guest labels on the server. Restore a participant's label after a reconnect to the same server process.
3. [x] **Build the browser client.** Join the first room on page load. On a switch, unsubscribe from the old room, clear its messages, and wait for the new room to be joined and subscribed before enabling Send. Render messages as text. Rejoin the selected room after reconnecting. Preserve and flag unconfirmed sends for manual retry.
4. [x] **Verify the build and messaging.** The Maven Wrapper packaged the app and ran four passing integration tests. A client DOM smoke test with a simulated connection covered rapid room switches and manual retry.
5. [ ] **Verify a live browser session.** Launch with `./mvnw spring-boot:run` and run the browser flows below. The execution sandbox denied Tomcat's loopback bind.

## Acceptance checks

- Two tabs in the same room each receive one copy of a message sent from either tab. A third tab in another room receives zero copies.
- After changing rooms, the message pane is empty and the tab receives subsequent messages from its new room only. Switching back also starts with an empty pane.
- A padded message is displayed trimmed. A message of 2,000 characters after trimming is accepted. Blank text, 2,001 characters after trimming, and sends to unknown room IDs produce a sender-visible error and zero broadcasts.
- After a tab switches rooms, a stale send to its previous room produces a sender-visible error and zero broadcasts.
- A direct subscription to a room the participant hasn't joined is rejected. An old subscription stops delivering messages after a successful switch even if the client omits the unsubscribe.
- Separately opened tabs receive distinct guest labels. A full refresh creates a fresh label and returns to the first room. A tab that reconnects without refreshing keeps its label on the same server process.
- A tab that reconnects misses messages sent during the disconnect and receives new messages sent after it rejoins.
- When the connection drops before send confirmation, the tab shows the preserved text as unconfirmed and sends nothing automatically on reconnect.
- After the server restarts and a tab reconnects, the tab can send and receive new messages in the selected room. A freshly opened tab starts with an empty message list.

## References

- [Spring Boot WebSocket support](https://docs.spring.io/spring-boot/reference/messaging/websockets.html)
- [Spring Framework STOMP simple broker](https://docs.spring.io/spring-framework/reference/web/websocket/stomp/handle-simple-broker.html)
- [Spring Framework broker capabilities](https://docs.spring.io/spring-framework/reference/web/websocket/stomp/handle-broker-relay.html)
