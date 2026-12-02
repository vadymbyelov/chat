package dev.localchat;

import java.net.InetSocketAddress;
import java.net.URI;
import java.security.Principal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
   properties = "chat.conversations.database=:memory:")
class ChatIntegrationTest
{
   private static final JsonMapper JSON = JsonMapper.builder().build();

   @Autowired
   WebApplicationContext context;

   @Autowired
   @Qualifier("subProtocolWebSocketHandler")
   WebSocketHandler webSockets;

   @Autowired
   ChatSessions sessions;

   @Autowired
   ConversationStore store;

   /** Checks the ordered Room API, browser assets, and WebSocket route. */
   @Test
   void servesOrderedRoomsAndBrowserAssets() throws Exception
   {
      var mvc = MockMvcBuilders.webAppContextSetup(context).build();
      mvc.perform(get("/api/rooms"))
         .andExpect(status().isOk())
         .andExpect(jsonPath("$[0].id").value("general"))
         .andExpect(jsonPath("$[1].id").value("java"))
         .andExpect(jsonPath("$.length()").value(2));
      String html = mvc.perform(get("/index.html")).andExpect(status().isOk())
         .andReturn().getResponse().getContentAsString();
      mvc.perform(get("/")).andExpect(status().isOk());
      mvc.perform(get("/chat.js")).andExpect(status().isOk());
      mvc.perform(get("/conversation.js")).andExpect(status().isOk());
      mvc.perform(get("/chat.css")).andExpect(status().isOk());
      var script = Pattern.compile("src=\"(/webjars/stomp__stompjs/[^\"]+)\"").matcher(html);
      assertThat(script.find()).as("STOMP script URL in index.html").isTrue();
      mvc.perform(get(script.group(1))).andExpect(status().isOk());
      mvc.perform(get("/ws")).andExpect(handler().handlerType(WebSocketHttpRequestHandler.class))
         .andExpect(status().isBadRequest());
   }

   /** Checks that Room sends reach each eligible subscriber once and switches revoke old subscriptions. */
   @Test
   void broadcastsOnceAndRevokesStaleSubscriptionsOnSwitch() throws Exception
   {
      try (Client alice = open(); Client bob = open(); Client carol = open())
      {
         alice.join("general");
         bob.join("general");
         carol.join("java");
         assertThat(List.of(alice.label, bob.label, carol.label)).doesNotHaveDuplicates();

         alice.send("general", "first", "  Hello, world!  ");
         JsonNode first = alice.roomMessage("general");
         assertThat(first.path("roomId").asString()).isEqualTo("general");
         assertThat(first.path("sender").asString()).isEqualTo(alice.label);
         assertThat(first.path("text").asString()).isEqualTo("Hello, world!");
         assertThat(first.path("id").asString()).isNotBlank();
         assertThat(first.path("sentAt").asString()).endsWith("Z");
         assertThat(bob.roomMessage("general")).isEqualTo(first);
         alice.notice("accepted", "first");
         alice.expectSilence();
         bob.expectSilence();
         carol.expectSilence();

         // Deliberately omit Bob's UNSUBSCRIBE so the server must revoke it.
         bob.join("java");
         bob.send("general", "stale", "Should never appear");
         bob.notice("error", "stale");
         bob.subscribe("general");
         bob.notice("error", null);

         alice.send("general", "second", "Still here");
         assertThat(alice.roomMessage("general").path("text").asString()).isEqualTo("Still here");
         alice.notice("accepted", "second");
         bob.expectSilence();
         carol.expectSilence();

         bob.send("java", "third", "Hi Java");
         assertThat(bob.roomMessage("java").path("text").asString()).isEqualTo("Hi Java");
         assertThat(carol.roomMessage("java").path("text").asString()).isEqualTo("Hi Java");
         bob.notice("accepted", "third");
         alice.expectSilence();

         bob.unsubscribe();
         bob.join("general");
         alice.send("general", "fourth", "Back again");
         alice.roomMessage("general");
         alice.notice("accepted", "fourth");
         assertThat(bob.roomMessage("general").path("text").asString()).isEqualTo("Back again");
      }
   }

