package dev.localchat;

import java.sql.SQLException;
import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
final class Conversations
{
   private static final Logger LOG = LoggerFactory.getLogger(Conversations.class);

   private final ConversationStore store;
   private final FoolTables foolTables;
   private final ObjectProvider<SimpMessagingTemplate> messages;
   private final Clock clock;

   private final Map<String, Presence> sessions = new HashMap<>();
   private final Map<String, Presence> online = new HashMap<>();
   private final Map<String, Invitation> invitations = new HashMap<>();
   private final Map<String, Long> pendingDisconnects = new HashMap<>();

   /** Creates the Conversation service using the system UTC clock. */
   @Autowired
   Conversations(ConversationStore store, ObjectProvider<SimpMessagingTemplate> messages)
   {
      this(store, messages, Clock.systemUTC());
   }

   /** Creates the service with a supplied clock and recovers persisted Conversation deadlines. */
   Conversations(ConversationStore store, ObjectProvider<SimpMessagingTemplate> messages, Clock clock)
   {
      this.store = store;
      this.foolTables = new FoolTables(store);
      this.messages = messages;
      this.clock = clock;
      long now = clock.millis();
      store.transaction(() -> {
         store.recover(now);
         store.sweep(now);
         return null;
      });
   }

   /** Includes every durable open Conversation, even when both Participants are offline. */
   synchronized ConversationStore.AdminCounts adminCounts()
   {
      return store.transaction(store::adminCounts);
   }

   /** Registers the Participant and updates Session and Conversation presence in one transaction. */
   synchronized SessionNames.Connected connect(String sessionId, String key, String participantId, SessionNames names)
   {
      if (key == null)
      {
         return names.connect(participantId, null);
      }
      long now = clock.millis();
      // Update both offline clocks in the same transaction so a failed join leaves both deadlines intact.
      SessionNames.Connected connected = names.connect(participantId, key, () -> {
         recordDisconnects();
         store.sweep(now);
         store.online(key);
         store.checkpoint(now);
         return null;
      });
      pendingDisconnects.clear();

      Presence current = new Presence(sessionId, key, participantId, connected.participant().label(), connected.participant().russianWording());
      Presence previous = online.put(key, current);
      sessions.put(sessionId, current);
      if (previous != null)
      {
         sessions.remove(previous.sessionId);
         foolTables.disconnected(previous.key);
         cancelInvitations(previous);
         emit(previous, "conversation-replaced", null, null);
         roster(previous.roomId);
      }
      updateFoolPeer(key);
      return connected;
   }

   /** Updates the roster and notifies affected Invitation and Conversation peers of a label change. */
   synchronized void labelChanged(String key, String participantId, String label, String russianWording)
   {
      if (key == null)
      {
         return;
      }
      var conversation = store.transaction(() -> store.openFor(key));
      var recipients = new HashSet<Presence>();
      Presence guest = online.get(key);
      if (guest != null)
      {
         guest.label = label;
         guest.russianWording = russianWording;
         roster(guest.roomId);
         for (Invitation invitation : invitations.values())
         {
            if (invitation.from() == guest)
            {
               recipients.add(invitation.to());
            }
            else if (invitation.to() == guest)
            {
               recipients.add(invitation.from());
            }
         }
      }
      if (conversation != null)
      {
         Presence other = online.get(conversation.other(key));
         if (other != null)
         {
            recipients.add(other);
         }
      }
      for (Presence recipient : recipients)
      {
         ChatSessions.reply(messages.getObject(), recipient.sessionId, new ChatSessions.LabelNotice(participantId, label, russianWording));
      }
   }

   /** Updates the Participant's Room presence and refreshes the affected rosters. */
   synchronized void join(String sessionId, String roomId)
   {
      Presence guest = sessions.get(sessionId);
      if (guest == null)
      {
         return;
      }
      String previous = guest.roomId;
      if (!Objects.equals(previous, roomId))
      {
         cancelInvitations(guest);
         guest.roomId = roomId;
         roster(previous);
      }
      roster(roomId);
   }

   /** Removes socket presence, records the offline time, and cancels pending Invitations. */
   synchronized void disconnect(String sessionId)
   {
      Presence guest = sessions.remove(sessionId);
      if (guest == null)
      {
         return;
      }
      online.remove(guest.key);
      foolTables.disconnected(guest.key);
      pendingDisconnects.put(guest.key, clock.millis());

      try
      {
         cleanUp();
         updateFoolPeer(guest.key);
      }
      catch (IllegalStateException failure)
      {
         LOG.warn("Could not persist a Conversation disconnect. Cleanup will retry it.", failure);
      }
      cancelInvitations(guest);
      roster(guest.roomId);
   }

