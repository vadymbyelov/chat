package dev.localchat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ChatSessions implements ExecutorChannelInterceptor
{
   private static final Logger LOG = LoggerFactory.getLogger(ChatSessions.class);
   private static final String CONTROL_QUEUE = "/queue/chat";
   private static final String FOOL_QUEUE = "/queue/fool";
   private static final String CONTROL_SUBSCRIPTION = "chat-control";
   private static final int TEXT_LIMIT = 2000;
   private static final Pattern APPLICATION_DESTINATION = Pattern.compile(
      "/app/(?:rooms/[^/]+/(?:join|messages|labels)|session/(?:name|wording)|conversations/(?:sync|invite|accept|decline|send|exit|dismiss)"
      + "|conversations/[0-9a-f-]{36}/fool/(?:offer|accept|decline|withdraw|play|take|done|resign))");

   private final ObjectProvider<SimpleBrokerMessageHandler> broker;
   private final ObjectProvider<SimpMessagingTemplate> messages;
   private final Conversations conversations;
   private final SessionNames names;
   private final RoomLabelProofs roomLabelProofs;

   private final Map<String, Session> sessions = new HashMap<>();
   private final Map<String, String> connectionByParticipant = new HashMap<>();
   private final Map<String, SessionNames.Participant> pendingLabels = new LinkedHashMap<>();

   /** Wires STOMP session management to the broker, Conversations, and display-name storage. */
   ChatSessions(ObjectProvider<SimpleBrokerMessageHandler> broker,
                ObjectProvider<SimpMessagingTemplate> messages, Conversations conversations, SessionNames names,
                RoomLabelProofs roomLabelProofs)
   {
      this.broker = broker;
      this.messages = messages;
      this.conversations = conversations;
      this.names = names;
      this.roomLabelProofs = roomLabelProofs;
   }

   /** Captures presence, current counts, and cumulative totals under chat-to-Conversation-to-store locks. */
   synchronized AdminOverview.Counts adminCounts()
   {
      var durable = conversations.adminCounts();
      return new AdminOverview.Counts(connectionByParticipant.size(), durable.openConversations(),
         durable.unfinishedGames(), durable.totals());
   }

   /** Rejects unsupported client commands, destinations, and credentials before dispatch. */
   @Override
   public Message<?> preSend(Message<?> message, MessageChannel channel)
   {
      StompHeaderAccessor headers = StompHeaderAccessor.wrap(message);
      StompCommand command = headers.getCommand();
      if (command == null)
      {
         if (headers.getMessageType() == SimpMessageType.HEARTBEAT
             || headers.getMessageType() == SimpMessageType.DISCONNECT)
         {
            return message;
         }
         throw ChatFeedback.unsupportedMessage.rejection();
      }
      switch (command)
      {
         case CONNECT, STOMP ->
         {
            tabId(headers);
            conversationKey(headers);
         }
         case SEND ->
         {
            String destination = headers.getDestination();
            if (destination == null || !APPLICATION_DESTINATION.matcher(destination).matches())
            {
               throw ChatFeedback.applicationEndpointRequired.rejection();
            }
         }
         case SUBSCRIBE ->
         {
            if (!isSupportedSubscription(headers))
            {
               throw ChatFeedback.invalidSubscription.rejection();
            }
         }
         case UNSUBSCRIBE, DISCONNECT -> { }
         default -> throw ChatFeedback.unsupportedCommand.rejection();
      }
      return message;
   }

   /** Tracks broker connections and enforces Room membership before subscription. */
   @Override
   public synchronized Message<?> beforeHandle(Message<?> message, MessageChannel channel, MessageHandler handler)
   {
      if (!(handler instanceof SimpleBrokerMessageHandler))
      {
         return message;
      }

      StompHeaderAccessor headers = StompHeaderAccessor.wrap(message);
      String sessionId = headers.getSessionId();
      StompCommand command = headers.getCommand();
      if ((command == StompCommand.CONNECT || command == StompCommand.STOMP) && !sessions.containsKey(sessionId))
      {
         String key = conversationKey(headers);
         String id = SessionNames.participantId(key == null ? "room:" + tabId(headers) : key);
         SessionNames.Connected connected = conversations.connect(sessionId, key, id, names);
         String previousId = connectionByParticipant.get(id);
         if (previousId != null)
         {
            unsubscribe(previousId, sessions.remove(previousId));
         }
         connectionByParticipant.put(id, sessionId);
         sessions.put(sessionId, new Session(connected.participant()));
         connected.expired().forEach(this::rememberLabelChange);
         flushLabelChanges();
      }
      if (command == StompCommand.SUBSCRIBE && isRoomDestination(headers.getDestination()))
      {
         return registerRoomSubscription(message, headers, sessionId);
      }
      if (command == StompCommand.UNSUBSCRIBE)
      {
         Session session = sessions.get(sessionId);
         if (session != null && headers.getSubscriptionId() != null
             && headers.getSubscriptionId().equals(session.roomSubscription))
         {
            session.roomSubscription = null;
         }
      }
      if (headers.getMessageType() == SimpMessageType.DISCONNECT)
      {
         Session session = sessions.remove(sessionId);
         if (session != null)
         {
            connectionByParticipant.remove(session.participant.id(), sessionId);
            persistDisconnect(session.participant.id());
         }
         conversations.disconnect(sessionId);
      }
      return message;
   }

   /** Confirms Room readiness after the broker registers the subscription. */
   @Override
   public synchronized void afterMessageHandled(Message<?> message, MessageChannel channel,
                                   MessageHandler handler, Exception failure)
   {
      if (failure != null || !(handler instanceof SimpleBrokerMessageHandler))
      {
         return;
      }

      StompHeaderAccessor headers = StompHeaderAccessor.wrap(message);
      if (headers.getCommand() == StompCommand.SUBSCRIBE && isRoomDestination(headers.getDestination()))
      {
         Session session = sessions.get(headers.getSessionId());
         if (session != null && headers.getSubscriptionId().equals(session.roomSubscription))
         {
            ready(headers.getSessionId(), session);
         }
      }
   }

   /** Allows one subscription to the session's joined Room. */
   private Message<?> registerRoomSubscription(Message<?> message, StompHeaderAccessor headers,
                                               String sessionId)
   {
      Session session = sessions.get(sessionId);
      if (session == null || session.roomId == null
          || !roomDestination(session.roomId).equals(headers.getDestination())
          || session.roomSubscription != null)
      {
         error(sessionId, null, null, ChatFeedback.roomSubscriptionRequired);
         return null;
      }
      session.roomSubscription = headers.getSubscriptionId();
      return message;
   }

   /** Switches Room membership and revokes any previous Room subscription. */
   synchronized void join(String sessionId, String roomId, String requestId)
   {
      Session session = sessions.get(sessionId);
      if (session == null || !Room.exists(roomId))
      {
         error(sessionId, roomId, requestId, ChatFeedback.roomUnavailable);
         return;
      }

      unsubscribe(sessionId, session);
      if (!roomId.equals(session.roomId))
      {
         session.roomAuthors.clear();
      }
      session.roomId = roomId;
      session.joinRequest = requestId;
      reply(sessionId, identityNotice("joined", roomId, requestId, session.participant, null));
      conversations.join(sessionId, roomId);
   }

   /** Removes the session's Room subscription from the broker and local state. */
   private void unsubscribe(String sessionId, Session session)
   {
      if (session.roomSubscription == null)
      {
         return;
      }
      SimpMessageHeaderAccessor unsubscribe = SimpMessageHeaderAccessor.create(SimpMessageType.UNSUBSCRIBE);
      unsubscribe.setSessionId(sessionId);
      unsubscribe.setSubscriptionId(session.roomSubscription);
      broker.getObject().getSubscriptionRegistry()
         .unregisterSubscription(MessageBuilder.createMessage(new byte[0], unsubscribe.getMessageHeaders()));
      session.roomSubscription = null;
   }

   /** Records when the Participant went offline and attempts to persist it immediately. */
   private void persistDisconnect(String participantId)
   {
      names.disconnect(participantId);
      try
      {
         cleanUpNames();
      }
      catch (IllegalStateException failure)
      {
         LOG.warn("Could not persist a Session disconnect. Cleanup will retry it.", failure);
      }
   }

   /** Notifies the client that its Room subscription is active. */
   private void ready(String sessionId, Session session)
   {
      reply(sessionId, identityNotice("ready", session.roomId, session.joinRequest, session.participant, null));
   }

   /** Verifies Room author proofs and sends current labels to the requesting subscriber. */
   synchronized void refreshLabels(String sessionId, String roomId, List<String> proofs)
   {
      Session session = sessions.get(sessionId);
      if (session == null || !roomId.equals(session.roomId) || session.roomSubscription == null)
      {
         return;
      }

      List<String> observedParticipants = proofs.stream().map(proof -> roomLabelProofs.participant(roomId, proof))
         .filter(Objects::nonNull).distinct().toList();
      for (SessionNames.Participant participant : names.labels(observedParticipants))
      {
         session.roomAuthors.add(participant.id());
         reply(sessionId, new LabelNotice(participant.id(), participant.label(), participant.russianWording()));
      }
   }

   /** Validates and broadcasts a Room message, then acknowledges it to the sender. */
   synchronized void publish(String sessionId, String roomId, String requestId, String text)
   {
      if (!validRequest(requestId))
      {
         error(sessionId, roomId, null, ChatFeedback.requestIdRequired);
         return;
      }
      Session session = sessions.get(sessionId);
      if (!Room.exists(roomId) || session == null || !roomId.equals(session.roomId))
      {
         error(sessionId, roomId, requestId, ChatFeedback.roomMembershipRequired);
         return;
      }
      String trimmed = validText(text);
      if (trimmed == null)
      {
         error(sessionId, roomId, requestId, ChatFeedback.messageLength);
         return;
      }
      SessionNames.Participant author = session.participant;
      ChatMessage accepted = new ChatMessage(UUID.randomUUID().toString(), roomId, author.label(),
         trimmed, Instant.now().toString(), author.id(), roomLabelProofs.issue(roomId, author.id()), author.russianWording());
      for (Session receiver : sessions.values())
      {
         if (roomId.equals(receiver.roomId) && receiver.roomSubscription != null)
         {
            receiver.roomAuthors.add(author.id());
         }
      }
      messages.getObject().convertAndSend(roomDestination(roomId), accepted);
      reply(sessionId, identityNotice("accepted", roomId, requestId, null, null));
   }

   /** Applies a display-name claim and reports its result to the requesting session. */
   synchronized void rename(String sessionId, String requestId, String name)
   {
      rename(sessionId, requestId, name, null);
   }

   synchronized void rename(String sessionId, String requestId, String name, String russianWording)
   {
      Session session = sessions.get(sessionId);
      if (session == null)
      {
         return;
      }
      if (!validRequest(requestId))
      {
         reply(sessionId, identityNotice("session-name-error", null, null, session.participant,
            ChatFeedback.requestIdRequired));
         return;
      }
      SessionNames.Rename result = names.rename(session.participant.id(), name, russianWording);
      result.expired().forEach(this::rememberLabelChange);
      if (result.feedback() != null)
      {
         reply(sessionId, identityNotice("session-name-error", null, requestId, result.participant(), result.feedback()));
      }
      else
      {
         session.participant = result.participant();
         rememberLabelChange(session.participant);
         reply(sessionId, identityNotice("session-name-changed", null, requestId, session.participant, null));
      }
      flushLabelChanges();
   }

   /** Saves grammatical wording independently of the one-time name choice. */
   synchronized void wording(String sessionId, String requestId, String russianWording)
   {
      Session session = sessions.get(sessionId);
      if (session == null)
      {
         return;
      }
      if (!validRequest(requestId))
      {
         reply(sessionId, identityNotice("session-wording-error", null, null, session.participant,
            ChatFeedback.requestIdRequired));
         return;
      }
      SessionNames.Rename result = names.wording(session.participant.id(), russianWording);
      result.expired().forEach(this::rememberLabelChange);
      if (result.feedback() != null)
      {
         reply(sessionId, identityNotice("session-wording-error", null, requestId, result.participant(), result.feedback()));
      }
      else
      {
         session.participant = result.participant();
         rememberLabelChange(session.participant);
         reply(sessionId, identityNotice("session-wording-changed", null, requestId, session.participant, null));
      }
      flushLabelChanges();
   }

   /** Expires offline name reservations and retries pending label updates. */
   @Scheduled(fixedDelay = 5000, scheduler = "conversationCleanupScheduler")
   synchronized void cleanUpNames()
   {
      names.cleanUp().forEach(this::rememberLabelChange);
      flushLabelChanges();
   }

   /** Persists pending Session disconnects and runs the final name cleanup. */
   @PreDestroy
   synchronized void shutDown()
   {
      names.cleanUp();
   }

   /** Queues the latest label for a Participant, replacing any earlier pending update. */
   private void rememberLabelChange(SessionNames.Participant participant)
   {
      pendingLabels.put(participant.id(), participant);
   }

   /** Delivers queued label updates and retains failures for the next attempt. */
   private void flushLabelChanges()
   {
      var updates = pendingLabels.values().iterator();
      while (updates.hasNext())
      {
         try
         {
            labelChanged(updates.next());
            updates.remove();
         }
         catch (RuntimeException failure)
         {
            LOG.warn("Could not publish a display-name update. Cleanup will retry it.", failure);
         }
      }
   }

   /** Sends a label update to affected Room viewers and Conversation participants. */
   private void labelChanged(SessionNames.Participant participant)
   {
      if (participant.conversationKey() != null)
      {
         conversations.labelChanged(participant.conversationKey(), participant.id(), participant.label(), participant.russianWording());
      }
      for (var receiver : sessions.entrySet())
      {
         if (receiver.getValue().roomAuthors.contains(participant.id())
             && !receiver.getValue().participant.id().equals(participant.id()))
         {
            reply(receiver.getKey(), new LabelNotice(participant.id(), participant.label(), participant.russianWording()));
         }
      }
   }

   /** Sends a request error to the originating session, if one is known. */
   void error(String sessionId, String roomId, String requestId, ChatFeedback description)
   {
      if (sessionId != null)
      {
         reply(sessionId, identityNotice("error", roomId, requestId, null, description));
      }
   }

   /** Sends a control notice using the configured messaging template. */
   private void reply(String sessionId, Object notice)
   {
      reply(messages.getObject(), sessionId, notice);
   }

   /** Builds a control notice with optional Participant identity and rename state. */
   private static Notice identityNotice(String type, String roomId, String requestId,
                                        SessionNames.Participant participant, ChatFeedback feedback)
   {
      return new Notice(type, roomId, requestId, participant == null ? null : participant.label(), ChatFeedback.english(feedback),
         participant == null ? null : participant.id(), participant == null ? null : participant.canChangeName(), feedback,
         participant == null ? null : participant.russianWording());
   }

   /** Routes a control notice to one WebSocket session's private queue. */
   static void reply(SimpMessagingTemplate messages, String sessionId, Object notice)
   {
      reply(messages, sessionId, CONTROL_QUEUE, notice);
   }

   static void foolReply(SimpMessagingTemplate messages, String sessionId, Object notice)
   {
      reply(messages, sessionId, FOOL_QUEUE, notice);
   }

   private static void reply(SimpMessagingTemplate messages, String sessionId, String queue, Object notice)
   {
      SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
      headers.setSessionId(sessionId);
      headers.setLeaveMutable(true);
      messages.convertAndSendToUser(sessionId, queue, notice, headers.getMessageHeaders());
   }

   /** Reads the required browser tab UUID from a connection frame. */
   private static UUID tabId(StompHeaderAccessor headers)
   {
      String value = headers.getFirstNativeHeader("tab-id");
      try
      {
         return UUID.fromString(value == null ? "" : value);
      }
      catch (IllegalArgumentException invalid)
      {
         throw ChatFeedback.invalidTab.rejection();
      }
   }

   /** Returns the SHA-256 hash of the optional Conversation credential. */
   private static String conversationKey(StompHeaderAccessor headers)
   {
      String key = headers.getFirstNativeHeader("conversation-key");
      if (key == null)
      {
         return null;
      }
      try
      {
         if (UUID.fromString(key).toString().equals(key))
         {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(key.getBytes(StandardCharsets.UTF_8)));
         }
      }
      catch (NoSuchAlgorithmException failure)
      {
         throw new IllegalStateException(failure);
      }
      catch (IllegalArgumentException invalid)
      {
         throw ChatFeedback.invalidCredential.rejection();
      }
      throw ChatFeedback.invalidCredential.rejection();
   }

   /** Tests whether a request ID is nonblank and within the length limit. */
   static boolean validRequest(String request)
   {
      return request != null && !request.isBlank() && request.length() <= 64;
   }

   /** Returns trimmed message text, or {@code null} if it is empty or too long. */
   static String validText(String text)
   {
      String trimmed = text == null ? "" : trimMessage(text);
      return trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > TEXT_LIMIT ? null : trimmed;
   }

   /** Removes browser-compatible whitespace from both ends of message text. */
   static String trimMessage(String text)
   {
      int start = 0;
      int end = text.length();
      while (start < end && isMessageWhitespace(text.charAt(start)))
      {
         start++;
      }
      while (end > start && isMessageWhitespace(text.charAt(end - 1)))
      {
         end--;
      }
      return text.substring(start, end);
   }

   /** Tests whether a character is trimmed from message boundaries. */
   private static boolean isMessageWhitespace(char character)
   {
      // Match String.trim() in the browser, including nonbreaking space and BOM.
      return Character.isSpaceChar(character) || (character >= 9 && character <= 13) || character == 0xFEFF;
   }

   /** Checks the requested destination and subscription ID before membership checks. */
   private static boolean isSupportedSubscription(StompHeaderAccessor headers)
   {
      String destination = headers.getDestination();
      String id = headers.getSubscriptionId();
      if (("/user" + CONTROL_QUEUE).equals(destination))
      {
         return CONTROL_SUBSCRIPTION.equals(id);
      }
      if (("/user" + FOOL_QUEUE).equals(destination))
      {
         return "fool-control".equals(id);
      }
      return isRoomDestination(destination) && id != null && id.startsWith("room-");
   }

   /** Tests whether the destination belongs to the Room topic namespace. */
   private static boolean isRoomDestination(String destination)
   {
      return destination != null && destination.startsWith("/topic/rooms/");
   }

   /** Builds the broadcast topic for a Room. */
   private static String roomDestination(String roomId)
   {
      return "/topic/rooms/" + roomId;
   }

   private static final class Session
   {
      private SessionNames.Participant participant;
      private final Set<String> roomAuthors = new HashSet<>();
      private String roomId;
      private String joinRequest;
      private String roomSubscription;

      /** Creates per-socket Room state for the connected Participant. */
      private Session(SessionNames.Participant participant)
      {
         this.participant = participant;
      }
   }

   record Notice(String type, String roomId, String requestId, String label, String message, String participantId,
                 Boolean canChangeName, ChatFeedback code, String russianWording) {}
   record ChatMessage(String id, String roomId, String sender, String text, String sentAt, String participantId,
                      String roomLabelProof, String russianWording) {}
   record LabelNotice(String type, String participantId, String label, String russianWording)
   {
      /** Creates a {@code participant-label} event with the current display name. */
      LabelNotice(String participantId, String label, String russianWording)
      {
         this("participant-label", participantId, label, russianWording);
      }
   }
}