   /** Checks message length after trimming and verifies that only the sender sees validation errors. */
   @Test
   void validatesTheTrimmedTextAndKeepsErrorsPrivate() throws Exception
   {
      try (Client alice = open(); Client bob = open())
      {
         alice.join("general");
         bob.join("general");

         alice.heartbeat();
         alice.send("general", "blank", " \t\n\u00a0");
         alice.notice("error", "blank");
         alice.send("general", "over-limit", "é".repeat(2001));
         alice.notice("error", "over-limit");
         alice.send("unknown", "unknown", "This room does not exist");
         alice.notice("error", "unknown");
         alice.sendPayload("general", "");
         alice.notice("error", null);
         alice.sendPayload("general", "{\"text\":123,\"requestId\":\"number\"}");
         alice.notice("error", "number");
         alice.sendPayload("general", "{\"text\":\"hello\",\"requestId\":123}");
         alice.notice("error", null);
         alice.expectSilence();
         bob.expectSilence();

         String boundary = "🙂".repeat(2000);
         alice.send("general", "at-limit", "\u00a0" + boundary + "\uFEFF");
         assertThat(alice.roomMessage("general").path("text").asString()).isEqualTo(boundary);
         assertThat(bob.roomMessage("general").path("text").asString()).isEqualTo(boundary);
         alice.notice("accepted", "at-limit");
      }
   }

   /**
    * Checks that an original tab keeps its identity and receives only new Room messages after
    * reconnecting.
    */
   @Test
   void reconnectKeepsIdentityAndResumesWithoutReplay() throws Exception
   {
      UUID tab = UUID.randomUUID();
      try (Client alice = open())
      {
         alice.join("java");
         String before;
         try (Client bob = new Client(tab))
         {
            bob.join("java");
            before = bob.label;
         }
         alice.send("java", "offline", "Sent during disconnect");
         alice.roomMessage("java");
         alice.notice("accepted", "offline");

         try (Client bob = new Client(tab); Client refreshed = open())
         {
            bob.join("java");
            refreshed.join("general");
            assertThat(bob.label).isEqualTo(before);
            assertThat(refreshed.label).isNotEqualTo(before);
            bob.expectSilence();
            refreshed.expectSilence();

            alice.send("java", "online", "Welcome back");
            alice.roomMessage("java");
            alice.notice("accepted", "online");
            assertThat(bob.roomMessage("java").path("text").asString()).isEqualTo("Welcome back");
            refreshed.expectSilence();
         }
      }
   }

   /** Checks name validation, case-insensitive claims, and the rename lock across reconnects. */
   @Test
   void displayNameClaimsFollowParticipantsAcrossReconnects() throws Exception
   {
      UUID aliceTab = UUID.randomUUID();
      String participantId;
      try (Client alice = new Client(aliceTab); Client bob = open())
      {
         alice.join("general");
         bob.join("general");
         alice.send("general", "before-rename", "Sent under the assigned name");
         JsonNode original = alice.roomMessage("general");
         assertThat(bob.roomMessage("general")).isEqualTo(original);
         alice.notice("accepted", "before-rename");
         participantId = original.path("participantId").asString();
         assertThat(participantId).isNotBlank().isNotEqualTo(aliceTab.toString());

         alice.changeName("reserved", "SupergUeSt!");
         assertThat(alice.sessionEvent("session-name-error", "reserved").path("message").asString())
            .containsIgnoringCase("guest");
         alice.changeName("invisible", "\u200B");
         assertThat(alice.sessionEvent("session-name-error", "invisible").path("message").asString())
            .contains("visible text");
         alice.changeName("direction-override", "Élodie\u202E!");
         alice.sessionEvent("session-name-error", "direction-override");
         alice.changeName("valid", "  Élodie!  ");
         JsonNode changed = alice.sessionEvent("session-name-changed", "valid");
         assertThat(changed.path("label").asString()).isEqualTo("Élodie!");
         assertThat(changed.path("canChangeName").asBoolean()).isFalse();
         JsonNode updated = bob.sessionEvent("participant-label", null);
         assertThat(updated.path("participantId").asString()).isEqualTo(participantId);
         assertThat(updated.path("label").asString()).isEqualTo("Élodie!");

         bob.changeName("in-use", "éLODIE!");
         bob.sessionEvent("session-name-error", "in-use");
         bob.changeName("try-again", "Søren");
         assertThat(bob.sessionEvent("session-name-changed", "try-again").path("label").asString())
            .isEqualTo("Søren");
      }

      try (Client alice = new Client(aliceTab); Client fresh = open())
      {
         JsonNode current = alice.join("general");
         assertThat(current.path("participantId").asString()).isEqualTo(participantId);
         assertThat(current.path("label").asString()).isEqualTo("Élodie!");
         assertThat(current.path("canChangeName").asBoolean()).isFalse();
         JsonNode newSession = fresh.join("general");
         assertThat(newSession.path("participantId").asString()).isNotEqualTo(participantId);
         assertThat(newSession.path("label").asString()).startsWith("Guest ");
         assertThat(newSession.path("canChangeName").asBoolean()).isTrue();
         alice.changeName("locked", "Another name");
         alice.sessionEvent("session-name-error", "locked");
      }
   }

