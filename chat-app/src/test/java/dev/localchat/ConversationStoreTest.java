package dev.localchat;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversationStoreTest
{
   private static final long START = Instant.parse("2026-01-01T12:00:00Z").toEpochMilli();

   @TempDir
   Path directory;

   /** Checks that a Java error rolls back SQLite changes made by the transaction. */
   @Test
   void rollsBackWhenWorkThrowsAnError() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         assertThatThrownBy(() -> store.transaction(() -> {
            store.create("alice", "Alice", "bob", "Bob");
            throw new AssertionError("forced transaction failure");
         })).isInstanceOf(AssertionError.class).hasMessage("forced transaction failure");
         assertThat(store.transaction(() -> store.openFor("alice"))).isNull();
      }
   }

   /** Checks that reopening SQLite preserves Room label proofs and keeps them Room-specific. */
   @Test
   void roomLabelProofsSurviveRestartAndStayBoundToTheOriginalRoom() throws Exception
   {
      String database = directory.resolve("label-proofs.sqlite").toString();
      String participant = SessionNames.participantId("alice");
      String proof;
      try (var store = new ConversationStore(database))
      {
         proof = new RoomLabelProofs(store).issue("general", participant);
      }
      try (var store = new ConversationStore(database))
      {
         var proofs = new RoomLabelProofs(store);
         assertThat(proofs.participant("general", proof)).isEqualTo(participant);
         assertThat(proofs.participant("java", proof)).isNull();
      }
   }

   /** Checks that a failed close is atomic and a successful close removes only the target transcript. */
   @Test
   void rollsBackAFailedCloseThenDeletesOnlyTheTargetTranscript() throws Exception
   {
      Path database = directory.resolve("cleanup.sqlite");
      try (var store = new ConversationStore(database.toString()))
      {
         var target = store.transaction(() -> store.create("alice", "Alice", "bob", "Bob"));
         var other = store.transaction(() -> store.create("carol", "Carol", "dave", "Dave"));
         store.transaction(() -> {
            var original = store.append(target, "alice", "1", "target message", START);
            var retry = store.append(target, "alice", "1", "retry", START + 1);
            assertThat(original.inserted()).isTrue();
            assertThat(retry.inserted()).isFalse();
            assertThat(retry.line()).isEqualTo(original.line());
            store.append(other, "carol", "1", "unrelated message", START);
            store.saveFoolState(target.id(), "active deal");
            store.saveFoolState(other.id(), "previous result");
            return null;
         });

         execute(database, """
            CREATE TRIGGER fail_close BEFORE DELETE ON conversations
            WHEN OLD.id = '%s' BEGIN SELECT RAISE(ABORT, 'forced close failure'); END
            """.formatted(target.id()));
         assertThatThrownBy(() -> store.transaction(() -> store.close(target, "alice", START)))
            .isInstanceOf(IllegalStateException.class).hasCauseInstanceOf(SQLException.class);
         assertThat(store.transaction(() -> store.open(target.id()))).isEqualTo(target);
         assertThat(store.transaction(() -> store.ended(target.id()))).isNull();
         assertThat(store.transaction(() -> store.foolState(target.id()))).isEqualTo("active deal");
         assertThat(store.transaction(() -> store.transcript(target.id())))
            .extracting(ConversationStore.ChatLine::text).containsExactly("target message");

         execute(database, "DROP TRIGGER fail_close");
         var end = store.transaction(() -> store.close(target, "alice", START));
         assertThat(end.owesAck("alice")).isFalse();
         assertThat(end.owesAck("bob")).isTrue();
         assertThat(store.transaction(() -> store.foolState(target.id()))).isNull();
         assertThat(store.transaction(() -> store.foolState(other.id()))).isEqualTo("previous result");
         assertThat(store.transaction(() -> store.transcript(target.id()))).isEmpty();
         assertThat(store.transaction(() -> store.transcript(other.id())))
            .extracting(ConversationStore.ChatLine::text).containsExactly("unrelated message");
      }
   }

   /** Checks that restart recovery preserves Conversation and end-notice deadlines. */
   @Test
   void resumesPersistedStateAndAppliesTheOriginalDeadlinesAfterRestart() throws Exception
   {
      String database = directory.resolve("restart.sqlite").toString();
      String offlineId;
      String aliveId;
      long checkpoint = START + 12_000;
      try (var store = new ConversationStore(database))
      {
         var offline = store.transaction(() -> store.create("alice", "Alice", "bob", "Bob"));
         var alive = store.transaction(() -> store.create("carol", "Carol", "dave", "Dave"));
         offlineId = offline.id();
         aliveId = alive.id();
         store.transaction(() -> {
            store.append(offline, "alice", "1", "remove on timeout", START);
            store.append(alive, "carol", "1", "survives restart", START);
            store.saveFoolState(offlineId, "outdated move");
            store.saveFoolState(offlineId, "latest move");
            store.offline(offlineId, START);
            store.checkpoint(checkpoint);
            return null;
         });
      }

      long deadline = START + ConversationStore.OFFLINE_LIMIT;
      long expiry = deadline + ConversationStore.NOTICE_LIMIT;
      try (var store = new ConversationStore(database))
      {
         new Conversations(store, null, Clock.fixed(Instant.ofEpochMilli(deadline - 1), ZoneOffset.UTC));
         assertThat(store.transaction(() -> store.open(offlineId))).isNotNull();
         assertThat(store.transaction(() -> store.foolState(offlineId))).isEqualTo("latest move");
         assertThat(store.transaction(() -> store.transcript(aliveId)))
            .extracting(ConversationStore.ChatLine::text).containsExactly("survives restart");
         store.transaction(() -> {
            store.sweep(deadline);
            return null;
         });
         assertThat(store.transaction(() -> store.transcript(offlineId))).isEmpty();
         assertThat(store.transaction(() -> store.open(offlineId))).isNull();
         assertThat(store.transaction(() -> store.foolState(offlineId))).isNull();
         var end = store.transaction(() -> store.ended(offlineId));
         assertThat(end.expiresAt()).isEqualTo(expiry);
         assertThat(end.automatic()).isTrue();
         assertThat(end.owesAck("alice")).isTrue();
         assertThat(end.owesAck("bob")).isTrue();

         store.transaction(() -> {
            store.acknowledge(end, "alice");
            store.sweep(checkpoint + ConversationStore.OFFLINE_LIMIT - 1);
            return null;
         });
         assertThat(store.transaction(() -> store.notices("alice"))).isEmpty();
         assertThat(store.transaction(() -> store.notices("bob"))).hasSize(1);
         assertThat(store.transaction(() -> store.open(aliveId))).isNotNull();
         store.transaction(() -> {
            store.sweep(checkpoint + ConversationStore.OFFLINE_LIMIT);
            store.sweep(expiry - 1);
            return null;
         });
         assertThat(store.transaction(() -> store.open(aliveId))).isNull();
         assertThat(store.transaction(() -> store.notices("bob"))).hasSize(1);
      }

      try (var store = new ConversationStore(database))
      {
         new Conversations(store, null, Clock.fixed(Instant.ofEpochMilli(expiry), ZoneOffset.UTC));
         assertThat(store.transaction(() -> store.ended(offlineId))).isNull();
         assertThat(store.transaction(() -> store.ended(aliveId))).isNotNull();
      }
   }

   /** Executes test setup SQL through a separate SQLite connection. */
   private static void execute(Path database, String sql) throws SQLException
   {
      try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
           var statement = connection.createStatement())
      {
         statement.execute(sql);
      }
   }
}
