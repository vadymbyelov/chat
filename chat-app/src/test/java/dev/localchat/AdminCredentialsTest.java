package dev.localchat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminCredentialsTest
{
   @TempDir
   Path directory;

   @Test
   void bootstrapPreservesStoredHashDespiteChangedOrRemovedConfiguration() throws Exception
   {
      Path database = directory.resolve("admin.sqlite");
      Path passwordFile = directory.resolve("initial");
      String password = UUID.randomUUID().toString();
      Files.writeString(passwordFile, password + "\n");
      String hash;
      String generation;
      try (var store = new ConversationStore(database.toString()))
      {
         var credentials = new AdminCredentials(store, passwordFile.toString());
         assertThat(credentials.enabled()).isTrue();
         assertThat(credentials.verify("admin", password)).isTrue();
         assertThat(credentials.verify("participant", password)).isFalse();
         assertThat(credentials.verify("admin", UUID.randomUUID().toString())).isFalse();
         hash = store.transaction(store::adminCredential).passwordHash();
         generation = credentials.generation();
         assertThat(hash).startsWith("pbkdf2-sha256$600000$").doesNotContain(password);
      }
      Files.delete(passwordFile);
      try (var store = new ConversationStore(database.toString()))
      {
         var credentials = new AdminCredentials(store, passwordFile.toString());
         assertThat(credentials.verify("admin", password)).isTrue();
         assertThat(credentials.generation()).isEqualTo(generation);
         assertThat(store.transaction(store::adminCredential).passwordHash()).isEqualTo(hash);
      }
   }

   @Test
   void missingAndInvalidBootstrapLeaveChatStoreUsable() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var missing = new AdminCredentials(store, "");
         assertThat(missing.enabled()).isFalse();
         assertThat(missing.generation()).isNull();
         assertThat(missing.verify("admin", UUID.randomUUID().toString())).isFalse();
         var invalid = new AdminCredentials(store, directory.resolve("absent").toString());
         assertThat(invalid.enabled()).isFalse();
         assertThat(store.transaction(() -> store.create("first", "First", "second", "Second"))).isNotNull();
      }
   }

   @Test
   void resetChangesGenerationAndSaltWithoutChangingChatData() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var credentials = new AdminCredentials(store, "");
         String original = UUID.randomUUID().toString();
         String replacement = UUID.randomUUID().toString();
         AdminCredentials.reset(store, original.toCharArray());
         String oldGeneration = credentials.generation();
         String oldHash = store.transaction(store::adminCredential).passwordHash();
         var conversation = store.transaction(() -> store.create("first", "First", "second", "Second"));
         AdminCredentials.reset(store, replacement.toCharArray());
         assertThat(credentials.generation()).isNotEqualTo(oldGeneration);
         assertThat(credentials.verify("admin", original)).isFalse();
         assertThat(credentials.verify("admin", replacement)).isTrue();
         assertThat(store.transaction(store::adminCredential).passwordHash()).isNotEqualTo(oldHash);
         assertThat(store.transaction(() -> store.open(conversation.id()))).isEqualTo(conversation);
         String firstSalt = store.transaction(store::adminCredential).passwordHash().split("\\$")[2];
         AdminCredentials.reset(store, replacement.toCharArray());
         assertThat(store.transaction(store::adminCredential).passwordHash().split("\\$")[2]).isNotEqualTo(firstSalt);
      }
   }

   @Test
   void recoveryCannotOpenDatabaseWhileServerOwnsItsLock() throws Exception
   {
      Path database = directory.resolve("locked.sqlite");
      try (var store = new ConversationStore(database.toString()))
      {
         assertThatThrownBy(() -> new ConversationStore(database.toString()))
            .isInstanceOf(java.nio.channels.OverlappingFileLockException.class);
         assertThat(store.transaction(store::adminCredential)).isNull();
      }
   }

   @Test
   void recoveryCannotBypassServerLockThroughDatabaseOrDirectorySymlinks() throws Exception
   {
      Path database = directory.resolve("locked.sqlite");
      Path alias = directory.resolve("alias.sqlite");
      Path parentAlias = directory.resolve("parent-alias");
      try (var store = new ConversationStore(database.toString()))
      {
         Files.createSymbolicLink(alias, database);
         Files.createSymbolicLink(parentAlias, directory);
         assertThatThrownBy(() -> new ConversationStore(alias.toString()))
            .isInstanceOf(java.nio.channels.OverlappingFileLockException.class);
         assertThatThrownBy(() -> new ConversationStore(parentAlias.resolve("locked.sqlite").toString()))
            .isInstanceOf(java.nio.channels.OverlappingFileLockException.class);
         assertThat(store.transaction(store::adminCredential)).isNull();
      }
      try (var store = new ConversationStore(alias.toString()))
      {
         AdminCredentials.reset(store, UUID.randomUUID().toString().toCharArray());
         assertThat(store.transaction(store::adminCredential)).isNotNull();
      }
   }

   @Test
   void invalidPasswordFileCannotReplaceExistingCredential() throws Exception
   {
      Path file = directory.resolve("invalid");
      Files.writeString(file, "\n");
      assertThatThrownBy(() -> AdminCredentials.readPasswordFile(file)).isInstanceOf(IllegalArgumentException.class);
      Files.write(file, new byte[4097]);
      assertThatThrownBy(() -> AdminCredentials.readPasswordFile(file)).isInstanceOf(IllegalArgumentException.class);
   }
}
