package dev.localchat;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
final class SessionNames
{
   static final long OFFLINE_LIMIT = Duration.ofHours(24).toMillis();
   private static final String VISIBLE_LABELS = """
      SELECT guest_number, participant_id, conversation_key,
         CASE WHEN offline_since <= ? THEN NULL ELSE chosen_label END AS chosen_label,
         CASE WHEN offline_since <= ? THEN 'neutral' ELSE russian_wording END AS russian_wording
      FROM session_names WHERE
      """;

   private final ConversationStore store;
   private final Clock clock;
   private final Map<String, Long> pendingDisconnects = new LinkedHashMap<>();

   /** Creates the Session name service using the system UTC clock. */
   @Autowired
   SessionNames(ConversationStore store)
   {
      this(store, Clock.systemUTC());
   }

   /** Initializes name storage and restores reservation deadlines using the supplied clock. */
   SessionNames(ConversationStore store, Clock clock)
   {
      this.store = store;
      this.clock = clock;
      long now = clock.millis();
      store.transaction(() -> {
         store.execute("""
            CREATE TABLE IF NOT EXISTS session_names (
               guest_number INTEGER PRIMARY KEY, participant_id TEXT NOT NULL UNIQUE, conversation_key TEXT,
               chosen_label TEXT, canonical_label TEXT UNIQUE, offline_since INTEGER,
               russian_wording TEXT NOT NULL DEFAULT 'neutral'
            )
            """);
         if (!store.query("PRAGMA table_info(session_names)", row -> row.getString("name")).contains("russian_wording"))
         {
            store.execute("ALTER TABLE session_names ADD COLUMN russian_wording TEXT NOT NULL DEFAULT 'neutral'");
         }
         store.execute("""
            CREATE INDEX IF NOT EXISTS session_names_offline
            ON session_names (offline_since) WHERE chosen_label IS NOT NULL
            """);
         store.execute("""
            CREATE TABLE IF NOT EXISTS session_name_checkpoint (
               id INTEGER PRIMARY KEY CHECK(id = 1), seen_at INTEGER NOT NULL
            )
            """);
         if (store.query("SELECT id FROM session_name_checkpoint", row -> row.getInt(1)).isEmpty())
         {
            migrateConversationGuests(now);
         }
         store.execute("""
            UPDATE session_names SET offline_since = COALESCE((SELECT seen_at FROM session_name_checkpoint), ?)
            WHERE offline_since IS NULL
            """, now);
         expire(now);
         checkpoint(now);
         return null;
      });
   }

   /** Preserves legacy Guest labels where possible and allocates unique replacements for collisions. */
   private void migrateConversationGuests(long now) throws SQLException
   {
      List<LegacyGuest> guests = store.query("""
         SELECT first_key AS participant_key, first_label AS label FROM conversations
         UNION
         SELECT second_key AS participant_key, second_label AS label FROM conversations
         ORDER BY participant_key, label
         """, row -> new LegacyGuest(row.getString("participant_key"), guestNumber(row.getString("label"))));
      long lastNumber = guests.stream().mapToLong(LegacyGuest::number).max().orElse(0);
      var assigned = new HashSet<Long>();
      for (LegacyGuest guest : guests)
      {
         long number = guest.number();
         // Previous server restarts could assign the same Guest number to different Participants.
         if (number == 0 || !assigned.add(number))
         {
            number = ++lastNumber;
         }
         store.execute("""
            INSERT INTO session_names (guest_number, participant_id, conversation_key, offline_since)
            VALUES (?, ?, ?, ?) ON CONFLICT(participant_id) DO NOTHING
            """, number, participantId(guest.key()), guest.key(), now);
      }
   }

   /** Extracts a positive Guest number from a legacy label, or returns zero. */
   private static long guestNumber(String label)
   {
      if (!label.startsWith("Guest "))
      {
         return 0;
      }
      try
      {
         return Math.max(0, Integer.parseInt(label.substring(6)));
      }
      catch (NumberFormatException invalid)
      {
         return 0;
      }
   }

   /** Derives a stable public Participant ID from the internal key. */
   static String participantId(String key)
   {
      return UUID.nameUUIDFromBytes(("local-chat-participant:" + key).getBytes(StandardCharsets.UTF_8)).toString();
   }

   /** Resumes or creates a name Session without a Conversation registration step. */
   Connected connect(String id, String key)
   {
      return connect(id, key, () -> null);
   }

   /** Registers the online Session and any Conversation presence in one transaction. */
   synchronized Connected connect(String id, String key, ConversationStore.Work<Void> registerConversation)
   {
      long now = clock.millis();
      Connected connected = store.transaction(() -> {
         recordDisconnects();
         List<Participant> expired = expire(now);
         store.execute("""
            INSERT INTO session_names (participant_id, conversation_key) VALUES (?, ?)
            ON CONFLICT(participant_id) DO UPDATE SET offline_since = NULL
            """, id, key);
         checkpoint(now);
         registerConversation.run();
         return new Connected(find(store, id), expired);
      });
      pendingDisconnects.clear();
      return connected;
   }