   /** Checks that reconnect can refresh existing Room labels using valid Room-scoped proofs. */
   @Test
   void refreshesTheLabelsOfRetainedRoomMessagesAfterReconnect() throws Exception
   {
      UUID bobTab = UUID.randomUUID();
      try (Client alice = open())
      {
         alice.join("general");
         String author;
         String proof;
         try (Client bob = new Client(bobTab))
         {
            bob.join("general");
            alice.send("general", "before-disconnect", "Keep this in the Room transcript");
            JsonNode original = bob.roomMessage("general");
            author = original.path("participantId").asString();
            proof = original.path("roomLabelProof").asString();
            assertThat(proof).hasSize(RoomLabelProofs.PROOF_LENGTH);
            alice.roomMessage("general");
            alice.notice("accepted", "before-disconnect");
         }

         alice.changeName("missed-rename", "Priya");
         alice.sessionEvent("session-name-changed", "missed-rename");
         try (Client bob = new Client(bobTab))
         {
            bob.join("java");
            bob.refreshRoomLabels("java", List.of(proof));
            bob.expectSilence();
            bob.join("general");
            bob.refreshRoomLabels("general", List.of(author));
            bob.expectSilence();
            bob.refreshRoomLabels("general", List.of(proof));
            JsonNode update = bob.sessionEvent("participant-label", null);
            assertThat(update.path("participantId").asString()).isEqualTo(author);
            assertThat(update.path("label").asString()).isEqualTo("Priya");
         }
      }
   }

   /** Checks private delivery, transcript replay, and end notices across Room switches and reconnects. */
   @Test
   void conversationStaysPrivateAcrossRoomSwitchAndDeliversOfflineEndNotice() throws Exception
   {
      UUID aliceKey = UUID.randomUUID();
      UUID bobKey = UUID.randomUUID();
      String id;
      try (Client alice = new Client(UUID.randomUUID(), aliceKey);
           Client outsider = new Client(UUID.randomUUID(), UUID.randomUUID()))
      {
         alice.join("general");
         outsider.join("general");
         try (Client bob = new Client(UUID.randomUUID(), bobKey))
         {
            bob.join("general");
            id = startConversation(alice, bob, outsider);
            alice.join("java");
            outsider.command("send", id, Map.of("requestId", "intrusion", "text", "from outsider"));
            outsider.event("conversation-error", id);
            outsider.command("exit", id, Map.of());
            outsider.event("conversation-unavailable", id);
            alice.command("send", id, Map.of("requestId", "private-1", "text", " private hello "));
            JsonNode delivery = bob.event("conversation-message", id);
            assertThat(delivery.path("incomingMessage").asBoolean()).isTrue();
            JsonNode delivered = delivery.path("data");
            assertThat(delivered.path("text").asString()).isEqualTo("private hello");
            JsonNode echo = alice.event("conversation-message", id);
            assertThat(echo.path("incomingMessage").isMissingNode()).isTrue();
            assertThat(echo.path("data")).isEqualTo(delivered);
            alice.event("conversation-sent", id);

            alice.command("send", id, Map.of("requestId", "private-1", "text", "retry"));
            JsonNode retry = bob.event("conversation-message", id);
            assertThat(retry.path("incomingMessage").isMissingNode()).isTrue();
            assertThat(retry.path("data")).isEqualTo(delivered);
            alice.event("conversation-sent", id);
            outsider.expectSilence();
            assertThat(outsider.conversationInbox).noneMatch(event ->
               event.path("id").asString().equals(id));
         }
         try (Client bob = new Client(UUID.randomUUID(), bobKey))
         {
            bob.join("general");
            bob.command("sync", id, Map.of());
            assertThat(bob.event("conversation-open", id).path("data").asString()).isEqualTo(alice.label);
            JsonNode replay = bob.event("conversation-message", id);
            assertThat(replay.path("incomingMessage").isMissingNode()).isTrue();
            assertThat(replay.path("data").path("text").asString()).isEqualTo("private hello");
            bob.event("conversation-synced", id);
         }
         alice.command("exit", id, Map.of());
         assertThat(alice.event("conversation-ended", id).path("data").path("acknowledge").asBoolean()).isFalse();
         alice.command("exit", id, Map.of());
         alice.event("conversation-ended", id);
         alice.command("send", id, Map.of("requestId", "late", "text", "late message"));
         alice.event("conversation-error", id);

         try (Client bob = new Client(UUID.randomUUID(), bobKey))
         {
            bob.join("java");
            bob.command("sync", id, Map.of());
            assertThat(bob.event("conversation-ended", id).path("data").path("acknowledge").asBoolean()).isTrue();
            bob.event("conversation-synced", null);
            bob.expectSilence();
            bob.command("dismiss", id, Map.of());
            bob.event("conversation-dismissed", id);
            bob.command("sync", id, Map.of());
            bob.event("conversation-unavailable", id);
            bob.event("conversation-synced", null);
            String next = startConversation(alice, bob, null);
            assertThat(next).isNotEqualTo(id);
            bob.command("sync", next, Map.of());
            bob.event("conversation-open", next);
            bob.event("conversation-synced", next);
            bob.expectSilence();
            bob.command("exit", next, Map.of());
            bob.event("conversation-ended", next);
            assertThat(alice.event("conversation-ended", next).path("data").path("acknowledge").asBoolean()).isTrue();
         }
      }
   }

