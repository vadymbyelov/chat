package dev.localchat;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.messaging.StompSubProtocolErrorHandler;

@Configuration
@EnableWebSocketMessageBroker
class WebSocketConfig implements WebSocketMessageBrokerConfigurer
{
   private final ChatSessions sessions;
   private final ObjectProvider<ThreadPoolTaskScheduler> heartbeatScheduler;

   /** Wires the chat session interceptor and heartbeat scheduler into WebSocket configuration. */
   WebSocketConfig(ChatSessions sessions,
                   @Qualifier("chatHeartbeatScheduler") ObjectProvider<ThreadPoolTaskScheduler> heartbeatScheduler)
   {
      this.sessions = sessions;
      this.heartbeatScheduler = heartbeatScheduler;
   }

   /** Provides the scheduler that drives STOMP heartbeats. */
   @Bean
   static ThreadPoolTaskScheduler chatHeartbeatScheduler()
   {
      ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
      scheduler.setThreadNamePrefix("chat-heartbeat-");
      return scheduler;
   }

   /** Registers the browser's STOMP WebSocket endpoint at {@code /ws}. */
   @Override
   public void registerStompEndpoints(StompEndpointRegistry registry)
   {
      registry.setErrorHandler(new StompSubProtocolErrorHandler()
      {
         @Override
         protected Message<byte[]> handleInternal(StompHeaderAccessor headers, byte[] payload, Throwable cause,
                                                   StompHeaderAccessor clientHeaders)
         {
            // The inbound channel may wrap a validation rejection before Spring creates the ERROR frame.
            for (Throwable error = cause; error != null; error = error.getCause())
            {
               if (error instanceof ChatFeedback.Rejected rejected)
               {
                  headers.setMessage(rejected.feedback.english);
                  headers.setNativeHeader("error-code", rejected.feedback.name());
                  break;
               }
            }
            return super.handleInternal(headers, payload, cause, clientHeaders);
         }
      });
      registry.addEndpoint("/ws");
   }

   /** Configures application routing, broker destinations, heartbeats, and publish order. */
   @Override
   public void configureMessageBroker(MessageBrokerRegistry registry)
   {
      registry.setApplicationDestinationPrefixes("/app");
      registry.enableSimpleBroker("/topic", "/queue")
         .setTaskScheduler(heartbeatScheduler.getObject())
         .setHeartbeatValue(new long[] {5000, 5000});
      registry.setPreservePublishOrder(true);
   }

   /** Installs session checks and serializes inbound chat frames on one worker. */
   @Override
   public void configureClientInboundChannel(ChannelRegistration registration)
   {
      // Keep membership changes, subscriptions, and broadcasts on one inbound worker.
      registration.taskExecutor().corePoolSize(1).maxPoolSize(1);
      registration.interceptors(sessions);
   }
}
