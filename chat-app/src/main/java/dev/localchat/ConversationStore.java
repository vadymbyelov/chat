package dev.localchat;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class ConversationStore implements AutoCloseable
{
   static final long OFFLINE_LIMIT = Duration.ofHours(24).toMillis();
   static final long NOTICE_LIMIT = Duration.ofDays(7).toMillis();

   private final Connection connection;
   private final FileChannel lockFile;
   private final FileLock lock;

   /** Opens and initializes a SQLite database, taking an exclusive lock for a file-backed store. */
   ConversationStore(@Value("${chat.conversations.database}") String database) throws IOException, SQLException
   {
      if (":memory:".equals(database))
      {
         lockFile = null;
         lock = null;
      }
      else
      {
         Path path = Path.of(database).toAbsolutePath().normalize();
         Files.createDirectories(path.getParent());
         // Database aliases must share the lock used by the server and offline recovery.
         path = Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ? path.toRealPath()
            : path.getParent().toRealPath().resolve(path.getFileName());
         // Presence is managed by one server process per database, including between transactions.
         lockFile = FileChannel.open(path.resolveSibling(path.getFileName() + ".lock"),
            StandardOpenOption.CREATE, StandardOpenOption.WRITE);
         try
         {
            lock = lockFile.tryLock();
            if (lock == null)
            {
               throw new IOException("The conversation database is already in use: " + path);
            }
         }
         catch (IOException | RuntimeException failure)
         {
            lockFile.close();
            throw failure;
         }
         database = path.toString();
      }

      try
      {
         connection = DriverManager.getConnection("jdbc:sqlite:" + database);
         try
         {
            initialize();
         }
         catch (SQLException failure)
         {
            connection.close();
            throw failure;
         }
      }
      catch (SQLException failure)
      {
         closeLock();
         throw failure;
      }
   }

   /** Enables SQLite protections and creates the Conversation and checkpoint tables. */
   private void initialize() throws SQLException
   {
      execute("PRAGMA foreign_keys = ON");
      execute("PRAGMA secure_delete = ON");
      execute("""
         CREATE TABLE IF NOT EXISTS conversations (
            id TEXT PRIMARY KEY, first_key TEXT NOT NULL, first_label TEXT NOT NULL,
            second_key TEXT NOT NULL, second_label TEXT NOT NULL, offline_since INTEGER
         )
         """);
      execute("""
         CREATE TABLE IF NOT EXISTS conversation_messages (
            id INTEGER PRIMARY KEY, conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
            sender_key TEXT NOT NULL, request_id TEXT NOT NULL, sender TEXT NOT NULL,
            body TEXT NOT NULL, sent_at INTEGER NOT NULL, UNIQUE(conversation_id, sender_key, request_id)
         )
         """);
      execute("""
         CREATE TABLE IF NOT EXISTS conversation_ends (
            id TEXT PRIMARY KEY, first_key TEXT NOT NULL, second_key TEXT NOT NULL,
            first_owes_ack INTEGER NOT NULL, second_owes_ack INTEGER NOT NULL,
            automatic INTEGER NOT NULL, expires_at INTEGER NOT NULL
         )
         """);
      execute("CREATE TABLE IF NOT EXISTS server_checkpoint (id INTEGER PRIMARY KEY CHECK(id = 1), seen_at INTEGER)");
      execute("""
         CREATE TABLE IF NOT EXISTS administrator_credential (
            id INTEGER PRIMARY KEY CHECK(id = 1), password_hash TEXT NOT NULL, generation TEXT NOT NULL
         )
         """);
      execute("""
         CREATE TABLE IF NOT EXISTS conversation_fool (
            conversation_id TEXT PRIMARY KEY REFERENCES conversations(id) ON DELETE CASCADE,
            state TEXT NOT NULL
         )
         """);
      execute("""
         CREATE TABLE IF NOT EXISTS administration_totals (
            id INTEGER PRIMARY KEY CHECK(id = 1), games INTEGER NOT NULL DEFAULT 0,
            invitations_sent INTEGER NOT NULL DEFAULT 0, invitations_accepted INTEGER NOT NULL DEFAULT 0,
            since TEXT NOT NULL
         )
         """);
      execute("INSERT OR IGNORE INTO administration_totals (id, since) VALUES (1, ?)", Instant.now().toString());
   }

   /** Reads the single Administrator credential; callers hold the store transaction lock. */
   AdminCredential adminCredential() throws SQLException
   {
      return first(query("SELECT password_hash, generation FROM administrator_credential WHERE id = 1",
         row -> new AdminCredential(row.getString(1), row.getString(2))));
   }

   /** Atomically replaces the hash and its authentication generation during explicit recovery. */
   void saveAdminCredential(String hash, String generation) throws SQLException
   {
      execute("""
         INSERT INTO administrator_credential (id, password_hash, generation) VALUES (1, ?, ?)
         ON CONFLICT(id) DO UPDATE SET password_hash = excluded.password_hash, generation = excluded.generation
         """, hash, generation);
   }

   /** Reads only counts and game state; no Participant names or message bodies enter administration. */
   AdminCounts adminCounts() throws SQLException
   {
      List<String> games = query("""
         SELECT f.state FROM conversations c
         LEFT JOIN conversation_fool f ON f.conversation_id = c.id
         """, row -> row.getString(1));
      int unfinished = (int) games.stream().filter(FoolTables::unfinished).count();
      Totals totals = first(query("""
         SELECT games, invitations_sent, invitations_accepted, since FROM administration_totals WHERE id = 1
         """,
         row -> new Totals(row.getLong(1), row.getLong(2), row.getLong(3), row.getString(4))));
      return new AdminCounts(games.size(), unfinished, totals);
   }

   record Totals(long games, long invitationsSent, long invitationsAccepted, String since) {}
   record AdminCounts(int openConversations, int unfinishedGames, Totals totals) {}

   /** Records a successful Invitation within the caller's transaction, without retaining Participant data. */
   void invitationSent() throws SQLException
   {
      execute("UPDATE administration_totals SET invitations_sent = invitations_sent + 1 WHERE id = 1");
   }

   /** Records acceptance in the same transaction that creates its Conversation. */
   void invitationAccepted() throws SQLException
   {
      execute("UPDATE administration_totals SET invitations_accepted = invitations_accepted + 1 WHERE id = 1");
   }

   /** Records a deal in the same transaction that saves the newly started Game. */
   void gameStarted() throws SQLException
   {
      execute("UPDATE administration_totals SET games = games + 1 WHERE id = 1");
   }

   String foolState(String conversationId) throws SQLException
   {
      return first(query("SELECT state FROM conversation_fool WHERE conversation_id = ?",
         row -> row.getString(1), conversationId));
   }

   void saveFoolState(String conversationId, String state) throws SQLException
   {
      execute("""
         INSERT INTO conversation_fool (conversation_id, state) VALUES (?, ?)
         ON CONFLICT(conversation_id) DO UPDATE SET state = excluded.state
         """, conversationId, state);
   }

   /** Restores offline deadlines from the last server checkpoint after a restart. */
   void recover(long now) throws SQLException
   {
      execute("""
         UPDATE conversations SET offline_since = COALESCE((SELECT seen_at FROM server_checkpoint), ?)
         WHERE offline_since IS NULL
         """, now);
      checkpoint(now);
   }

   /** Records the latest server presence timestamp for restart recovery. */
   void checkpoint(long now) throws SQLException
   {
      execute("""
         INSERT INTO server_checkpoint (id, seen_at) VALUES (1, ?)
         ON CONFLICT (id) DO UPDATE SET seen_at = excluded.seen_at
         """, now);
   }

   /** Finds the Participant's open Conversation, if one exists. */
   Conversation openFor(String key) throws SQLException
   {
      return first(query("""
         SELECT * FROM conversations WHERE first_key = ? OR second_key = ?
         """, ConversationStore::conversation, key, key));
   }

   /** Finds an open Conversation by ID, or returns {@code null} if absent. */
   Conversation open(String id) throws SQLException
   {
      return first(query("SELECT * FROM conversations WHERE id = ?", ConversationStore::conversation, id));
   }

   /** Persists a new Conversation with a generated ID and two Participants. */
   Conversation create(String firstKey, String firstLabel, String secondKey, String secondLabel) throws SQLException
   {
      String id = UUID.randomUUID().toString();
      execute("""
         INSERT INTO conversations (id, first_key, first_label, second_key, second_label) VALUES (?, ?, ?, ?, ?)
         """, id, firstKey, firstLabel, secondKey, secondLabel);
      return new Conversation(id, firstKey, firstLabel, secondKey, secondLabel);
   }

   /** Clears the offline deadline for the Participant's open Conversation. */
   void online(String key) throws SQLException
   {
      execute("UPDATE conversations SET offline_since = NULL WHERE first_key = ? OR second_key = ?", key, key);
   }

   /** Records when both Participants became offline without resetting an existing deadline. */
   void offline(String id, long now) throws SQLException
   {
      execute("UPDATE conversations SET offline_since = ? WHERE id = ? AND offline_since IS NULL", now, id);
   }

   /** Stores a message once per sender request and returns the stored line on retries. */
   AppendedLine append(Conversation conversation, String key, String request, String text, long now) throws SQLException
   {
      boolean inserted = execute("""
         INSERT INTO conversation_messages (conversation_id, sender_key, request_id, sender, body, sent_at)
         VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (conversation_id, sender_key, request_id) DO NOTHING
         """, conversation.id(), key, request, conversation.label(key), text, now) > 0;
      ChatLine line = first(query("""
         SELECT * FROM conversation_messages WHERE conversation_id = ? AND sender_key = ? AND request_id = ?
         """, ConversationStore::line, conversation.id(), key, request));
      return new AppendedLine(line, inserted);
   }

   /** Returns the stored messages in insertion order. */
   List<ChatLine> transcript(String id) throws SQLException
   {
      return query("""
         SELECT * FROM conversation_messages WHERE conversation_id = ? ORDER BY id
         """, ConversationStore::line, id);
   }

   /** Records the end and deletes the Conversation and its transcript. */
   End close(Conversation conversation, String by, long endedAt) throws SQLException
   {
      boolean automatic = by == null;
      End end = new End(conversation.id(), conversation.firstKey(), conversation.secondKey(),
         !conversation.firstKey().equals(by), !conversation.secondKey().equals(by), automatic, endedAt + NOTICE_LIMIT);
      execute("INSERT INTO conversation_ends VALUES (?, ?, ?, ?, ?, ?, ?)",
         end.id(), end.firstKey(), end.secondKey(), end.firstOwesAck(), end.secondOwesAck(),
         automatic, end.expiresAt());
      // The foreign key cascades the deletion to the conversation's message rows.
      execute("DELETE FROM conversations WHERE id = ?", conversation.id());
      return end;
   }

   /** Ends Conversations past their offline deadline and removes expired end notices. */
   void sweep(long now) throws SQLException
   {
      long cutoff = now - OFFLINE_LIMIT;
      List<Expired> expired = query("""
         SELECT * FROM conversations WHERE offline_since <= ?
         """, row -> new Expired(conversation(row), row.getLong("offline_since")), cutoff);
      for (Expired row : expired)
      {
         close(row.conversation(), null, row.offlineSince() + OFFLINE_LIMIT);
      }
      execute("DELETE FROM conversation_ends WHERE expires_at <= ?", now);
   }

   /** Finds the retained end record for a Conversation, if one exists. */
   End ended(String id) throws SQLException
   {
      return first(query("SELECT * FROM conversation_ends WHERE id = ?", ConversationStore::end, id));
   }

   /** Returns end records still owed to the Participant, earliest expiry first. */
   List<End> notices(String key) throws SQLException
   {
      return query("""
         SELECT * FROM conversation_ends
         WHERE (first_key = ? AND first_owes_ack) OR (second_key = ? AND second_owes_ack)
         ORDER BY expires_at, id
         """, ConversationStore::end, key, key);
   }

   /** Clears the Participant's acknowledgement and deletes the record once neither is owed one. */
   void acknowledge(End end, String key) throws SQLException
   {
      execute("""
         UPDATE conversation_ends SET first_owes_ack = first_owes_ack AND first_key <> ?,
            second_owes_ack = second_owes_ack AND second_key <> ? WHERE id = ?
         """, key, key, end.id());
      execute("""
         DELETE FROM conversation_ends WHERE id = ? AND NOT first_owes_ack AND NOT second_owes_ack
         """, end.id());
   }

   /** Runs work on the shared SQLite connection and rolls back on failure. */
   synchronized <T> T transaction(Work<T> work)
   {
      try
      {
         connection.setAutoCommit(false);
         T result;
         try
         {
            result = work.run();
            connection.commit();
         }
         catch (SQLException | RuntimeException | Error failure)
         {
            try
            {
               connection.rollback();
               connection.setAutoCommit(true);
            }
            catch (SQLException recovery)
            {
               failure.addSuppressed(recovery);
               try
               {
                  connection.close();
               }
               catch (SQLException close)
               {
                  failure.addSuppressed(close);
               }
            }
            throw failure;
         }
         connection.setAutoCommit(true);
         return result;
      }
      catch (SQLException failure)
      {
         throw new IllegalStateException("Conversation database operation failed", failure);
      }
   }

   /** Executes parameterized SQL and returns the update count. */
   int execute(String sql, Object... parameters) throws SQLException
   {
      try (var statement = connection.prepareStatement(sql))
      {
         for (int i = 0; i < parameters.length; i++)
         {
            statement.setObject(i + 1, parameters[i]);
         }
         statement.execute();
         return statement.getUpdateCount();
      }
   }

   /** Executes a parameterized query and maps each result row. */
   <T> List<T> query(String sql, RowReader<T> read, Object... parameters) throws SQLException
   {
      try (var statement = connection.prepareStatement(sql))
      {
         for (int i = 0; i < parameters.length; i++)
         {
            statement.setObject(i + 1, parameters[i]);
         }
         try (ResultSet rows = statement.executeQuery())
         {
            List<T> results = new ArrayList<>();
            while (rows.next())
            {
               results.add(read.read(rows));
            }
            return results;
         }
      }
   }

   /** Returns the first result, or {@code null} for an empty list. */
   private static <T> T first(List<T> rows)
   {
      return rows.isEmpty() ? null : rows.getFirst();
   }

   /** Maps a database row to an open Conversation. */
   private static Conversation conversation(ResultSet row) throws SQLException
   {
      return new Conversation(row.getString("id"), row.getString("first_key"), row.getString("first_label"),
         row.getString("second_key"), row.getString("second_label"));
   }

   /** Maps a database row to a Conversation end notice record. */
   private static End end(ResultSet row) throws SQLException
   {
      return new End(row.getString("id"), row.getString("first_key"), row.getString("second_key"),
         row.getBoolean("first_owes_ack"), row.getBoolean("second_owes_ack"), row.getBoolean("automatic"),
         row.getLong("expires_at"));
   }

   /** Maps a stored message to a transcript line with an ISO timestamp. */
   private static ChatLine line(ResultSet row) throws SQLException
   {
      return new ChatLine(row.getLong("id"), row.getString("sender_key"), row.getString("sender"), row.getString("body"),
         Instant.ofEpochMilli(row.getLong("sent_at")).toString());
   }

   /** Closes the database connection and releases the file lock. */
   @Override
   @PreDestroy
   public void close() throws SQLException, IOException
   {
      try
      {
         connection.close();
      }
      finally
      {
         closeLock();
      }
   }

   /** Releases the file lock and closes its channel if present. */
   private void closeLock() throws IOException
   {
      if (lock != null)
      {
         try
         {
            lock.release();
         }
         finally
         {
            lockFile.close();
         }
      }
   }

   interface Work<T>
   {
      /** Performs work on the active transaction and returns its result. */
      T run() throws SQLException;
   }

   interface RowReader<T>
   {
      /** Converts the current JDBC result row to a value. */
      T read(ResultSet row) throws SQLException;
   }

   record Conversation(String id, String firstKey, String firstLabel, String secondKey, String secondLabel)
   {
      /** Tests whether the key belongs to either Participant. */
      boolean includes(String key)
      {
         return firstKey.equals(key) || secondKey.equals(key);
      }

      /** Returns the peer's key given a member's key. */
      String other(String key)
      {
         return firstKey.equals(key) ? secondKey : firstKey;
      }

      /** Returns the persisted fallback label for a member. */
      String label(String key)
      {
         return firstKey.equals(key) ? firstLabel : secondLabel;
      }
   }

   record End(String id, String firstKey, String secondKey, boolean firstOwesAck, boolean secondOwesAck,
              boolean automatic, long expiresAt)
   {
      /** Tests whether the key belongs to a Participant in the ended Conversation. */
      boolean includes(String key)
      {
         return firstKey.equals(key) || secondKey.equals(key);
      }

      /** Tests whether the Participant still owes an acknowledgement. */
      boolean owesAck(String key)
      {
         return (firstKey.equals(key) && firstOwesAck) || (secondKey.equals(key) && secondOwesAck);
      }
   }

   record ChatLine(long id, String senderKey, String sender, String text, String sentAt) {}
   record AdminCredential(String passwordHash, String generation) {}
   record AppendedLine(ChatLine line, boolean inserted) {}
   private record Expired(Conversation conversation, long offlineSince) {}
}