   /** Checks that Room switches cancel Invitations and replacement sockets revoke old access. */
   @Test
   void cancelsPendingInvitationsAndRevokesAReplacedSocket() throws Exception
   {
      UUID bobKey = UUID.randomUUID();
      try (Client alice = new Client(UUID.randomUUID(), UUID.randomUUID());
           Client oldBob = new Client(UUID.randomUUID(), bobKey))
      {
         alice.join("general");
         oldBob.join("general");
         alice.command("invite", alice.rosterTarget(oldBob.label), Map.of());
         JsonNode invitation = oldBob.event("conversation-invitation", null);
         String pending = invitation.path("id").asString();
         assertThat(invitation.path("data").path("roomId").asString()).isEqualTo("general");
         assertThat(alice.event("conversation-invited", pending).path("data").path("roomId").asString())
            .isEqualTo("general");
         oldBob.join("java");
         oldBob.event("conversation-invitation-removed", pending);
         alice.event("conversation-invitation-removed", pending);
         oldBob.command("accept", pending, Map.of());
         oldBob.event("conversation-error", pending);

         oldBob.join("general");
         String id = startConversation(alice, oldBob, null);
         try (Client currentBob = new Client(UUID.randomUUID(), bobKey))
         {
            oldBob.event("conversation-replaced", null);
            currentBob.join("general");
            oldBob.repeatConnect();
            oldBob.command("exit", id, Map.of());
            currentBob.command("sync", id, Map.of());
            currentBob.event("conversation-open", id);
            currentBob.event("conversation-synced", id);
            currentBob.command("send", id, Map.of("requestId", "owner", "text", "still open"));
            currentBob.event("conversation-sent", id);
            assertThat(alice.event("conversation-message", id).path("data").path("text").asString())
               .isEqualTo("still open");
         }
      }
   }

