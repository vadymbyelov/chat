package dev.localchat;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminTotalsStoreTest
{
   @TempDir
   Path directory;

   @Test
   void totalsAndTheirStartTimeSurviveConversationCleanupAndRestart() throws Exception
   {
      String database = directory.resolve("totals.sqlite").toString();
      ConversationStore.Totals original;
      try (var store = new ConversationStore(database))
      {
         var initial = store.transaction(store::adminCounts).totals();
         assertThat(initial.games()).isZero();
         assertThat(initial.invitationsSent()).isZero();
         assertThat(initial.invitationsAccepted()).isZero();
         assertThat(Instant.parse(initial.since())).isBeforeOrEqualTo(Instant.now());
         var conversation = store.transaction(() -> {
            store.invitationSent();
            store.invitationSent();
            store.invitationAccepted();
            store.gameStarted();
            store.gameStarted();
            return store.create("first", "First", "second", "Second");
         });
         original = store.transaction(store::adminCounts).totals();
         assertThat(original).isEqualTo(new ConversationStore.Totals(2, 2, 1, initial.since()));
         store.transaction(() -> {
            var ended = store.close(conversation, "first", System.currentTimeMillis());
            store.acknowledge(ended, "second");
            return null;
         });
         assertThat(store.transaction(store::adminCounts).openConversations()).isZero();
         assertThat(store.transaction(store::adminCounts).totals()).isEqualTo(original);
      }
      try (var store = new ConversationStore(database))
      {
         assertThat(store.transaction(store::adminCounts).totals()).isEqualTo(original);
      }
   }

   @Test
   void eventCountersRollBackTogetherWithTheAssociatedData() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var original = store.transaction(store::adminCounts).totals();
         assertThatThrownBy(() -> store.transaction(() -> {
            store.invitationSent();
            store.invitationAccepted();
            store.gameStarted();
            store.create("first", "First", "second", "Second");
            throw new IllegalStateException("forced failure");
         })).isInstanceOf(IllegalStateException.class).hasMessage("forced failure");
         assertThat(store.transaction(store::adminCounts).totals()).isEqualTo(original);
         assertThat(store.transaction(store::adminCounts).openConversations()).isZero();
      }
   }

   @Test
   void initializesLegacyDatabaseWithoutInventingHistoricalTotals() throws Exception
   {
      String database = directory.resolve("legacy.sqlite").toString();
      try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
           var sql = connection.createStatement())
      {
         sql.execute("""
            CREATE TABLE conversations (
               id TEXT PRIMARY KEY, first_key TEXT NOT NULL, first_label TEXT NOT NULL,
               second_key TEXT NOT NULL, second_label TEXT NOT NULL, offline_since INTEGER
            )
            """);
         sql.execute("INSERT INTO conversations VALUES ('old', 'first', 'First', 'second', 'Second', NULL)");
      }
      ConversationStore.Totals initial;
      try (var store = new ConversationStore(database))
      {
         var counts = store.transaction(store::adminCounts);
         assertThat(counts.openConversations()).isEqualTo(1);
         initial = counts.totals();
         assertThat(initial).isEqualTo(new ConversationStore.Totals(0, 0, 0, initial.since()));
      }
      try (var store = new ConversationStore(database))
      {
         assertThat(store.transaction(store::adminCounts).totals()).isEqualTo(initial);
      }
   }
}
