package dev.localchat;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FoolTablesTest
{
   @TempDir
   Path directory;

   @Test
   void restoresBothSeatsMidBoutAndKeepsTheResultAfterADeclinedRematch() throws Exception
   {
      String database = directory.resolve("game.sqlite").toString();
      String id;
      FoolTables.View first;
      FoolTables.View second;
      FoolTables.Command stale;
      try (var store = new ConversationStore(database))
      {
         var conversation = store.transaction(() -> store.create("alex", "Alex", "sasha", "Sasha"));
         id = conversation.id();
         var tables = new FoolTables(store);
         var idle = tables.current(id);
         var offered = tables.change(conversation, idle, 0, true, "offer", command(idle, 0, "invite"));
         var deal = tables.change(conversation, offered, 1, true, "accept", command(offered, 1, "accept"));
         int attacker = deal.view(0, true).game().attacker();
         var turn = deal.view(attacker, true);
         String card = turn.game().legalCards().getFirst();
         var lead = new FoolTables.Command("lead", turn.gameId(), turn.revision(), null, card);
         stale = command(deal, 1 - attacker, "old-take");
         var played = tables.change(conversation, deal, attacker, true, "play", lead);
         first = played.view(0, true);
         second = played.view(1, true);
         assertThat(first.revision()).isEqualTo(turn.revision() + 1);
         assertThat(first.game().hand()).doesNotContainAnyElementsOf(second.game().hand());
         assertThat(first.game().table()).containsExactly(new FoolGame.Pair(card, null));
      }
      try (var store = new ConversationStore(database))
      {
         var conversation = store.transaction(() -> store.open(id));
         var tables = new FoolTables(store);
         var restored = tables.current(id);
         assertThat(restored.view(0, true)).isEqualTo(first);
         assertThat(restored.view(1, true)).isEqualTo(second);
         int defender = first.game().actor();
         assertThatThrownBy(() -> tables.change(conversation, restored, defender, true, "take", stale))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("table has changed");
         var ended = tables.change(conversation, restored, 0, true, "resign", command(restored, 0, "resign"));
         var rematch = tables.change(conversation, ended, 1, true, "offer", command(ended, 1, "rematch"));
         tables.change(conversation, rematch, 0, true, "decline", command(rematch, 0, "decline"));
      }
      try (var store = new ConversationStore(database))
      {
         var saved = new FoolTables(store).current(id).view(1, true);
         assertThat(saved.gameId()).isEqualTo(first.gameId());
         assertThat(saved.revision()).isEqualTo(first.revision() + 3);
         assertThat(saved.game().result()).isEqualTo(new FoolGame.Result(1, "resign"));
         assertThat(saved.offerId()).isNull();
      }
   }

   private static FoolTables.Command command(FoolTables.Table table, int seat, String request)
   {
      var view = table.view(seat, true);
      return new FoolTables.Command(request, view.gameId(), view.revision(), view.offerId(), null);
   }
}