   /** Persists a Conversation's offline start once neither Participant is connected. */
   private void recordDisconnects() throws SQLException
   {
      for (var disconnected : pendingDisconnects.entrySet())
      {
         var conversation = store.openFor(disconnected.getKey());
         if (conversation != null)
         {
            String other = conversation.other(disconnected.getKey());
            if (!online.containsKey(other))
            {
               long since = Math.max(disconnected.getValue(), pendingDisconnects.getOrDefault(other, 0L));
               store.offline(conversation.id(), since);
            }
         }
      }
   }

   /** Records pending disconnects, applies Conversation deadlines, and updates the checkpoint. */
   @Scheduled(fixedDelay = 5000, scheduler = "conversationCleanupScheduler")
   synchronized void cleanUp()
   {
      long now = clock.millis();
      store.transaction(() -> {
         recordDisconnects();
         store.sweep(now);
         store.checkpoint(now);
         return null;
      });
      pendingDisconnects.clear();
   }

   /** Runs a final Conversation cleanup before shutdown. */
   @PreDestroy
   synchronized void shutDown()
   {
      cleanUp();
   }

   /** Routes a private command from a connected Participant to its handler. */
   synchronized void command(String sessionId, String action, String id, String request, String text)
   {
      Presence guest = sessions.get(sessionId);
      if (guest == null)
      {
         return;
      }

      switch (action)
      {
         case "sync" -> sync(guest, id);
         case "invite" -> invite(guest, id);
         case "accept", "decline" -> respond(guest, action, id);
         case "send" -> send(guest, id, request, text);
         case "exit", "dismiss" -> end(guest, action, id);
         default -> error(guest, id, ChatFeedback.conversationUnknownAction);
      }
   }

   /** Replays the open Conversation and transcript and reports any pending end notices. */
   private void sync(Presence guest, String previous)
   {
      long now = clock.millis();
      Snapshot snapshot = store.transaction(() -> {
         store.sweep(now);
         var current = store.openFor(guest.key);
         var pending = store.notices(guest.key);
         Guest other = null;
         List<PrivateMessage> transcript = List.of();
         if (current != null)
         {
            Guest first = displayGuest(current, current.firstKey(), now);
            Guest second = displayGuest(current, current.secondKey(), now);
            other = current.firstKey().equals(guest.key) ? second : first;
            transcript = store.transcript(current.id()).stream()
               .map(line -> privateMessage(line, current.firstKey().equals(line.senderKey()) ? first : second))
               .toList();
         }
         var last = previous == null ? null : store.ended(previous);
         return new Snapshot(current, other, transcript, pending, last);
      });
      if (previous != null && (snapshot.open() == null || !previous.equals(snapshot.open().id())))
      {
         if (snapshot.previous() != null && snapshot.previous().includes(guest.key))
         {
            emitEnd(guest, snapshot.previous());
         }
         else
         {
            emit(guest, "conversation-unavailable", previous, null);
         }
      }
      if (snapshot.open() != null)
      {
         emitOpen(guest, snapshot.open().id(), snapshot.other());
         sendFool(guest, snapshot.open(), foolTables.current(snapshot.open().id()), null, null);
         for (var line : snapshot.transcript())
         {
            emit(guest, "conversation-message", snapshot.open().id(), line);
         }
      }
      for (var end : snapshot.notices())
      {
         if (!end.id().equals(previous))
         {
            emitEnd(guest, end);
         }
      }
      roster(guest.roomId);
      emit(guest, "conversation-synced", snapshot.open() == null ? null : snapshot.open().id(),
         snapshot.notices().stream().map(ConversationStore.End::id).toList());
   }

