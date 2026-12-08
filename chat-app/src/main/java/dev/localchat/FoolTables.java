package dev.localchat;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import tools.jackson.databind.json.JsonMapper;

/** Manages one table per open Conversation, under the Conversations service lock. */
final class FoolTables
{
   private static final JsonMapper JSON = JsonMapper.builder().build();
   private static final Saved EMPTY = new Saved(null, 0, null, null, null);

   private final ConversationStore store;
   private final Map<String, Offer> offers = new HashMap<>();

   FoolTables(ConversationStore store)
   {
      this.store = store;
   }

   /** Counts a persisted active Game, excluding offers and retained results. */
   static boolean unfinished(String json)
   {
      if (json == null)
      {
         return false;
      }
      Saved saved = JSON.readValue(json, Saved.class);
      return saved.game() != null && saved.game().result() == null;
   }

   Table current(String id)
   {
      String json = store.transaction(() -> store.foolState(id));
      Saved saved = json == null ? EMPTY : JSON.readValue(json, Saved.class);
      return new Table(saved, offers.get(id));
   }

   /** The offer is ephemeral. Its revision is durable so replaying an interrupted offer cannot restore it. */
   void disconnected(String key)
   {
      offers.values().removeIf(offer -> offer.conversation().includes(key));
   }

   void closed(String id)
   {
      offers.remove(id);
   }

   Table change(ConversationStore.Conversation conversation, Table current, int seat, boolean peerOnline,
                String action, Command command)
   {
      Saved saved = current.saved();
      Offer offer = current.offer();
      if (!ChatSessions.validRequest(command.requestId()))
      {
         throw ChatFeedback.requestIdRequired.rejection();
      }
      if (command.requestId().equals(seat == 0 ? saved.firstRequest() : saved.secondRequest()))
      {
         return current;
      }
      if ("offer".equals(action) && offer != null)
      {
         // Crossed offers show the same outstanding invitation. Only an explicit acceptance starts a deal.
         return current;
      }
      if (command.revision() == null || command.revision() != saved.revision()
          || !Objects.equals(command.gameId(), saved.gameId()))
      {
         throw ChatFeedback.foolTableChanged.rejection();
      }

      FoolGame game = saved.game();
      String gameId = saved.gameId();
      switch (action)
      {
         case "offer" ->
         {
            if (!peerOnline || (game != null && game.result() == null))
            {
               throw ChatFeedback.foolPlayersUnavailable.rejection();
            }
            offer = new Offer(UUID.randomUUID().toString(), seat, conversation);
         }
         case "accept", "decline", "withdraw" ->
         {
            if (offer == null || !peerOnline || !offer.id().equals(command.offerId())
                || ("withdraw".equals(action) != (offer.from() == seat)))
            {
               throw ChatFeedback.foolOfferUnavailable.rejection();
            }
            if ("accept".equals(action))
            {
               game = FoolGame.deal();
               gameId = UUID.randomUUID().toString();
            }
            offer = null;
         }
         case "play", "take", "done", "resign" ->
         {
            if (game == null || game.result() != null)
            {
               throw ChatFeedback.foolNoGame.rejection();
            }
            game = game.move(seat, action, command.card());
         }
         default -> throw ChatFeedback.foolUnknownAction.rejection();
      }

      Saved next = new Saved(gameId, saved.revision() + 1, game,
         seat == 0 ? command.requestId() : saved.firstRequest(),
         seat == 1 ? command.requestId() : saved.secondRequest());
      String json = JSON.writeValueAsString(next);
      store.transaction(() -> {
         store.saveFoolState(conversation.id(), json);
         if ("accept".equals(action))
         {
            store.gameStarted();
         }
         return null;
      });
      if (offer == null)
      {
         offers.remove(conversation.id());
      }
      else
      {
         offers.put(conversation.id(), offer);
      }
      return new Table(next, offer);
   }

   record Command(String requestId, String gameId, Long revision, String offerId, String card) {}
   /** Public metadata for one newly committed play; never retained in restored state. */
   record Play(String card, int seat, int bout) {}
   record Event(String type, String id, String requestId, String message, View data, ChatFeedback code, Play play) {}
   record View(int seat, boolean peerOnline, String offerId, Integer offerFrom, String gameId, long revision,
               FoolGame.View game) {}
   private record Offer(String id, int from, ConversationStore.Conversation conversation) {}
   private record Saved(String gameId, long revision, FoolGame game, String firstRequest, String secondRequest) {}

   record Table(Saved saved, Offer offer)
   {
      View view(int seat, boolean peerOnline)
      {
         return new View(seat, peerOnline, offer == null ? null : offer.id(), offer == null ? null : offer.from(),
            saved.gameId(), saved.revision(), saved.game() == null ? null : saved.game().view(seat));
      }
   }
}