   /** Checks that renames update Invitations and private transcripts even when peers join different Rooms. */
   @Test
   void displayNamesFollowInvitationsAndConversationMessagesAcrossRooms() throws Exception
   {
      try (Client alice = new Client(UUID.randomUUID(), UUID.randomUUID());
           Client bob = new Client(UUID.randomUUID(), UUID.randomUUID()))
      {
         String aliceId = alice.join("general").path("participantId").asString();
         String bobId = bob.join("general").path("participantId").asString();
         alice.command("invite", alice.rosterTarget(bob.label), Map.of());
         JsonNode invite = bob.event("conversation-invitation", null);
         String invitationId = invite.path("id").asString();
         assertThat(invite.path("data").path("id").asString()).isEqualTo(aliceId);
         alice.event("conversation-invited", invitationId);

         alice.changeName("invited", "Maya");
         alice.sessionEvent("session-name-changed", "invited");
         JsonNode renamedInviter = bob.sessionEvent("participant-label", null);
         assertThat(renamedInviter.path("participantId").asString()).isEqualTo(aliceId);
         assertThat(renamedInviter.path("label").asString()).isEqualTo("Maya");

         bob.command("accept", invitationId, Map.of());
         JsonNode open = bob.event("conversation-open", null);
         String conversationId = open.path("id").asString();
         assertThat(open.path("data").asString()).isEqualTo("Maya");
         assertThat(open.path("participantId").asString()).isEqualTo(aliceId);
         alice.event("conversation-open", conversationId);
         bob.join("java");
         bob.command("send", conversationId, Map.of("requestId", "original", "text", "Before my rename"));
         JsonNode original = alice.event("conversation-message", conversationId).path("data");
         assertThat(original.path("participantId").asString()).isEqualTo(bobId);
         bob.event("conversation-message", conversationId);
         bob.event("conversation-sent", conversationId);

         bob.changeName("separate-room", "Jordan");
         bob.sessionEvent("session-name-changed", "separate-room");
         JsonNode renamedPeer = alice.sessionEvent("participant-label", null);
         assertThat(renamedPeer.path("participantId").asString()).isEqualTo(bobId);
         assertThat(renamedPeer.path("label").asString()).isEqualTo("Jordan");
         alice.command("sync", conversationId, Map.of());
         assertThat(alice.event("conversation-open", conversationId).path("data").asString()).isEqualTo("Jordan");
         JsonNode replay = alice.event("conversation-message", conversationId).path("data");
         assertThat(replay.path("sender").asString()).isEqualTo("Jordan");
         assertThat(replay.path("text").asString()).isEqualTo("Before my rename");
         alice.event("conversation-synced", conversationId);
      }
   }

   /** Checks that an expired name reverts to the Guest label while the private Conversation stays open. */
   @Test
   void anExpiredNameFallsBackWithoutClosingTheConversation() throws Exception
   {
      UUID aliceTab = UUID.randomUUID();
      UUID aliceKey = UUID.randomUUID();
      try (Client bob = new Client(UUID.randomUUID(), UUID.randomUUID()))
      {
         String conversationId;
         String participantId;
         String assignedName;
         bob.join("general");
         try (Client alice = new Client(aliceTab, aliceKey))
         {
            participantId = alice.join("general").path("participantId").asString();
            assignedName = alice.label;
            conversationId = startConversation(alice, bob, null);
            alice.changeName("expire-this", "Rowan");
            alice.sessionEvent("session-name-changed", "expire-this");
            bob.sessionEvent("participant-label", null);
            alice.command("send", conversationId, Map.of("requestId", "saved", "text", "Keep this message"));
            alice.event("conversation-message", conversationId);
            alice.event("conversation-sent", conversationId);
            assertThat(bob.event("conversation-message", conversationId).path("data").path("sender").asString())
               .isEqualTo("Rowan");
            bob.conversationInbox.clear();
         }
         bob.matchingEvent(event -> "conversation-roster".equals(event.path("type").asString())
            && event.path("data").isEmpty());
         assertThat(store.transaction(() -> store.execute("""
            UPDATE session_names SET offline_since = 0 WHERE participant_id = ? AND offline_since IS NOT NULL
            """, participantId))).isEqualTo(1);
         sessions.cleanUpNames();
         JsonNode fallback = bob.sessionEvent("participant-label", null);
         assertThat(fallback.path("participantId").asString()).isEqualTo(participantId);
         assertThat(fallback.path("label").asString()).isEqualTo(assignedName);

         try (Client alice = new Client(aliceTab, aliceKey))
         {
            JsonNode refreshed = alice.join("general");
            assertThat(refreshed.path("participantId").asString()).isEqualTo(participantId);
            assertThat(refreshed.path("canChangeName").asBoolean()).isTrue();
            alice.command("sync", conversationId, Map.of());
            alice.event("conversation-open", conversationId);
            JsonNode replay = alice.event("conversation-message", conversationId).path("data");
            assertThat(replay.path("sender").asString()).isEqualTo(assignedName);
            assertThat(replay.path("text").asString()).isEqualTo("Keep this message");
            alice.event("conversation-synced", conversationId);
         }
      }
   }

