package dev.localchat;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
class WebSocketConfig implements WebSocketMessageBrokerConfigurer
{
   private final ChatSessions sessions;
   private final ObjectProvider<ThreadPoolTaskScheduler> heartbeatScheduler;

   WebSocketConfig(ChatSessions sessions,
                   @Qualifier("chatHeartbeatScheduler") ObjectProvider<ThreadPoolTaskScheduler> heartbeatScheduler)
   {
      this.sessions = sessions;
      this.heartbeatScheduler = heartbeatScheduler;
   }

   @Bean
   static ThreadPoolTaskScheduler chatHeartbeatScheduler()
   {
      ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
      scheduler.setThreadNamePrefix("chat-heartbeat-");
      return scheduler;
   }

   @Override
   public void registerStompEndpoints(StompEndpointRegistry registry)
   {
      registry.addEndpoint("/ws");
   }

   @Override
   public void configureMessageBroker(MessageBrokerRegistry registry)
   {
      registry.setApplicationDestinationPrefixes("/app");
      registry.enableSimpleBroker("/topic", "/queue")
         .setTaskScheduler(heartbeatScheduler.getObject())
         .setHeartbeatValue(new long[] {5000, 5000});
      registry.setPreservePublishOrder(true);
   }

   @Override
   public void configureClientInboundChannel(ChannelRegistration registration)
   {
      // Keep membership changes, subscriptions, and broadcasts on one inbound worker.
      registration.taskExecutor().corePoolSize(1).maxPoolSize(1);
      registration.interceptors(sessions);
   }
}