   /** Offers a Conversation to an eligible Participant in the same Room. */
   private void invite(Presence from, String target)
   {
      Presence to = sessions.values().stream().filter(guest -> guest.publicId.equals(target)).findFirst().orElse(null);
      if (!sameRoom(from, to) || from == to)
      {
         error(from, null, ChatFeedback.guestUnavailable);
         return;
      }
      boolean busy = store.transaction(() -> store.openFor(from.key) != null || store.openFor(to.key) != null);
      if (busy)
      {
         error(from, null, ChatFeedback.conversationAlreadyOpen);
         return;
      }
      boolean pending = invitations.values().stream().anyMatch(invitation ->
         (invitation.from() == from && invitation.to() == to) || (invitation.from() == to && invitation.to() == from));
      if (pending)
      {
         error(from, null, ChatFeedback.invitationAlreadyPending);
         return;
      }

      String id = UUID.randomUUID().toString();
      store.transaction(() -> {
         store.invitationSent();
         return null;
      });
      invitations.put(id, new Invitation(id, from, to));
      emit(to, "conversation-invitation", id, new InvitationGuest(from.publicId, from.label, from.roomId, from.russianWording));
      emit(from, "conversation-invited", id, new InvitationGuest(to.publicId, to.label, to.roomId, to.russianWording));
   }

   /** Validates an Invitation response and opens a Conversation on acceptance. */
   private void respond(Presence to, String action, String id)
   {
      Invitation invitation = invitations.get(id);
      if (invitation == null || invitation.to() != to || !sameRoom(invitation.from(), to)
          || online.get(invitation.from().key) != invitation.from())
      {
         error(to, id, ChatFeedback.invitationUnavailable);
         return;
      }
      Presence from = invitation.from();
      if ("decline".equals(action))
      {
         finishInvitation(invitation, ChatFeedback.invitationDeclined);
         return;
      }

      long now = clock.millis();
      var conversation = store.transaction(() -> {
         if (store.openFor(from.key) != null || store.openFor(to.key) != null)
         {
            return null;
         }
         var created = store.create(from.key, assignedLabel(from), to.key, assignedLabel(to));
         store.invitationAccepted();
         store.checkpoint(now);
         return created;
      });
      if (conversation == null)
      {
         finishInvitation(invitation, ChatFeedback.conversationAlreadyOpen);
         return;
      }
      finishInvitation(invitation, null);
      cancelInvitations(from);
      cancelInvitations(to);
      emitOpen(from, conversation.id(), new Guest(to.publicId, to.label, to.russianWording));
      emitOpen(to, conversation.id(), new Guest(from.publicId, from.label, from.russianWording));
      var table = foolTables.current(conversation.id());
      sendFool(from, conversation, table, null, null);
      sendFool(to, conversation, table, null, null);
   }

   /** Resolves the acting seat from the current socket and publishes only committed changes. */
   synchronized void fool(String sessionId, String id, String action, FoolTables.Command command)
   {
      Presence guest = sessions.get(sessionId);
      if (guest == null)
      {
         return;
      }
      var conversation = store.transaction(() -> store.open(id));
      if (conversation == null || !conversation.includes(guest.key))
      {
         ChatSessions.foolReply(messages.getObject(), sessionId,
            new FoolTables.Event("fool-error", id, command.requestId(), ChatFeedback.conversationUnavailable.english,
               null, ChatFeedback.conversationUnavailable, null));
         return;
      }

      var peer = online.get(conversation.other(guest.key));
      var table = foolTables.current(id);
      FoolTables.Table next;
      try
      {
         next = foolTables.change(conversation, table, seat(conversation, guest), peer != null, action, command);
      }
      catch (ChatFeedback.Rejected invalid)
      {
         sendFool(guest, conversation, table, command.requestId(), invalid.feedback);
         return;
      }
      FoolTables.Play play = "play".equals(action) && table != next
         ? new FoolTables.Play(command.card(), seat(conversation, guest), table.view(0, true).game().bout()) : null;
      sendFool(guest, conversation, next, command.requestId(), null, play);
      if (peer != null && table != next)
      {
         sendFool(peer, conversation, next, null, null, play);
      }
   }

   /** Refreshes the peer's game availability when a socket joins, disconnects, or is replaced. */
   private void updateFoolPeer(String key)
   {
      var conversation = store.transaction(() -> store.openFor(key));
      if (conversation != null)
      {
         var peer = online.get(conversation.other(key));
         if (peer != null)
         {
            sendFool(peer, conversation, foolTables.current(conversation.id()), null, null);
         }
      }
   }

   private static int seat(ConversationStore.Conversation conversation, Presence guest)
   {
      return conversation.firstKey().equals(guest.key) ? 0 : 1;
   }

   private void sendFool(Presence guest, ConversationStore.Conversation conversation, FoolTables.Table table,
                         String requestId, ChatFeedback error)
   {
      sendFool(guest, conversation, table, requestId, error, null);
   }