   /** Creates and accepts an Invitation, optionally checking that an outsider cannot accept it. */
   private String startConversation(Client alice, Client bob, Client outsider) throws Exception
   {
      alice.command("invite", alice.rosterTarget(bob.label), Map.of());
      String invitation = bob.event("conversation-invitation", null).path("id").asString();
      alice.event("conversation-invited", invitation);
      if (outsider != null)
      {
         outsider.command("accept", invitation, Map.of());
         outsider.event("conversation-error", invitation);
      }
      bob.command("accept", invitation, Map.of());
      String id = bob.event("conversation-open", null).path("id").asString();
      alice.event("conversation-open", id);
      return id;
   }

   /** Opens a test client with a fresh browser tab ID. */
   private Client open() throws Exception
   {
      return new Client(UUID.randomUUID());
   }

   private final class Client implements AutoCloseable
   {
      private final InMemorySocket socket = new InMemorySocket();
      private final Map<String, String> connectHeaders;
      private final List<JsonNode> conversationInbox = new ArrayList<>();
      private int nextSubscription;
      private String label;

      /** Connects a Room-only test client with the given tab ID. */
      Client(UUID tab) throws Exception
      {
         this(tab, null);
      }

      /**
       * Connects a test WebSocket, optionally authenticates Conversation access, and subscribes to
       * control notices.
       */
      Client(UUID tab, UUID conversationKey) throws Exception
      {
         webSockets.afterConnectionEstablished(socket);
         connectHeaders = new HashMap<>(Map.of("accept-version", "1.2", "host", "localhost",
            "heart-beat", "5000,5000", "tab-id", tab.toString()));
         if (conversationKey != null)
         {
            connectHeaders.put("conversation-key", conversationKey.toString());
         }
         repeatConnect();
         assertThat(nextFrame()).startsWith("CONNECTED\n");
         frame("SUBSCRIBE", Map.of("id", "chat-control", "destination", "/user/queue/chat"), "");
      }

      /** Sends a STOMP CONNECT frame using the client's original headers. */
      void repeatConnect()
      {
         frame("CONNECT", connectHeaders, "");
      }

      /** Sends a Conversation action with its optional ID and extra JSON fields. */
      void command(String action, String id, Map<String, String> fields)
      {
         Map<String, String> body = new HashMap<>(fields);
         if (id != null)
         {
            body.put("id", id);
         }
         frame("SEND", Map.of("destination", "/app/conversations/" + action,
            "content-type", "application/json"), JSON.writeValueAsString(body));
      }

      /** Waits for the named roster entry and returns its public Participant ID. */
      String rosterTarget(String guest) throws Exception
      {
         JsonNode roster = matchingEvent(event -> "conversation-roster".equals(event.path("type").asString())
            && findGuest(event.path("data"), guest) != null).path("data");
         return findGuest(roster, guest).path("id").asString();
      }

      /** Finds a roster entry by label, or returns {@code null} if absent. */
      private JsonNode findGuest(JsonNode data, String guest)
      {
         for (JsonNode entry : data)
         {
            if (guest.equals(entry.path("label").asString()))
            {
               return entry;
            }
         }
         return null;
      }

      /** Returns the next Conversation event of the given type and optional ID. */
      JsonNode event(String type, String id) throws Exception
      {
         return matchingEvent(event -> type.equals(event.path("type").asString())
            && (id == null || id.equals(event.path("id").asString())));
      }

      /**
       * Finds a matching Conversation event and buffers unmatched Conversation events for later
       * assertions.
       */
      private JsonNode matchingEvent(Predicate<JsonNode> matches) throws Exception
      {
         for (var queued = conversationInbox.iterator(); queued.hasNext(); )
         {
            JsonNode event = queued.next();
            if (matches.test(event))
            {
               queued.remove();
               return event;
            }
         }
         while (true)
         {
            JsonNode event = message("/user/queue/chat");
            if ("participant-label".equals(event.path("type").asString()))
            {
               continue;
            }
            assertThat(event.path("type").asString()).startsWith("conversation-");
            if (matches.test(event))
            {
               return event;
            }
            conversationInbox.add(event);
         }
      }

