package dev.localchat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;

import static org.assertj.core.api.Assertions.assertThat;

class AdminOverviewTest
{
   @TempDir
   Path directory;

   @Test
   void countsPersistedOfflineConversationsAndOnlyUnfinishedGames() throws Exception
   {
      String database = directory.resolve("overview.sqlite").toString();
      String totalsSince;
      try (var store = new ConversationStore(database))
      {
         totalsSince = store.transaction(store::adminCounts).totals().since();
         store.transaction(() -> {
            store.invitationSent();
            store.invitationSent();
            store.invitationAccepted();
            return null;
         });
         store.transaction(() -> store.create("a", "A", "b", "B"));
         var offered = store.transaction(() -> store.create("c", "C", "d", "D"));
         var active = store.transaction(() -> store.create("e", "E", "f", "F"));
         var finished = store.transaction(() -> store.create("g", "G", "h", "H"));
         var closed = store.transaction(() -> store.create("i", "I", "j", "J"));
         var tables = new FoolTables(store);
         offer(tables, offered);
         start(tables, active);
         var game = start(tables, finished);
         tables.change(finished, game, 0, true, "resign", command(game, 0, "resign"));
         var rematch = start(tables, finished);
         tables.change(finished, rematch, 1, true, "resign", command(rematch, 1, "resign-rematch"));
         start(tables, closed);
         store.transaction(() -> store.close(closed, "i", System.currentTimeMillis()));
         assertThat(store.transaction(store::adminCounts)).extracting(ConversationStore.AdminCounts::openConversations,
            ConversationStore.AdminCounts::unfinishedGames).containsExactly(4, 1);
      }
      try (var store = new ConversationStore(database))
      {
         var conversations = new Conversations(store, null, Clock.systemUTC());
         assertThat(conversations.adminCounts()).extracting(ConversationStore.AdminCounts::openConversations,
            ConversationStore.AdminCounts::unfinishedGames).containsExactly(4, 1);
         var sessions = new ChatSessions(null, null, conversations, new SessionNames(store, Clock.systemUTC()),
            new RoomLabelProofs(store));
         var snapshot = new AdminOverview(sessions).snapshot();
         assertThat(snapshot.onlineParticipants()).isZero();
         assertThat(snapshot.openConversations()).isEqualTo(4);
         assertThat(snapshot.unfinishedGames()).isEqualTo(1);
         assertThat(snapshot.totalGames()).isEqualTo(4);
         assertThat(snapshot.totalInvitationsSent()).isEqualTo(2);
         assertThat(snapshot.totalInvitationsAccepted()).isEqualTo(1);
         assertThat(snapshot.totalsSince()).isEqualTo(totalsSince);
         assertThat(Instant.parse(snapshot.totalsSince())).isBeforeOrEqualTo(Instant.parse(snapshot.refreshedAt()));
         assertThat(snapshot.status()).isEqualTo("running");
         assertThat(snapshot.uptimeSeconds()).isGreaterThanOrEqualTo(0);
         assertThat(Instant.parse(snapshot.refreshedAt())).isBeforeOrEqualTo(Instant.now());
      }
   }

   @Test
   void countsRoomOnlyParticipantsAndDeduplicatesReplacedConnections() throws Exception
   {
      try (var store = new ConversationStore(":memory:"))
      {
         var conversations = new Conversations(store, null, Clock.systemUTC());
         var channel = new ExecutorSubscribableChannel();
         var handler = new SimpleBrokerMessageHandler(channel, channel, channel, List.of("/topic", "/queue"));
         var beans = new DefaultListableBeanFactory();
         beans.registerSingleton("broker", handler);
         var sessions = new ChatSessions(beans.getBeanProvider(SimpleBrokerMessageHandler.class), null,
            conversations, new SessionNames(store, Clock.systemUTC()), new RoomLabelProofs(store));
         String tab = UUID.randomUUID().toString();
         frame(sessions, handler, StompCommand.CONNECT, "one", tab);
         frame(sessions, handler, StompCommand.CONNECT, "two", UUID.randomUUID().toString());
         assertThat(sessions.adminCounts().onlineParticipants()).isEqualTo(2);
         frame(sessions, handler, StompCommand.CONNECT, "replacement", tab);
         assertThat(sessions.adminCounts().onlineParticipants()).isEqualTo(2);
         frame(sessions, handler, StompCommand.DISCONNECT, "one", tab);
         assertThat(sessions.adminCounts().onlineParticipants()).isEqualTo(2);
         frame(sessions, handler, StompCommand.DISCONNECT, "replacement", tab);
         assertThat(sessions.adminCounts().onlineParticipants()).isEqualTo(1);
      }
   }

   private static void frame(ChatSessions sessions, SimpleBrokerMessageHandler handler, StompCommand command,
                             String id, String tab)
   {
      var headers = StompHeaderAccessor.create(command);
      headers.setSessionId(id);
      headers.setNativeHeader("tab-id", tab);
      var message = MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
      sessions.beforeHandle(message, null, handler);
   }

   private static FoolTables.Table offer(FoolTables tables, ConversationStore.Conversation conversation)
   {
      var idle = tables.current(conversation.id());
      return tables.change(conversation, idle, 0, true, "offer", command(idle, 0, UUID.randomUUID().toString()));
   }

   private static FoolTables.Table start(FoolTables tables, ConversationStore.Conversation conversation)
   {
      var offered = offer(tables, conversation);
      return tables.change(conversation, offered, 1, true, "accept", command(offered, 1, UUID.randomUUID().toString()));
   }

   private static FoolTables.Command command(FoolTables.Table table, int seat, String request)
   {
      var view = table.view(seat, true);
      return new FoolTables.Command(request, view.gameId(), view.revision(), view.offerId(), null);
   }
}