   /** Queues the Participant's original disconnect time for persistence. */
   synchronized void disconnect(String id)
   {
      pendingDisconnects.putIfAbsent(id, clock.millis());
   }

   /** Validates and reserves an available display name for an eligible online Session. */
   Rename rename(String id, String value)
   {
      return rename(id, value, null);
   }

   /** Reserves a name and optional wording preference atomically. Omission keeps the existing preference. */
   synchronized Rename rename(String id, String value, String russianWording)
   {
      long now = clock.millis();
      Rename result = store.transaction(() -> {
         recordDisconnects();
         List<Participant> expired = expire(now);
         checkpoint(now);
         Participant participant = find(store, id);
         if (russianWording != null && !validWording(russianWording))
         {
            return new Rename(participant, ChatFeedback.invalidPayload, expired);
         }
         if (participant == null || !participant.canChangeName())
         {
            return new Rename(participant, ChatFeedback.nameLocked, expired);
         }
         String name = value == null ? "" : ChatSessions.trimMessage(value);
         String canonical = canonicalName(name);
         String visibleName = canonical.replaceAll("[\\p{Cf}\\u034F]", "");
         if (visibleName.contains("guest"))
         {
            return new Rename(participant, ChatFeedback.nameGuestReserved, expired);
         }
         if (visibleName.matches("гость [0-9]+"))
         {
            return new Rename(participant, ChatFeedback.nameRussianReserved, expired);
         }
         if (name.isEmpty() || name.codePointCount(0, name.length()) > 24)
         {
            return new Rename(participant, ChatFeedback.nameLength, expired);
         }
         if (name.codePoints().anyMatch(SessionNames::disallowedCharacter)
             || name.codePoints().noneMatch(SessionNames::visibleCharacter))
         {
            return new Rename(participant, ChatFeedback.nameInvisible, expired);
         }
         // Existing reservations may use the earlier, single-code-point comparison key.
         List<String> reserved = store.query("SELECT chosen_label FROM session_names WHERE chosen_label IS NOT NULL",
            row -> row.getString(1));
         if (reserved.stream().anyMatch(label -> canonical.equals(canonicalName(label))))
         {
            return new Rename(participant, ChatFeedback.nameTaken, expired);
         }
         // Old keys never contain NUL. Keep existing reservations and isolate keys made with the new folding.
         String claimKey = "\0" + canonical;
         // Keep the claim check and update inside one transaction on the shared database connection.
         int changed = store.execute("""
            UPDATE session_names SET chosen_label = ?, canonical_label = ?, russian_wording = ?
            WHERE participant_id = ? AND offline_since IS NULL
              AND NOT EXISTS (SELECT 1 FROM session_names WHERE canonical_label = ?)
            """, name, claimKey, russianWording == null ? participant.russianWording() : russianWording, id, claimKey);
         if (changed == 0)
         {
            return new Rename(participant, ChatFeedback.nameTaken, expired);
         }
         return new Rename(find(store, id), null, expired);
      });
      pendingDisconnects.clear();
      return result;
   }

   /** Changes wording independently of name eligibility, preserving name and rename lock. */
   synchronized Rename wording(String id, String russianWording)
   {
      long now = clock.millis();
      Rename result = store.transaction(() -> {
         recordDisconnects();
         List<Participant> expired = expire(now);
         checkpoint(now);
         Participant participant = find(store, id);
         if (participant == null || !validWording(russianWording))
         {
            return new Rename(participant, ChatFeedback.invalidPayload, expired);
         }
         int changed = store.execute("""
            UPDATE session_names SET russian_wording = ? WHERE participant_id = ? AND offline_since IS NULL
            """, russianWording, id);
         return new Rename(find(store, id), changed == 0 ? ChatFeedback.invalidPayload : null, expired);
      });
      pendingDisconnects.clear();
      return result;
   }

   /** Accepts explicit grammatical forms only; never infers them from a display name. */
   private static boolean validWording(String value)
   {
      return "neutral".equals(value) || "masculine".equals(value) || "feminine".equals(value);
   }

   /** Persists pending disconnects and releases expired reservations. */
   synchronized List<Participant> cleanUp()
   {
      long now = clock.millis();
      List<Participant> expired = store.transaction(() -> {
         recordDisconnects();
         List<Participant> changes = expire(now);
         checkpoint(now);
         return changes;
      });
      pendingDisconnects.clear();
      return expired;
   }

   /** Returns the requested Participants with labels resolved at the current time. */
   List<Participant> labels(List<String> ids)
   {
      if (ids.isEmpty())
      {
         return List.of();
      }
      String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
      var parameters = new ArrayList<Object>(ids.size() + 2);
      parameters.add(clock.millis() - OFFLINE_LIMIT);
      parameters.add(parameters.getFirst());
      parameters.addAll(ids);
      return store.transaction(() -> store.query(VISIBLE_LABELS + " participant_id IN (" + placeholders + ")",
         SessionNames::participant, parameters.toArray()));
   }

