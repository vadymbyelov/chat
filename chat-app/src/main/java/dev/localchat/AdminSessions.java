package dev.localchat;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Administrator browser logins are ephemeral and independent of Participant Sessions. */
@Component
final class AdminSessions
{
   static final long IDLE_MILLIS = Duration.ofMinutes(30).toMillis();
   private static final long ATTEMPT_WINDOW = Duration.ofMinutes(5).toMillis();
   private static final int MAX_SESSIONS = 10000;
   private final AdminCredentials credentials;
   private final Clock clock;
   private final SecureRandom random = new SecureRandom();
   private final Semaphore passwordChecks = new Semaphore(2);
   private final Map<String, Login> logins = new HashMap<>();
   private final Map<String, Attempts> attempts = new HashMap<>();

   @Autowired
   AdminSessions(AdminCredentials credentials)
   {
      this(credentials, Clock.systemUTC());
   }

   AdminSessions(AdminCredentials credentials, Clock clock)
   {
      this.credentials = credentials;
      this.clock = clock;
   }

   synchronized Login find(String id)
   {
      sweep();
      return id == null ? null : logins.get(id);
   }

   synchronized Login anonymous()
   {
      sweep();
      if (logins.size() >= MAX_SESSIONS)
      {
         throw new CapacityException();
      }
      Login login = new Login(token(), token(), null, clock.millis());
      logins.put(login.id, login);
      return login;
   }

   Login authenticate(Login current, String username, String password, String address)
   {
      synchronized (this)
      {
         sweep();
         long now = clock.millis();
         Attempts history = attempts.computeIfAbsent(address, key -> new Attempts(now));
         if (attempts.containsKey("*") || history.count >= 10 || !passwordChecks.tryAcquire())
         {
            throw new RateLimitException();
         }
         history.count++;
      }
      boolean valid;
      try
      {
         valid = credentials.verify(username, password);
      }
      finally
      {
         passwordChecks.release();
      }
      if (!valid)
      {
         return null;
      }
      synchronized (this)
      {
         // Rotate both tokens on privilege change to prevent session fixation.
         logins.remove(current.id);
         Login login = new Login(token(), token(), credentials.generation(), clock.millis());
         logins.put(login.id, login);
         return login;
      }
   }

   synchronized void touch(Login login)
   {
      login.lastUsed = clock.millis();
   }

   synchronized void logout(Login login)
   {
      if (login != null)
      {
         logins.remove(login.id);
      }
   }

   boolean enabled()
   {
      return credentials.enabled();
   }

   private void sweep()
   {
      long now = clock.millis();
      String generation = credentials.generation();
      logins.values().removeIf(login -> now - login.lastUsed >= IDLE_MILLIS
         || (login.authenticated() && !login.generation.equals(generation)));
      attempts.values().removeIf(history -> now - history.since >= ATTEMPT_WINDOW);
      if (attempts.size() >= MAX_SESSIONS)
      {
         // Retain a bounded global fallback bucket rather than allocating unbounded remote addresses.
         attempts.clear();
         Attempts blocked = new Attempts(now);
         blocked.count = 10;
         attempts.put("*", blocked);
      }
   }

   private String token()
   {
      byte[] bytes = new byte[32];
      random.nextBytes(bytes);
      return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
   }

   static final class Login
   {
      final String id;
      final String csrf;
      final String generation;
      long lastUsed;

      Login(String id, String csrf, String generation, long lastUsed)
      {
         this.id = id;
         this.csrf = csrf;
         this.generation = generation;
         this.lastUsed = lastUsed;
      }

      boolean authenticated()
      {
         return generation != null;
      }

      boolean acceptsCsrf(String candidate)
      {
         return candidate != null && candidate.length() == csrf.length()
            && MessageDigest.isEqual(csrf.getBytes(StandardCharsets.US_ASCII), candidate.getBytes(StandardCharsets.US_ASCII));
      }
   }

   private static final class Attempts
   {
      final long since;
      int count;

      Attempts(long since)
      {
         this.since = since;
      }
   }

   static final class RateLimitException extends RuntimeException { }
   static final class CapacityException extends RuntimeException { }
}