   private void sendFool(Presence guest, ConversationStore.Conversation conversation, FoolTables.Table table,
                         String requestId, ChatFeedback error, FoolTables.Play play)
   {
      var view = table.view(seat(conversation, guest), online.containsKey(conversation.other(guest.key)));
      ChatSessions.foolReply(messages.getObject(), guest.sessionId,
         new FoolTables.Event(error == null ? "fool-view" : "fool-error", conversation.id(), requestId,
            ChatFeedback.english(error), view, error, play));
   }

   /** Stores a private message idempotently and delivers it to the sender and online peer. */
   private void send(Presence from, String id, String request, String text)
   {
      if (!ChatSessions.validRequest(request))
      {
         error(from, id, ChatFeedback.requestIdRequired);
         return;
      }
      String trimmed = ChatSessions.validText(text);
      if (trimmed == null)
      {
         error(from, id, ChatFeedback.messageLength);
         return;
      }

      long now = clock.millis();
      Sent sent = store.transaction(() -> {
         var conversation = store.open(id);
         if (conversation == null || !conversation.includes(from.key))
         {
            return null;
         }
         var appended = store.append(conversation, from.key, request, trimmed, now);
         store.checkpoint(now);
         return new Sent(conversation, privateMessage(appended.line(), displayGuest(conversation, from.key, now)),
            appended.inserted());
      });
      if (sent == null)
      {
         error(from, id, ChatFeedback.conversationUnavailable);
         return;
      }

      emit(online.get(sent.conversation().other(from.key)),
         new Event("conversation-message", id, sent.line(), sent.inserted(), null, null));
      emit(from, "conversation-message", id, sent.line());
      emit(from, "conversation-sent", id, request);
   }

   /** Closes a Conversation or acknowledges an existing end notice. */
   private void end(Presence guest, String action, String id)
   {
      long now = clock.millis();
      EndResult result = store.transaction(() -> {
         store.sweep(now);
         var closed = store.ended(id);
         if ("dismiss".equals(action))
         {
            if (closed != null && closed.owesAck(guest.key))
            {
               store.acknowledge(closed, guest.key);
            }
            return new EndResult(null, false);
         }
         if (closed != null && closed.includes(guest.key))
         {
            return new EndResult(closed, false);
         }
         var conversation = store.open(id);
         if (conversation == null || !conversation.includes(guest.key))
         {
            return new EndResult(null, false);
         }
         return new EndResult(store.close(conversation, guest.key, now), true);
      });
      if ("dismiss".equals(action))
      {
         emit(guest, "conversation-dismissed", id, null);
      }
      else if (result.end() == null)
      {
         emit(guest, "conversation-unavailable", id, null);
      }
      else
      {
         emitEnd(guest, result.end());
         if (result.newlyEnded())
         {
            foolTables.closed(id);
            String other = result.end().firstKey().equals(guest.key) ? result.end().secondKey() : result.end().firstKey();
            Presence recipient = online.get(other);
            if (recipient != null)
            {
               emitEnd(recipient, result.end());
            }
         }
      }
   }

   /** Sends each connected Participant the other available roster entries in their Room. */
   private void roster(String roomId)
   {
      if (roomId == null)
      {
         return;
      }
      var people = sessions.values().stream().filter(guest -> roomId.equals(guest.roomId)).toList();
      for (Presence guest : people)
      {
         var others = people.stream().filter(other -> other != guest)
            .map(other -> new Guest(other.publicId, other.label, other.russianWording))
            .sorted(java.util.Comparator.comparing(Guest::label)).toList();
         emit(guest, "conversation-roster", roomId, others);
      }
   }

   /** Tests whether both Participants are present in the same Room. */
   private static boolean sameRoom(Presence first, Presence second)
   {
      return first != null && second != null && first.roomId != null && first.roomId.equals(second.roomId);
   }

   /** Removes all pending Invitations involving the Participant. */
   private void cancelInvitations(Presence guest)
   {
      var cancelled = invitations.values().stream()
         .filter(invitation -> invitation.from() == guest || invitation.to() == guest).toList();
      for (Invitation invitation : cancelled)
      {
         finishInvitation(invitation, ChatFeedback.invitationEnded);
      }
   }

