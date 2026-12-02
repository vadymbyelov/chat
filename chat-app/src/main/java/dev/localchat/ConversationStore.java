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
   }

   void recover(long now) throws SQLException
   {
      execute("""
         UPDATE conversations SET offline_since = COALESCE((SELECT seen_at FROM server_checkpoint), ?)
         WHERE offline_since IS NULL
         """, now);
      checkpoint(now);
   }

   void checkpoint(long now) throws SQLException
   {
      execute("""
         INSERT INTO server_checkpoint (id, seen_at) VALUES (1, ?)
         ON CONFLICT (id) DO UPDATE SET seen_at = excluded.seen_at
         """, now);
   }

   Conversation openFor(String key) throws SQLException
   {
      return first(query("""
         SELECT * FROM conversations WHERE first_key = ? OR second_key = ?
         """, ConversationStore::conversation, key, key));
   }

   Conversation open(String id) throws SQLException
   {
      return first(query("SELECT * FROM conversations WHERE id = ?", ConversationStore::conversation, id));
   }

   Conversation create(String firstKey, String firstLabel, String secondKey, String secondLabel) throws SQLException
   {
      String id = UUID.randomUUID().toString();
      execute("""
         INSERT INTO conversations (id, first_key, first_label, second_key, second_label) VALUES (?, ?, ?, ?, ?)
         """, id, firstKey, firstLabel, secondKey, secondLabel);
      return new Conversation(id, firstKey, firstLabel, secondKey, secondLabel);
   }

   void online(String key) throws SQLException
   {
      execute("UPDATE conversations SET offline_since = NULL WHERE first_key = ? OR second_key = ?", key, key);
   }

   void offline(String id, long now) throws SQLException
   {
      execute("UPDATE conversations SET offline_since = ? WHERE id = ? AND offline_since IS NULL", now, id);
   }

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

   List<ChatLine> transcript(String id) throws SQLException
   {
      return query("""
         SELECT * FROM conversation_messages WHERE conversation_id = ? ORDER BY id
         """, ConversationStore::line, id);
   }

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

   End ended(String id) throws SQLException
   {
      return first(query("SELECT * FROM conversation_ends WHERE id = ?", ConversationStore::end, id));
   }

   List<End> notices(String key) throws SQLException
   {
      return query("""
         SELECT * FROM conversation_ends
         WHERE (first_key = ? AND first_owes_ack) OR (second_key = ? AND second_owes_ack)
         ORDER BY expires_at, id
         """, ConversationStore::end, key, key);
   }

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

   private static <T> T first(List<T> rows)
   {
      return rows.isEmpty() ? null : rows.getFirst();
   }

   private static Conversation conversation(ResultSet row) throws SQLException
   {
      return new Conversation(row.getString("id"), row.getString("first_key"), row.getString("first_label"),
         row.getString("second_key"), row.getString("second_label"));
   }

   private static End end(ResultSet row) throws SQLException
   {
      return new End(row.getString("id"), row.getString("first_key"), row.getString("second_key"),
         row.getBoolean("first_owes_ack"), row.getBoolean("second_owes_ack"), row.getBoolean("automatic"),
         row.getLong("expires_at"));
   }

   private static ChatLine line(ResultSet row) throws SQLException
   {
      return new ChatLine(row.getLong("id"), row.getString("sender_key"), row.getString("sender"), row.getString("body"),
         Instant.ofEpochMilli(row.getLong("sent_at")).toString());
   }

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
      T run() throws SQLException;
   }

   interface RowReader<T>
   {
      T read(ResultSet row) throws SQLException;
   }

   record Conversation(String id, String firstKey, String firstLabel, String secondKey, String secondLabel)
   {
      boolean includes(String key)
      {
         return firstKey.equals(key) || secondKey.equals(key);
      }

      String other(String key)
      {
         return firstKey.equals(key) ? secondKey : firstKey;
      }

      String label(String key)
      {
         return firstKey.equals(key) ? firstLabel : secondLabel;
      }
   }

   record End(String id, String firstKey, String secondKey, boolean firstOwesAck, boolean secondOwesAck,
              boolean automatic, long expiresAt)
   {
      boolean includes(String key)
      {
         return firstKey.equals(key) || secondKey.equals(key);
      }

      boolean owesAck(String key)
      {
         return (firstKey.equals(key) && firstOwesAck) || (secondKey.equals(key) && secondOwesAck);
      }
   }

   record ChatLine(long id, String senderKey, String sender, String text, String sentAt) {}
   record AppendedLine(ChatLine line, boolean inserted) {}
   private record Expired(Conversation conversation, long offlineSince) {}
}