   /** Writes the queued offline timestamps without extending existing deadlines. */
   private void recordDisconnects() throws SQLException
   {
      for (var disconnect : pendingDisconnects.entrySet())
      {
         store.execute("UPDATE session_names SET offline_since = ? WHERE participant_id = ? AND offline_since IS NULL",
            disconnect.getValue(), disconnect.getKey());
      }
   }

   /** Clears expired chosen names and returns the affected fallback identities. */
   private List<Participant> expire(long now) throws SQLException
   {
      return store.query("""
         UPDATE session_names SET chosen_label = NULL, canonical_label = NULL, russian_wording = 'neutral'
         WHERE (chosen_label IS NOT NULL OR russian_wording <> 'neutral') AND offline_since <= ?
         RETURNING guest_number, participant_id, conversation_key, chosen_label, russian_wording
         """, SessionNames::participant, now - OFFLINE_LIMIT);
   }

   /** Records the latest Session presence timestamp for restart recovery. */
   private void checkpoint(long now) throws SQLException
   {
      store.execute("""
         INSERT INTO session_name_checkpoint (id, seen_at) VALUES (1, ?)
         ON CONFLICT (id) DO UPDATE SET seen_at = excluded.seen_at
         """, now);
   }

   /** Reads the stored Participant state without applying an expiry cutoff. */
   static Participant find(ConversationStore store, String id) throws SQLException
   {
      List<Participant> rows = store.query("SELECT * FROM session_names WHERE participant_id = ?",
         SessionNames::participant, id);
      return rows.isEmpty() ? null : rows.getFirst();
   }

   /** Reads the Participant state with any expired name replaced by its Guest fallback. */
   static Participant visibleParticipant(ConversationStore store, String id, long now) throws SQLException
   {
      List<Participant> rows = store.query(VISIBLE_LABELS + " participant_id = ?",
         SessionNames::participant, now - OFFLINE_LIMIT, now - OFFLINE_LIMIT, id);
      return rows.isEmpty() ? null : rows.getFirst();
   }

   /** Maps a Session database row to a Participant and its assigned Guest label. */
   private static Participant participant(ResultSet row) throws SQLException
   {
      return new Participant(row.getString("participant_id"), row.getString("conversation_key"),
         "Guest " + row.getLong("guest_number"),
         row.getString("chosen_label"), row.getString("russian_wording"));
   }

   /** Normalizes and folds a display name for case-insensitive comparison. */
   private static String canonicalName(String name)
   {
      StringBuilder folded = new StringBuilder();
      Normalizer.normalize(name, Normalizer.Form.NFC).codePoints().forEach(character -> {
         // Default case folding keeps the Turkish dotless i distinct from ASCII I/i.
         String scalar = Character.toString(character);
         folded.append(character == 0x0131 ? scalar : scalar.toLowerCase(Locale.ROOT)
            .toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT));
      });
      return Normalizer.normalize(folded, Normalizer.Form.NFC);
   }

   /** Tests for control or invisible formatting characters disallowed in names. */
   private static boolean disallowedCharacter(int character)
   {
      return Character.isISOControl(character) || Character.getType(character) == Character.SURROGATE
         || character == 0x061C || character == 0x200E || character == 0x200F
         || character == 0x00AD || character == 0x200B || character == 0x2060 || character == 0xFEFF
         || (character >= 0x202A && character <= 0x202E) || (character >= 0x2066 && character <= 0x206F);
   }

   /** Tests whether a character can supply visible content to a display name. */
   private static boolean visibleCharacter(int character)
   {
      return !Character.isSpaceChar(character) && character != 0x115F && character != 0x1160
         && character != 0x2800 && character != 0x3164 && character != 0xFFA0 && switch (Character.getType(character))
      {
         case Character.FORMAT, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK,
              Character.COMBINING_SPACING_MARK -> false;
         default -> true;
      };
   }

   record Participant(String id, String conversationKey, String assignedLabel, String chosenLabel, String russianWording)
   {
      Participant(String id, String conversationKey, String assignedLabel, String chosenLabel)
      {
         this(id, conversationKey, assignedLabel, chosenLabel, "neutral");
      }

      /** Returns the chosen name or the assigned Guest label. */
      String label()
      {
         return chosenLabel == null ? assignedLabel : chosenLabel;
      }

      /** Tests whether the Session still has a display-name change available. */
      boolean canChangeName()
      {
         return chosenLabel == null;
      }
   }

   record Connected(Participant participant, List<Participant> expired) {}
   record Rename(Participant participant, ChatFeedback feedback, List<Participant> expired)
   {
      String message()
      {
         return feedback == null ? null : feedback.english;
      }
   }
   private record LegacyGuest(String key, long number) {}
}
