package dev.localchat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Administrator credentials are independent of Participant identities and browser sessions. */
@Component
final class AdminCredentials
{
   private static final Logger LOG = LoggerFactory.getLogger(AdminCredentials.class);
   // https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html
   private static final int ITERATIONS = 600_000;
   private static final SecureRandom RANDOM = new SecureRandom();
   private final ConversationStore store;

   AdminCredentials(ConversationStore store,
                    @Value("${chat.admin.initial-password-file:}") String initialPasswordFile)
   {
      this.store = store;
      if (enabled())
      {
         return;
      }
      if (initialPasswordFile == null || initialPasswordFile.isBlank())
      {
         LOG.warn("Administration disabled: no stored Administrator password and no initial password file configured.");
         return;
      }
      char[] password = null;
      try
      {
         password = readPasswordFile(Path.of(initialPasswordFile));
         String hash = hash(password);
         store.transaction(() -> {
            if (store.adminCredential() == null)
            {
               store.saveAdminCredential(hash, UUID.randomUUID().toString());
            }
            return null;
         });
      }
      catch (IOException | IllegalArgumentException failure)
      {
         // Do not log file contents, exception messages, or supplied credentials.
         LOG.warn("Administration disabled: the configured initial password file could not be read or is invalid.");
      }
      finally
      {
         if (password != null)
         {
            Arrays.fill(password, '\0');
         }
      }
   }

   boolean enabled()
   {
      return credential() != null;
   }

   String generation()
   {
      var current = credential();
      return current == null ? null : current.generation();
   }

   boolean verify(String username, String password)
   {
      var current = credential();
      if (current == null || password == null || password.length() > 1024)
      {
         return false;
      }
      char[] supplied = password.toCharArray();
      try
      {
         boolean matches = matches(supplied, current.passwordHash());
         return "admin".equals(username) && matches;
      }
      finally
      {
         Arrays.fill(supplied, '\0');
      }
   }

   private ConversationStore.AdminCredential credential()
   {
      return store.transaction(store::adminCredential);
   }

   /** Reset is deliberately available only to the stopped-server recovery command. */
   static void reset(ConversationStore store, char[] password)
   {
      validate(password);
      String hash = hash(password);
      store.transaction(() -> {
         store.saveAdminCredential(hash, UUID.randomUUID().toString());
         return null;
      });
   }

   static char[] readPasswordFile(Path path) throws IOException
   {
      // Bound reads even for a mistakenly supplied large or special file.
      byte[] bytes;
      try (var input = Files.newInputStream(path))
      {
         bytes = input.readNBytes(4097);
      }
      if (bytes.length > 4096)
      {
         Arrays.fill(bytes, (byte) 0);
         throw new IllegalArgumentException("Invalid password file");
      }
      try
      {
         var decoded = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes));
         int length = decoded.remaining();
         if (length > 0 && decoded.get(length - 1) == '\n')
         {
            length--;
            if (length > 0 && decoded.get(length - 1) == '\r')
            {
               length--;
            }
         }
         char[] password = new char[length];
         decoded.get(password);
         try
         {
            validate(password);
            return password;
         }
         catch (IllegalArgumentException failure)
         {
            Arrays.fill(password, '\0');
            throw failure;
         }
      }
      finally
      {
         Arrays.fill(bytes, (byte) 0);
      }
   }

   private static void validate(char[] password)
   {
      if (password == null || password.length == 0 || password.length > 1024)
      {
         throw new IllegalArgumentException("Password must contain 1–1024 characters");
      }
      for (char character : password)
      {
         if (character == '\n' || character == '\r' || character == '\0')
         {
            throw new IllegalArgumentException("Password must be a single line");
         }
      }
   }

   private static String hash(char[] password)
   {
      byte[] salt = new byte[16];
      RANDOM.nextBytes(salt);
      return "pbkdf2-sha256$" + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt)
         + "$" + Base64.getEncoder().encodeToString(derive(password, salt, ITERATIONS));
   }

   private static boolean matches(char[] password, String encoded)
   {
      try
      {
         String[] parts = encoded.split("\\$", -1);
         if (parts.length != 4 || !"pbkdf2-sha256".equals(parts[0]))
         {
            return false;
         }
         int iterations = Integer.parseInt(parts[1]);
         if (iterations < ITERATIONS || iterations > 2_000_000)
         {
            return false;
         }
         byte[] salt = Base64.getDecoder().decode(parts[2]);
         byte[] expected = Base64.getDecoder().decode(parts[3]);
         return salt.length >= 16 && expected.length == 32
            && MessageDigest.isEqual(expected, derive(password, salt, iterations));
      }
      catch (IllegalArgumentException failure)
      {
         return false;
      }
   }

   private static byte[] derive(char[] password, byte[] salt, int iterations)
   {
      PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
      try
      {
         return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
      }
      catch (GeneralSecurityException failure)
      {
         throw new IllegalStateException("Password hashing unavailable", failure);
      }
      finally
      {
         spec.clearPassword();
      }
   }
}
