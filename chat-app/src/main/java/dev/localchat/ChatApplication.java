package dev.localchat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@SpringBootApplication
@EnableScheduling
public class ChatApplication
{
   /** Provides the scheduler for Conversation and Session cleanup. */
   @Bean
   ThreadPoolTaskScheduler conversationCleanupScheduler()
   {
      ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
      scheduler.setThreadNamePrefix("conversation-cleanup-");
      return scheduler;
   }

   /** Starts the Spring Boot chat application. */
   public static void main(String[] args)
   {
      SpringApplication.run(ChatApplication.class, args);
   }
}
