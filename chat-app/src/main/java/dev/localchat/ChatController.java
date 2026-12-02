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

   ChatController(ChatSessions chat, Conversations conversations)
   {
      this.chat = chat;
      this.conversations = conversations;
   }

   @GetMapping("/api/rooms")
   @ResponseBody
   List<Room> rooms()
   {
      return Room.ROOMS;
   }

   @MessageMapping("/rooms/{roomId}/join")
   void join(@DestinationVariable String roomId, SimpMessageHeaderAccessor headers)
   {
      chat.join(headers.getSessionId(), roomId, headers.getFirstNativeHeader("request-id"));
   }

   @MessageMapping("/rooms/{roomId}/labels")
   void labels(@DestinationVariable String roomId, @Payload JsonNode request, SimpMessageHeaderAccessor headers)
   {
      chat.refreshLabels(headers.getSessionId(), roomId, labelProofs(request));
   }

   @MessageMapping("/session/name")
   void rename(@Payload JsonNode request, SimpMessageHeaderAccessor headers)
   {
      chat.rename(headers.getSessionId(), field(request, "requestId"), field(request, "name"));
   }

   @MessageMapping("/rooms/{roomId}/messages")
   void publish(@DestinationVariable String roomId, @Payload JsonNode request,
                SimpMessageHeaderAccessor headers)
   {
      chat.publish(headers.getSessionId(), roomId, field(request, "requestId"), field(request, "text"));
   }

   @MessageMapping("/conversations/{action}")
   void conversation(@DestinationVariable String action, @Payload JsonNode request,
                     SimpMessageHeaderAccessor headers)
   {
      String id = field(request, "id");
      conversations.command(headers.getSessionId(), action, id != null && id.length() == 36 ? id : null,
         field(request, "requestId"), field(request, "text"));
   }

   private static String field(JsonNode request, String name)
   {
      JsonNode field = request.path(name);
      return field.isString() ? field.asString() : null;
   }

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

   @MessageExceptionHandler({MessageConversionException.class, MethodArgumentNotValidException.class})
   void invalidPayload(Message<?> message)
   {
      chat.error(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()),
         null, null, "Send a JSON message with text and a request ID.");
   }
}
