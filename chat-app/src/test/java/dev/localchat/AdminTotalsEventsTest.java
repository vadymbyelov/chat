package dev.localchat;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.ExecutorSubscribableChannel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminTotalsEventsTest
{
   @Test
   void countsOnlySuccessfulInvitationsAndAcceptances() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var fixture = new Participants(store);
         fixture.command("alice", "invite", fixture.aliceId);
         fixture.command("alice", "invite", "missing");
         assertTotals(store, 0, 0, 0);

         fixture.command("alice", "invite", fixture.bobId);
         String declined = fixture.invitation();
         fixture.command("alice", "invite", fixture.bobId);
         fixture.command("bob", "invite", fixture.aliceId);
         fixture.command("alice", "accept", declined);
         assertTotals(store, 0, 1, 0);
         fixture.command("bob", "decline", declined);
         fixture.command("bob", "accept", declined);
         assertTotals(store, 0, 1, 0);

         fixture.command("alice", "invite", fixture.bobId);
         String accepted = fixture.invitation();
         fixture.command("bob", "accept", accepted);
         fixture.command("bob", "accept", accepted);
         fixture.command("alice", "invite", fixture.bobId);
         assertTotals(store, 0, 2, 1);

         var conversation = store.transaction(() -> store.openFor(fixture.aliceKey));
         fixture.command("alice", "exit", conversation.id());
         assertTotals(store, 0, 2, 1);
         fixture.command("alice", "invite", fixture.bobId);
         fixture.conversations.join("bob", "java");
         fixture.command("bob", "accept", fixture.invitation());
         assertTotals(store, 0, 3, 1);
      }
   }

   @Test
   void failedInvitationAndAcceptanceTransactionsCanRetryWithoutInflatingTotals() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var fixture = new Participants(store);
         trigger(store, "invitations_sent");
         assertThatThrownBy(() -> fixture.command("alice", "invite", fixture.bobId))
            .isInstanceOf(IllegalStateException.class);
         assertTotals(store, 0, 0, 0);
         dropTrigger(store);
         fixture.command("alice", "invite", fixture.bobId);
         String invitation = fixture.invitation();
         trigger(store, "invitations_accepted");
         assertThatThrownBy(() -> fixture.command("bob", "accept", invitation))
            .isInstanceOf(IllegalStateException.class);
         assertThat(store.transaction(() -> store.openFor(fixture.aliceKey))).isNull();
         assertTotals(store, 0, 1, 0);
         dropTrigger(store);
         fixture.command("bob", "accept", invitation);
         assertTotals(store, 0, 1, 1);
      }
   }

   @Test
   void countsEveryStartedGameAndRematchOnceIncludingAfterRollback() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var conversation = store.transaction(() -> store.create("first", "First", "second", "Second"));
         var tables = new FoolTables(store);
         var idle = tables.current(conversation.id());
         var offered = tables.change(conversation, idle, 0, true, "offer", command(idle, 0, "offer"));
         assertThat(tables.change(conversation, offered, 1, true, "offer", command(offered, 1, "crossed")))
            .isSameAs(offered);
         assertThatThrownBy(() -> tables.change(conversation, offered, 0, true, "accept", command(offered, 0, "self")))
            .isInstanceOf(IllegalArgumentException.class);
         assertTotals(store, 0, 0, 0);
         var accept = command(offered, 1, "accept");
         trigger(store, "games");
         assertThatThrownBy(() -> tables.change(conversation, offered, 1, true, "accept", accept))
            .isInstanceOf(IllegalStateException.class);
         assertThat(tables.current(conversation.id()).view(0, true).game()).isNull();
         assertThat(tables.current(conversation.id()).view(0, true).offerId()).isEqualTo(offered.view(0, true).offerId());
         assertTotals(store, 0, 0, 0);
         dropTrigger(store);
         var deal = tables.change(conversation, tables.current(conversation.id()), 1, true, "accept", accept);
         assertThat(tables.change(conversation, deal, 1, true, "accept", accept)).isSameAs(deal);
         assertTotals(store, 1, 0, 0);
         var finished = tables.change(conversation, deal, 0, true, "resign", command(deal, 0, "resign"));
         assertTotals(store, 1, 0, 0);
         var rematch = tables.change(conversation, finished, 0, true, "offer", command(finished, 0, "rematch"));
         var next = tables.change(conversation, rematch, 1, true, "accept", command(rematch, 1, "accept-rematch"));
         assertThat(next.view(0, true).gameId()).isNotEqualTo(deal.view(0, true).gameId());
         assertTotals(store, 2, 0, 0);
         store.transaction(() -> store.close(conversation, "first", System.currentTimeMillis()));
         assertTotals(store, 2, 0, 0);
      }
   }

   private static void trigger(ConversationStore store, String column)
   {
      store.transaction(() -> store.execute("CREATE TRIGGER fail_total BEFORE UPDATE OF " + column
         + " ON administration_totals BEGIN SELECT RAISE(ABORT, 'forced counter failure'); END"));
   }

   private static void dropTrigger(ConversationStore store)
   {
      store.transaction(() -> store.execute("DROP TRIGGER fail_total"));
   }

   private static void assertTotals(ConversationStore store, long games, long sent, long accepted)
   {
      var totals = store.transaction(store::adminCounts).totals();
      assertThat(totals.games()).isEqualTo(games);
      assertThat(totals.invitationsSent()).isEqualTo(sent);
      assertThat(totals.invitationsAccepted()).isEqualTo(accepted);
   }

   private static FoolTables.Command command(FoolTables.Table table, int seat, String request)
   {
      var view = table.view(seat, true);
      return new FoolTables.Command(request, view.gameId(), view.revision(), view.offerId(), null);
   }

   private static final class Participants
   {
      final String aliceKey = UUID.randomUUID().toString();
      final String aliceId = SessionNames.participantId(aliceKey);
      final String bobKey = UUID.randomUUID().toString();
      final String bobId = SessionNames.participantId(bobKey);
      final List<Conversations.Event> events = new ArrayList<>();
      final Conversations conversations;

      Participants(ConversationStore store)
      {
         var channel = new ExecutorSubscribableChannel();
         channel.subscribe(message -> {
            if (message.getPayload() instanceof Conversations.Event event)
            {
               events.add(event);
            }
         });
         var beans = new DefaultListableBeanFactory();
         beans.registerSingleton("messages", new SimpMessagingTemplate(channel));
         conversations = new Conversations(store, beans.getBeanProvider(SimpMessagingTemplate.class), Clock.systemUTC());
         var names = new SessionNames(store, Clock.systemUTC());
         conversations.connect("alice", aliceKey, aliceId, names);
         conversations.connect("bob", bobKey, bobId, names);
         conversations.join("alice", "general");
         conversations.join("bob", "general");
      }

      void command(String session, String action, String id)
      {
         conversations.command(session, action, id, null, null);
      }

      String invitation()
      {
         return events.stream().filter(event -> "conversation-invitation".equals(event.type()))
            .reduce((first, second) -> second).orElseThrow().id();
      }
   }
}
