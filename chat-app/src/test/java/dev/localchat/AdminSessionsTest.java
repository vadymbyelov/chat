package dev.localchat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminSessionsTest
{
   @Test
   void loginsExpireIndependentlyAndRestartAndResetInvalidateThem() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         String password = UUID.randomUUID().toString();
         AdminCredentials.reset(store, password.toCharArray());
         var credentials = new AdminCredentials(store, "");
         var clock = new MutableClock();
         var sessions = new AdminSessions(credentials, clock);
         var anonymous = sessions.anonymous();
         var first = sessions.authenticate(anonymous, "admin", password, "one");
         var second = sessions.authenticate(sessions.anonymous(), "admin", password, "two");
         assertThat(first.authenticated()).isTrue();
         assertThat(sessions.find(anonymous.id)).isNull();
         assertThat(first.id).isNotEqualTo(anonymous.id);
         assertThat(first.csrf).isNotEqualTo(anonymous.csrf);
         assertThat(first.acceptsCsrf(first.csrf)).isTrue();
         assertThat(first.acceptsCsrf(second.csrf)).isFalse();
         clock.now += AdminSessions.IDLE_MILLIS - 1;
         sessions.touch(second);
         clock.now++;
         assertThat(sessions.find(first.id)).isNull();
         assertThat(sessions.find(second.id)).isSameAs(second);
         assertThat(new AdminSessions(credentials, clock).find(second.id)).isNull();
         var third = sessions.authenticate(sessions.anonymous(), "admin", password, "three");
         sessions.logout(second);
         assertThat(sessions.find(second.id)).isNull();
         assertThat(sessions.find(third.id)).isSameAs(third);
         AdminCredentials.reset(store, UUID.randomUUID().toString().toCharArray());
         assertThat(sessions.find(third.id)).isNull();
      }
   }

   @Test
   void boundsFailedPasswordAttemptsAndAllowsRetryAfterWindow() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var clock = new MutableClock();
         var sessions = new AdminSessions(new AdminCredentials(store, ""), clock);
         var anonymous = sessions.anonymous();
         for (int index = 0; index < 10; index++)
         {
            assertThat(sessions.authenticate(anonymous, "admin", UUID.randomUUID().toString(), "one")).isNull();
         }
         assertThatThrownBy(() -> sessions.authenticate(anonymous, "admin", "", "one"))
            .isInstanceOf(AdminSessions.RateLimitException.class);
         clock.now += 300000;
         assertThat(sessions.authenticate(anonymous, "admin", "", "one")).isNull();
      }
   }

   private static final class MutableClock extends Clock
   {
      long now = 1000000;

      @Override
      public ZoneId getZone()
      {
         return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone)
      {
         return this;
      }

      @Override
      public Instant instant()
      {
         return Instant.ofEpochMilli(now);
      }
   }
}
