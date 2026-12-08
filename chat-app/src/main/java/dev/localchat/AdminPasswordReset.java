package dev.localchat;

import java.nio.file.Path;
import java.util.Arrays;

/** Explicit recovery entry point. It never starts the web server or bypasses its database lock. */
public final class AdminPasswordReset
{
   private AdminPasswordReset() {}

   public static void main(String[] args)
   {
      char[] password = null;
      try
      {
         if (args.length < 1 || args.length > 2 || ":memory:".equals(args[0]))
         {
            throw new IllegalArgumentException("Usage: AdminPasswordReset DATABASE [PASSWORD_FILE]");
         }
         // Acquire the same exclusive lock before reading or prompting for a recovery credential.
         try (var store = new ConversationStore(args[0]))
         {
            if (args.length == 2)
            {
               password = AdminCredentials.readPasswordFile(Path.of(args[1]));
            }
            else
            {
               var console = System.console();
               if (console == null)
               {
                  throw new IllegalArgumentException("No private console; supply a private password file path");
               }
               password = console.readPassword("New Administrator password: ");
               char[] confirmation = console.readPassword("Confirm Administrator password: ");
               try
               {
                  if (password == null || !Arrays.equals(password, confirmation))
                  {
                     throw new IllegalArgumentException("Password confirmation failed");
                  }
               }
               finally
               {
                  if (confirmation != null)
                  {
                     Arrays.fill(confirmation, '\0');
                  }
               }
            }
            AdminCredentials.reset(store, password);
         }
         System.out.println("Administrator password reset. All previous admin logins are invalid. Start the server normally.");
      }
      catch (Exception failure)
      {
         // Avoid echoing configuration, database contents, or any secret in exception messages.
         System.err.println("Administrator reset failed. Stop the server, check the database path and private password file, then retry.");
         System.exit(1);
      }
      finally
      {
         if (password != null)
         {
            Arrays.fill(password, '\0');
         }
      }
   }
}
