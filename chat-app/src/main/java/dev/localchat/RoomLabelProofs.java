package dev.localchat;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

@Component
final class RoomLabelProofs
{
   static final int MAX_BATCH = 150;
   private static final int ID_LENGTH = 36;
   static final int PROOF_LENGTH = ID_LENGTH + 1 + 43;
   private static final String ALGORITHM = "HmacSHA256";

   private final SecretKeySpec key;

   /** Loads or creates the persistent key used to sign Room label proofs. */
   RoomLabelProofs(ConversationStore store)
   {
      byte[] secret = store.transaction(() -> {
         store.execute("""
            CREATE TABLE IF NOT EXISTS room_label_secret (
               id INTEGER PRIMARY KEY CHECK(id = 1), secret BLOB NOT NULL
            )
            """);
         byte[] candidate = new byte[32];
         new SecureRandom().nextBytes(candidate);
         store.execute("INSERT OR IGNORE INTO room_label_secret VALUES (1, ?)", candidate);
         return store.query("SELECT secret FROM room_label_secret WHERE id = 1", row -> row.getBytes(1)).getFirst();
      });
      key = new SecretKeySpec(secret, ALGORITHM);
   }

   /** Signs the Room and Participant pair for use in later label refresh requests. */
   String issue(String roomId, String participantId)
   {
      try
      {
         Mac mac = Mac.getInstance(ALGORITHM);
         mac.init(key);
         byte[] signature = mac.doFinal((roomId + ":" + participantId).getBytes(StandardCharsets.UTF_8));
         return participantId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
      }
      catch (GeneralSecurityException failure)
      {
         throw new IllegalStateException("Cannot sign Room label proofs", failure);
      }
   }

   /** Returns the Participant ID if the proof is valid for the Room, or {@code null} otherwise. */
   String participant(String roomId, String proof)
   {
      if (proof.length() != PROOF_LENGTH || proof.charAt(ID_LENGTH) != '.')
      {
         return null;
      }
      String id = proof.substring(0, ID_LENGTH);
      return MessageDigest.isEqual(proof.getBytes(StandardCharsets.UTF_8),
         issue(roomId, id).getBytes(StandardCharsets.UTF_8)) ? id : null;
   }
}