   /** Removes an Invitation and notifies both Participants of the outcome. */
   private void finishInvitation(Invitation invitation, ChatFeedback message)
   {
      invitations.remove(invitation.id());
      emit(invitation.from(), "conversation-invitation-removed", invitation.id(), message);
      emit(invitation.to(), "conversation-invitation-removed", invitation.id(), message);
   }

   /** Returns the Participant's assigned Guest label for durable Conversation records. */
   private String assignedLabel(Presence guest) throws SQLException
   {
      var participant = SessionNames.find(store, guest.publicId);
      return participant == null ? guest.label : participant.assignedLabel();
   }

   /** Resolves a Conversation member's public ID and label as of the given time. */
   private Guest displayGuest(ConversationStore.Conversation conversation, String key, long now) throws SQLException
   {
      String participantId = SessionNames.participantId(key);
      var participant = SessionNames.visibleParticipant(store, participantId, now);
      return new Guest(participantId, participant == null ? conversation.label(key) : participant.label(),
         participant == null ? "neutral" : participant.russianWording());
   }

   /** Combines a stored line with its sender's current public identity for delivery. */
   private static PrivateMessage privateMessage(ConversationStore.ChatLine line, Guest sender)
   {
      return new PrivateMessage(line.id(), sender.id(), sender.label(), line.text(), line.sentAt(), sender.russianWording());
   }

   /** Signals an open Conversation and identifies the other Participant. */
   private void emitOpen(Presence guest, String id, Guest other)
   {
      emit(guest, new Event("conversation-open", id, other.label(), false, other.id(), null, other.russianWording()));
   }

   /** Sends the Conversation end state with recipient-specific acknowledgement details. */
   private void emitEnd(Presence guest, ConversationStore.End end)
   {
      emit(guest, "conversation-ended", end.id(),
         new EndNotice(end.automatic(), end.owesAck(guest.key), end.expiresAt()));
   }

   /** Sends a private Conversation error to the affected Participant. */
   private void error(Presence guest, String id, ChatFeedback message)
   {
      emit(guest, "conversation-error", id, message);
   }

   /** Builds and sends a standard Conversation event. */
   private void emit(Presence guest, String type, String id, Object data)
   {
      if (data instanceof ChatFeedback feedback)
      {
         emit(guest, new Event(type, id, feedback.english, false, null, feedback));
      }
      else
      {
         emit(guest, new Event(type, id, data, false, null, null));
      }
   }

   /** Delivers a Conversation event if the recipient has an online presence. */
   private void emit(Presence guest, Event event)
   {
      if (guest != null)
      {
         ChatSessions.reply(messages.getObject(), guest.sessionId, event);
      }
   }

   private static final class Presence
   {
      private final String sessionId;
      private final String key;
      private final String publicId;
      private String label;
      private String russianWording;
      private String roomId;

      /** Creates socket presence with the Participant's stored key and public identity. */
      private Presence(String sessionId, String key, String publicId, String label, String russianWording)
      {
         this.sessionId = sessionId;
         this.key = key;
         this.publicId = publicId;
         this.label = label;
         this.russianWording = russianWording;
      }
   }

   private record Invitation(String id, Presence from, Presence to) {}
   private record Snapshot(ConversationStore.Conversation open, Guest other, List<PrivateMessage> transcript,
                           List<ConversationStore.End> notices, ConversationStore.End previous) {}
   private record Sent(ConversationStore.Conversation conversation, PrivateMessage line, boolean inserted) {}
   private record EndResult(ConversationStore.End end, boolean newlyEnded) {}
   record Event(String type, String id, Object data,
                @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean incomingMessage,
                @JsonInclude(JsonInclude.Include.NON_NULL) String participantId,
                @JsonInclude(JsonInclude.Include.NON_NULL) ChatFeedback code,
                @JsonInclude(JsonInclude.Include.NON_NULL) String russianWording)
   {
      Event(String type, String id, Object data, boolean incomingMessage, String participantId, ChatFeedback code)
      {
         this(type, id, data, incomingMessage, participantId, code, null);
      }
   }
   private record PrivateMessage(long id, String participantId, String sender, String text, String sentAt, String russianWording) {}
   record Guest(String id, String label, String russianWording)
   {
      Guest(String id, String label)
      {
         this(id, label, "neutral");
      }
   }
   record InvitationGuest(String id, String label, String roomId, String russianWording) {}
   record EndNotice(boolean automatic, boolean acknowledge, long expiresAt) {}
}