      /** Joins and subscribes to a Room, then waits for readiness and returns the join notice. */
      JsonNode join(String roomId) throws Exception
      {
         String requestId = UUID.randomUUID().toString();
         frame("SEND", Map.of("destination", "/app/rooms/" + roomId + "/join", "request-id", requestId), "");
         JsonNode joined = notice("joined", requestId);
         assertThat(joined.path("roomId").asString()).isEqualTo(roomId);
         label = joined.path("label").asString();
         assertThat(label).isNotBlank();
         subscribe(roomId);
         assertThat(notice("ready", requestId).path("roomId").asString()).isEqualTo(roomId);
         return joined;
      }

      /** Submits a display-name claim with a request ID. */
      void changeName(String requestId, String name)
      {
         frame("SEND", Map.of("destination", "/app/session/name", "content-type", "application/json"),
            JSON.writeValueAsString(Map.of("requestId", requestId, "name", name)));
      }

      /** Requests current Room labels for the supplied proofs. */
      void refreshRoomLabels(String roomId, List<String> proofs)
      {
         frame("SEND", Map.of("destination", "/app/rooms/" + roomId + "/labels", "content-type", "application/json"),
            JSON.writeValueAsString(Map.of("proofs", proofs)));
      }

      /** Waits for the specified control event, optionally matching its request ID. */
      JsonNode sessionEvent(String type, String requestId) throws Exception
      {
         while (true)
         {
            JsonNode event = message("/user/queue/chat");
            if (type.equals(event.path("type").asString())
               && (requestId == null || requestId.equals(event.path("requestId").asString())))
            {
               return event;
            }
            if (event.path("type").asString().startsWith("conversation-"))
            {
               conversationInbox.add(event);
            }
         }
      }

      /** Subscribes to the Room's broadcast topic with a new subscription ID. */
      void subscribe(String roomId)
      {
         frame("SUBSCRIBE", Map.of("id", "room-" + ++nextSubscription, "destination", "/topic/rooms/" + roomId), "");
      }

      /** Sends a Room message with text and a request ID encoded as JSON. */
      void send(String roomId, String requestId, String text)
      {
         sendPayload(roomId, JSON.writeValueAsString(Map.of("requestId", requestId, "text", text)));
      }

      /** Sends an arbitrary payload to the Room message endpoint. */
      void sendPayload(String roomId, String payload)
      {
         frame("SEND", Map.of("destination", "/app/rooms/" + roomId + "/messages",
            "content-type", "application/json"), payload);
      }

      /** Cancels the most recently requested Room subscription. */
      void unsubscribe()
      {
         frame("UNSUBSCRIBE", Map.of("id", "room-" + nextSubscription), "");
      }

      /** Sends a bare STOMP heartbeat over the test socket. */
      void heartbeat() throws Exception
      {
         webSockets.handleMessage(socket, new TextMessage("\n"));
      }

      /** Reads the next message from the Room topic. */
      JsonNode roomMessage(String roomId) throws Exception
      {
         return message("/topic/rooms/" + roomId);
      }

      /** Reads a control notice and checks its type and request ID. */
      JsonNode notice(String type, String requestId) throws Exception
      {
         JsonNode notice = message("/user/queue/chat");
         while (notice.path("type").asString().startsWith("conversation-")
            || "participant-label".equals(notice.path("type").asString()))
         {
            if (notice.path("type").asString().startsWith("conversation-"))
            {
               assertThat(connectHeaders).containsKey("conversation-key");
               conversationInbox.add(notice);
            }
            notice = message("/user/queue/chat");
         }
         assertThat(notice.path("type").asString()).isEqualTo(type);
         assertThat(notice.path("requestId").asString(null)).isEqualTo(requestId);
         return notice;
      }

      /** Checks the next frame's destination and parses its JSON body. */
      private JsonNode message(String destination) throws Exception
      {
         String frame = nextFrame();
         assertThat(frame).startsWith("MESSAGE\n").contains("\ndestination:" + destination + "\n");
         return JSON.readTree(frame.substring(frame.indexOf("\n\n") + 2, frame.length() - 1));
      }

