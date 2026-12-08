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

   @Test
   void reservesNumberedRussianNamesForNewClaimsAndHonorsExistingChoices() throws Exception
   {
      String database = directory.resolve("russian-names.sqlite").toString();
      var clock = new TestClock();
      try (var store = new ConversationStore(database))
      {
         var names = new SessionNames(store, clock);
         names.connect("legacy", null);
         store.transaction(() -> store.execute("""
            UPDATE session_names SET chosen_label = 'Гость 7', canonical_label = 'гость 7'
            WHERE participant_id = 'legacy'
            """));
         names.disconnect("legacy");
         names.cleanUp();
      }
      try (var store = new ConversationStore(database))
      {
         var names = new SessionNames(store, clock);
         var legacy = names.connect("legacy", null).participant();
         assertThat(legacy.label()).isEqualTo("Гость 7");
         assertThat(legacy.canChangeName()).isFalse();
         names.connect("newcomer", null);
         assertThat(names.rename("newcomer", " ГоСтЬ 42 ").message()).contains("reserved");
         assertThat(names.rename("newcomer", "Гос\u034Fть 7").feedback()).isEqualTo(ChatFeedback.nameRussianReserved);
         assertThat(names.rename("newcomer", "Гость \u200D7").feedback()).isEqualTo(ChatFeedback.nameRussianReserved);
         assertThat(names.rename("newcomer", "Гостья").message()).isNull();

         names.disconnect("legacy");
         names.cleanUp();
         clock.advance(Duration.ofHours(24));
         var renewed = names.connect("legacy", null).participant();
         assertThat(renewed.label()).isEqualTo(legacy.assignedLabel());
         assertThat(renewed.canChangeName()).isTrue();
         assertThat(names.rename("legacy", "Гость 7").message()).contains("reserved");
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

   @Test
   void changesWordingIndependentlyAndRejectsCombinedChangesAtomically() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var names = new SessionNames(store, new TestClock());
         assertThat(names.connect("alice", null).participant().russianWording()).isEqualTo("neutral");
         assertThat(names.wording("alice", "feminine").participant().canChangeName()).isTrue();
         assertThat(names.rename("alice", "Maya", "unknown").feedback()).isEqualTo(ChatFeedback.invalidPayload);
         assertThat(names.labels(List.of("alice")).getFirst()).satisfies(participant -> {
            assertThat(participant.canChangeName()).isTrue();
            assertThat(participant.russianWording()).isEqualTo("feminine");
         });
         assertThat(names.rename("alice", "Guest 2", "masculine").feedback()).isEqualTo(ChatFeedback.nameGuestReserved);
         assertThat(names.labels(List.of("alice")).getFirst().russianWording()).isEqualTo("feminine");
         assertThat(names.rename("alice", "Maya").participant().russianWording()).isEqualTo("feminine");
         assertThat(names.rename("alice", "Another", "masculine").feedback()).isEqualTo(ChatFeedback.nameLocked);
         assertThat(names.wording("alice", "neutral").participant()).satisfies(participant -> {
            assertThat(participant.label()).isEqualTo("Maya");
            assertThat(participant.canChangeName()).isFalse();
            assertThat(participant.russianWording()).isEqualTo("neutral");
         });
         for (String invalid : new String[] {null, "", "Feminine", " feminine", "other"})
         {
            assertThat(names.wording("alice", invalid).feedback()).isEqualTo(ChatFeedback.invalidPayload);
         }
         names.connect("bob", null);
         assertThat(names.rename("bob", "Саша", "masculine").participant().russianWording()).isEqualTo("masculine");
      }
   }

   @Test
   void restoresWordingAndExpiresUnnamedPreferencesAtTheExactDeadline() throws Exception
   {
      String database = directory.resolve("wording.sqlite").toString();
      var clock = new TestClock();
      try (var store = new ConversationStore(database))
      {
         var names = new SessionNames(store, clock);
         names.connect("named", null);
         names.connect("unnamed", null);
         names.rename("named", "Maya", "feminine");
         names.wording("unnamed", "masculine");
         names.cleanUp();
      }
      clock.advance(Duration.ofHours(23));
      try (var store = new ConversationStore(database))
      {
         var names = new SessionNames(store, clock);
         assertThat(names.labels(List.of("named")).getFirst().russianWording()).isEqualTo("feminine");
         assertThat(names.labels(List.of("unnamed")).getFirst().russianWording()).isEqualTo("masculine");
         clock.advance(Duration.ofHours(1));
         assertThat(names.labels(List.of("named", "unnamed")))
            .allSatisfy(participant -> assertThat(participant.russianWording()).isEqualTo("neutral"));
         assertThat(names.cleanUp()).extracting(SessionNames.Participant::id).containsExactlyInAnyOrder("named", "unnamed");
         assertThat(names.connect("unnamed", null).participant().russianWording()).isEqualTo("neutral");
         assertThat(names.connect("named", null).participant().canChangeName()).isTrue();
         assertThat(names.connect("fresh", null).participant().russianWording()).isEqualTo("neutral");
      }
   }

   @Test
   void migratesExistingSessionRowsToNeutralWithoutLosingTheirNameLock() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         store.transaction(() -> {
            store.execute("""
               CREATE TABLE session_names (
                  guest_number INTEGER PRIMARY KEY, participant_id TEXT NOT NULL UNIQUE, conversation_key TEXT,
                  chosen_label TEXT, canonical_label TEXT UNIQUE, offline_since INTEGER
               )
               """);
            store.execute("""
               INSERT INTO session_names (participant_id, chosen_label, canonical_label)
               VALUES ('legacy', 'Maya', 'maya')
               """);
            return null;
         });
         var names = new SessionNames(store, new TestClock());
         var participant = names.connect("legacy", null).participant();
         assertThat(participant.label()).isEqualTo("Maya");
         assertThat(participant.canChangeName()).isFalse();
         assertThat(participant.russianWording()).isEqualTo("neutral");
      }
   }

   @Test
   void rollsBackCombinedNameAndWordingWhenStorageFails() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var names = new SessionNames(store, new TestClock());
         names.connect("alice", null);
         store.transaction(() -> store.execute("""
            CREATE TRIGGER fail_wording BEFORE UPDATE OF russian_wording ON session_names
            BEGIN SELECT RAISE(ABORT, 'forced wording failure'); END
            """));
         assertThatThrownBy(() -> names.rename("alice", "Maya", "feminine"))
            .isInstanceOf(IllegalStateException.class);
         assertThat(names.labels(List.of("alice")).getFirst()).satisfies(participant -> {
            assertThat(participant.canChangeName()).isTrue();
            assertThat(participant.russianWording()).isEqualTo("neutral");
         });
      }
   }

   /** Checks that an upgraded database is safe to reopen repeatedly without resetting a saved form. */
   @Test
   void preservesMigratedPreferenceAcrossRepeatedRestarts() throws Exception
   {
      String database = directory.resolve("repeated-wording-migration.sqlite").toString();
      var clock = new TestClock();
      try (var store = new ConversationStore(database))
      {
         store.transaction(() -> {
            store.execute("""
               CREATE TABLE session_names (
                  guest_number INTEGER PRIMARY KEY, participant_id TEXT NOT NULL UNIQUE, conversation_key TEXT,
                  chosen_label TEXT, canonical_label TEXT UNIQUE, offline_since INTEGER
               )
               """);
            store.execute("""
               INSERT INTO session_names (participant_id, chosen_label, canonical_label)
               VALUES ('legacy', 'Саша', 'саша')
               """);
            return null;
         });
         var names = new SessionNames(store, clock);
         assertThat(names.connect("legacy", null).participant().russianWording()).isEqualTo("neutral");
         assertThat(names.wording("legacy", "feminine").feedback()).isNull();
         names.cleanUp();
      }
      for (int restart = 0; restart < 2; restart++)
      {
         clock.advance(Duration.ofHours(1));
         try (var store = new ConversationStore(database))
         {
            var names = new SessionNames(store, clock);
            assertThat(names.connect("legacy", null).participant()).satisfies(participant -> {
               assertThat(participant.label()).isEqualTo("Саша");
               assertThat(participant.canChangeName()).isFalse();
               assertThat(participant.russianWording()).isEqualTo("feminine");
            });
            assertThat(store.transaction(() -> store.query("PRAGMA table_info(session_names)",
               row -> row.getString("name")))).filteredOn("russian_wording"::equals).hasSize(1);
            names.cleanUp();
         }
      }
   }

   /** Checks that the offline timeout never expires preferences while their Sessions stay connected. */
   @Test
   void keepsNamedAndUnnamedWordingWhileOnlineBeyondTheOfflineLimit() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var clock = new TestClock();
         var names = new SessionNames(store, clock);
         names.connect("named", null);
         names.connect("unnamed", null);
         names.rename("named", "Maya", "feminine");
         names.wording("unnamed", "masculine");
         clock.advance(Duration.ofDays(3));
         assertThat(names.cleanUp()).isEmpty();
         assertThat(names.labels(List.of("named", "unnamed")))
            .extracting(SessionNames.Participant::russianWording).containsExactlyInAnyOrder("feminine", "masculine");
         assertThat(names.labels(List.of("named")).getFirst().canChangeName()).isFalse();
         assertThat(names.labels(List.of("unnamed")).getFirst().canChangeName()).isTrue();

         names.disconnect("unnamed");
         names.cleanUp();
         clock.advance(Duration.ofHours(23));
         assertThat(names.connect("unnamed", null).participant().russianWording()).isEqualTo("masculine");
         clock.advance(Duration.ofDays(2));
         assertThat(names.cleanUp()).isEmpty();
         assertThat(names.labels(List.of("unnamed")).getFirst().russianWording()).isEqualTo("masculine");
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
