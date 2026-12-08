package dev.localchat;

import java.lang.management.ManagementFactory;
import java.time.Instant;

import org.springframework.stereotype.Component;

/** Read-only current figures and durable event totals, captured on Administrator refresh. */
@Component
final class AdminOverview
{
   private final ChatSessions sessions;

   AdminOverview(ChatSessions sessions)
   {
      this.sessions = sessions;
   }

   Snapshot snapshot()
   {
      Counts counts = sessions.adminCounts();
      var totals = counts.totals();
      return new Snapshot("running", counts.onlineParticipants(), counts.openConversations(), counts.unfinishedGames(),
         totals.games(), totals.invitationsSent(), totals.invitationsAccepted(), totals.since(),
         ManagementFactory.getRuntimeMXBean().getUptime() / 1000, Instant.now().toString());
   }

   record Counts(int onlineParticipants, int openConversations, int unfinishedGames, ConversationStore.Totals totals) {}
   /** Totals cover successful events since tracking began, independently of retained Conversations. */
   record Snapshot(String status, int onlineParticipants, int openConversations, int unfinishedGames,
                   long totalGames, long totalInvitationsSent, long totalInvitationsAccepted, String totalsSince,
                   long uptimeSeconds, String refreshedAt) {}
}
