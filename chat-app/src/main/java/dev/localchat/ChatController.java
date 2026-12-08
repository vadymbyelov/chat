package dev.localchat;

import java.util.ArrayList;
import java.util.List;

import org.springframework.messaging.Message;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import tools.jackson.databind.JsonNode;

@Controller
class ChatController
{
   private final ChatSessions chat;
   private final Conversations conversations;

   /** Wires the HTTP and STOMP endpoints to the chat services. */
   ChatController(ChatSessions chat, Conversations conversations)
   {
      this.chat = chat;
      this.conversations = conversations;
   }

   /** Returns the Rooms in their configured order. */
   @GetMapping("/api/rooms")
   @ResponseBody
   List<Room> rooms()
   {
      return Room.ROOMS;
   }

   /** Requests Room membership for the sending WebSocket session. */
   @MessageMapping("/rooms/{roomId}/join")
   void join(@DestinationVariable String roomId, SimpMessageHeaderAccessor headers)
   {
      chat.join(headers.getSessionId(), roomId, headers.getFirstNativeHeader("request-id"));
   }

   /** Requests current labels for Room authors identified by signed proofs. */
   @MessageMapping("/rooms/{roomId}/labels")
   void labels(@DestinationVariable String roomId, @Payload JsonNode request, SimpMessageHeaderAccessor headers)
   {
      chat.refreshLabels(headers.getSessionId(), roomId, labelProofs(request));
   }

   /** Submits a display-name claim for the sending session. */
   @MessageMapping("/session/name")
   void rename(@Payload JsonNode request, SimpMessageHeaderAccessor headers)
   {
      chat.rename(headers.getSessionId(), field(request, "requestId"), field(request, "name"), optionalWording(request));
   }

   /** Updates Russian grammatical wording without claiming a display name. */
   @MessageMapping("/session/wording")
   void wording(@Payload JsonNode request, SimpMessageHeaderAccessor headers)
   {
      chat.wording(headers.getSessionId(), field(request, "requestId"), field(request, "russianWording"));
   }

   /** Distinguishes omitted optional wording from malformed explicit values. */
   private static String optionalWording(JsonNode request)
   {
      if (!request.has("russianWording"))
      {
         return null;
      }
      String wording = field(request, "russianWording");
      return wording == null ? "" : wording;
   }

   /** Submits a Room message for validation and delivery. */
   @MessageMapping("/rooms/{roomId}/messages")
   void publish(@DestinationVariable String roomId, @Payload JsonNode request,
                SimpMessageHeaderAccessor headers)
   {
      chat.publish(headers.getSessionId(), roomId, field(request, "requestId"), field(request, "text"));
   }

   /** Dispatches a private Conversation command with its validated identifier. */
   @MessageMapping("/conversations/{action}")
   void conversation(@DestinationVariable String action, @Payload JsonNode request,
                     SimpMessageHeaderAccessor headers)
   {
      String id = field(request, "id");
      conversations.command(headers.getSessionId(), action, id != null && id.length() == 36 ? id : null,
         field(request, "requestId"), field(request, "text"));
   }

   @MessageMapping("/conversations/{conversationId}/fool/{action}")
   void fool(@DestinationVariable String conversationId, @DestinationVariable String action,
             @Payload JsonNode request, SimpMessageHeaderAccessor headers)
   {
      JsonNode revision = request.path("revision");
      conversations.fool(headers.getSessionId(), conversationId, action,
         new FoolTables.Command(field(request, "requestId"), field(request, "gameId"),
            revision.isIntegralNumber() && revision.canConvertToLong() ? revision.longValue() : null,
            field(request, "offerId"), field(request, "card")));
   }

   /** Reads a JSON string field, or returns {@code null} for any other value. */
   private static String field(JsonNode request, String name)
   {
      JsonNode field = request.path(name);
      return field.isString() ? field.asString() : null;
   }

   /** Extracts a bounded batch of correctly sized Room label proofs. */
   private static List<String> labelProofs(JsonNode request)
   {
      var proofs = request.path("proofs");
      if (!proofs.isArray())
      {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (int index = 0; index < Math.min(RoomLabelProofs.MAX_BATCH, proofs.size()); index++)
      {
         JsonNode proof = proofs.get(index);
         if (proof.isString() && proof.asString().length() == RoomLabelProofs.PROOF_LENGTH)
         {
            values.add(proof.asString());
         }
      }
      return values;
   }

   /** Reports an unreadable or invalid STOMP payload to its sender. */
   @MessageExceptionHandler({MessageConversionException.class, MethodArgumentNotValidException.class})
   void invalidPayload(Message<?> message)
   {
      chat.error(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()),
         null, null, ChatFeedback.invalidPayload);
   }
}
