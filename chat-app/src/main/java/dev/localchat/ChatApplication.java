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
   @Bean
   ThreadPoolTaskScheduler conversationCleanupScheduler()
   {
      ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
      scheduler.setThreadNamePrefix("conversation-cleanup-");
      return scheduler;
   }

   public static void main(String[] args)
   {
      SpringApplication.run(ChatApplication.class, args);
   }
}