      /** Waits up to five seconds for an outbound STOMP frame. */
      private String nextFrame() throws InterruptedException
      {
         String frame = socket.received.poll(5, TimeUnit.SECONDS);
         assertThat(frame).as("a STOMP frame from the server").isNotNull();
         return frame;
      }

      /** Checks that the server sends no frame during a short wait. */
      void expectSilence() throws InterruptedException
      {
         assertThat(socket.received.poll(250, TimeUnit.MILLISECONDS)).isNull();
      }

      /** Encodes a client STOMP frame and passes it to the WebSocket handler. */
      private void frame(String command, Map<String, String> headers, String body)
      {
         StringBuilder wire = new StringBuilder(command).append('\n');
         headers.forEach((key, value) -> wire.append(key).append(':').append(value).append('\n'));
         wire.append('\n').append(body).append('\0');
         try
         {
            webSockets.handleMessage(socket, new TextMessage(wire.toString()));
         }
         catch (Exception failure)
         {
            throw new IllegalStateException("STOMP " + command + " failed", failure);
         }
      }

      /** Closes the test socket and notifies the WebSocket handler. */
      @Override
      public void close() throws Exception
      {
         socket.close();
         webSockets.afterConnectionClosed(socket, CloseStatus.NORMAL);
      }
   }

   private static final class InMemorySocket implements WebSocketSession
   {
      private final String id = UUID.randomUUID().toString();
      private final Map<String, Object> attributes = new HashMap<>();
      private final LinkedBlockingQueue<String> received = new LinkedBlockingQueue<>();
      private volatile boolean open = true;
      private int textLimit = 64 * 1024;
      private int binaryLimit = 64 * 1024;

      /** Returns this test connection's unique ID. */
      @Override
      public String getId()
      {
         return id;
      }

      /** Returns the synthetic WebSocket endpoint URI. */
      @Override
      public URI getUri()
      {
         return URI.create("ws://localhost/ws");
      }

      /** Returns the empty handshake headers for this in-memory socket. */
      @Override
      public HttpHeaders getHandshakeHeaders()
      {
         return HttpHeaders.EMPTY;
      }

      /** Returns the mutable attributes shared with Spring for this session. */
      @Override
      public Map<String, Object> getAttributes()
      {
         return attributes;
      }

      /** Returns {@code null} because the test socket has no handshake principal. */
      @Override
      public Principal getPrincipal()
      {
         return null;
      }

      /** Returns {@code null} because the test socket has no local network address. */
      @Override
      public InetSocketAddress getLocalAddress()
      {
         return null;
      }

      /** Returns {@code null} because the test socket has no remote network address. */
      @Override
      public InetSocketAddress getRemoteAddress()
      {
         return null;
      }

      /** Reports STOMP 1.2 as the negotiated WebSocket subprotocol. */
      @Override
      public String getAcceptedProtocol()
      {
         return "v12.stomp";
      }

      /** Records the configured limit for text messages. */
      @Override
      public void setTextMessageSizeLimit(int limit)
      {
         textLimit = limit;
      }

      /** Returns the configured text message size limit. */
      @Override
      public int getTextMessageSizeLimit()
      {
         return textLimit;
      }

      /** Records the configured limit for binary messages. */
      @Override
      public void setBinaryMessageSizeLimit(int limit)
      {
         binaryLimit = limit;
      }

      /** Returns the configured binary message size limit. */
      @Override
      public int getBinaryMessageSizeLimit()
      {
         return binaryLimit;
      }

      /** Returns an empty list because the test socket negotiates no extensions. */
      @Override
      public List<WebSocketExtension> getExtensions()
      {
         return List.of();
      }

      /** Queues nonblank outbound text frames for test assertions. */
      @Override
      public void sendMessage(WebSocketMessage<?> frame)
      {
         if (frame instanceof TextMessage text && !text.getPayload().isBlank())
         {
            received.add(text.getPayload());
         }
      }

      /** Reports whether the test socket remains open. */
      @Override
      public boolean isOpen()
      {
         return open;
      }

      /** Marks the in-memory socket as closed. */
      @Override
      public void close()
      {
         open = false;
      }

      /** Closes the in-memory socket without recording the supplied status. */
      @Override
      public void close(CloseStatus status)
      {
         close();
      }
   }
}
