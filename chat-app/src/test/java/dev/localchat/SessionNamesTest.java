package dev.localchat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionNamesTest
{
   @TempDir
   Path directory;

   /** Checks that name reservations and locks survive restart and expire at the exact offline deadline. */
   @Test
   void preservesTheNameAndLockAcrossRestartAndExpiresAtTheOfflineDeadline() throws Exception
   {
      String database = directory.resolve("session-names.sqlite").toString();
      var clock = new TestClock();
      SessionNames.Participant original;
      try (var store = new ConversationStore(database))
      {
         var names = new SessionNames(store, clock);
         original = names.connect("alice", null).participant();
         assertThat(names.rename("alice", "Maya").participant().label()).isEqualTo("Maya");
         names.disconnect("alice");
         names.cleanUp();
      }

      clock.advance(Duration.ofHours(23));
      try (var store = new ConversationStore(database))
      {
         var names = new SessionNames(store, clock);
         var resumed = names.connect("alice", null).participant();
         assertThat(resumed.id()).isEqualTo(original.id());
         assertThat(resumed.label()).isEqualTo("Maya");
         assertThat(resumed.canChangeName()).isFalse();
         names.disconnect("alice");

         names.connect("bob", null);
         clock.advance(Duration.ofHours(24).minusMillis(1));
         assertThat(names.rename("bob", "mAya").message()).isNotBlank();
         clock.advance(Duration.ofMillis(1));
         assertThat(names.labels(List.of(original.id()))).singleElement()
            .satisfies(expired -> assertThat(expired.label()).isEqualTo(original.label()));
         assertThat(names.cleanUp()).anySatisfy(expired -> {
            assertThat(expired.id()).isEqualTo(original.id());
            assertThat(expired.label()).isEqualTo(original.label());
         });
         assertThat(names.rename("bob", "mAya").participant().label()).isEqualTo("mAya");

         var fresh = names.connect("alice", null).participant();
         assertThat(fresh.id()).isEqualTo(original.id());
         assertThat(fresh.label()).isEqualTo(original.label());
         assertThat(fresh.canChangeName()).isTrue();
         assertThat(names.rename("alice", "Jordan").participant().label()).isEqualTo("Jordan");
      }
   }

   /** Checks that competing claims for case variants yield exactly one reservation. */
   @Test
   void makesExactlyOneConcurrentCaseInsensitiveClaim() throws Exception
   {
      try (var store = new ConversationStore(":memory:"); var workers = Executors.newFixedThreadPool(2))
      {
         var names = new SessionNames(store, Clock.systemUTC());
         names.connect("alice", null);
         names.connect("bob", null);
         var start = new CountDownLatch(1);
         var alice = workers.submit(() -> {
            start.await();
            return names.rename("alice", "Élodie");
         });
         var bob = workers.submit(() -> {
            start.await();
            return names.rename("bob", "éLODIE");
         });
         start.countDown();
         var first = alice.get(5, TimeUnit.SECONDS);
         var second = bob.get(5, TimeUnit.SECONDS);
         assertThat(first.participant().canChangeName()).isNotEqualTo(second.participant().canChangeName());
      }
   }

   /** Checks that a failed Conversation connect does not extend a name reservation. */
   @Test
   void failedConversationConnectLeavesTheNameExpiryDeadlineIntact() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var clock = new TestClock();
         var names = new SessionNames(store, clock);
         var conversations = new Conversations(store, null, clock);
         String id = SessionNames.participantId("alice");
         var original = names.connect(id, "alice").participant();
         assertThat(names.rename(id, "Maya").message()).isNull();
         names.disconnect(id);
         names.cleanUp();

         store.transaction(() -> store.execute("""
            CREATE TRIGGER fail_connect BEFORE UPDATE ON server_checkpoint
            BEGIN SELECT RAISE(ABORT, 'forced reconnect failure'); END
            """));
         clock.advance(Duration.ofHours(23));
         assertThatThrownBy(() -> conversations.connect("attempt", "alice", id, names))
            .isInstanceOf(IllegalStateException.class);
         assertThat(names.labels(List.of(id)).getFirst().label()).isEqualTo("Maya");
         clock.advance(Duration.ofHours(1));
         assertThat(names.labels(List.of(id)).getFirst().label()).isEqualTo(original.label());
      }
   }

   /** Checks Unicode case folding and name validation against both legacy and new claims. */
   @Test
   void appliesUnicodeNameRulesToExistingReservationsAndNewClaims() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var names = new SessionNames(store, Clock.systemUTC());
         names.connect("legacy-german", null);
         names.connect("legacy-turkish", null);
         store.transaction(() -> {
            store.execute("UPDATE session_names SET chosen_label = 'Straße', canonical_label = 'straße' WHERE participant_id = 'legacy-german'");
            store.execute("UPDATE session_names SET chosen_label = 'İpek', canonical_label = 'ipek' WHERE participant_id = 'legacy-turkish'");
            return null;
         });

         names.connect("alice", null);
         assertThat(names.rename("alice", "STRASSE").message()).contains("already in use");
         assertThat(names.rename("alice", "Gue\u200Bst 2").message()).contains("Guest");
         assertThat(names.rename("alice", "\u3164\u2800").message()).contains("visible text");
         assertThat(names.rename("alice", "Ipek").message()).isNull();
         names.connect("bob", null);
         assertThat(names.rename("bob", "i\u0307pek").message()).contains("already in use");
         assertThat(names.rename("bob", "ıpek").message()).isNull();
      }
   }

   /** Checks that migration preserves assigned Guest labels for existing Conversation members. */
   @Test
   void preservesAssignedNamesFromExistingConversationsOnUpgrade() throws Exception
   {
      String database = directory.resolve("legacy.sqlite").toString();
      try (var store = new ConversationStore(database))
      {
         store.transaction(() -> store.create("alice", "Guest 12", "bob", "Guest 3"));
      }
      try (var store = new ConversationStore(database))
      {
         var names = new SessionNames(store, Clock.systemUTC());
         var newcomer = names.connect("newcomer", null).participant();
         assertThat(newcomer.label()).isNotIn("Guest 12", "Guest 3");
         var alice = names.connect(SessionNames.participantId("alice"), "alice").participant();
         var bob = names.connect(SessionNames.participantId("bob"), "bob").participant();
         assertThat(alice.label()).isEqualTo("Guest 12");
         assertThat(bob.label()).isEqualTo("Guest 3");
      }
   }

   private static final class TestClock extends Clock
   {
      private Instant now = Instant.parse("2026-01-01T12:00:00Z");

      /** Moves the test clock forward by the supplied duration. */
      void advance(Duration elapsed)
      {
         now = now.plus(elapsed);
      }

      /** Returns UTC as the test clock's time zone. */
      @Override
      public ZoneId getZone()
      {
         return ZoneOffset.UTC;
      }

      /** Returns a fixed clock at the current test instant in the supplied zone. */
      @Override
      public Clock withZone(ZoneId zone)
      {
         return Clock.fixed(now, zone);
      }

      /** Returns the current instant on the manually controlled clock. */
      @Override
      public Instant instant()
      {
         return now;
      }
   }
}
