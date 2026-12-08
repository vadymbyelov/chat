package dev.localchat;

/** Stable client feedback codes, with English messages for existing clients. */
enum ChatFeedback
{
   unsupportedMessage("Unsupported client message."),
   applicationEndpointRequired("Send chat messages through the application endpoint."),
   invalidSubscription("Invalid chat subscription."),
   unsupportedCommand("Unsupported client command."),
   invalidTab("A valid tab ID is required."),
   invalidCredential("A valid Conversation credential is required."),
   roomSubscriptionRequired("Join a room before subscribing to it."),
   roomUnavailable("That room is unavailable."),
   requestIdRequired("A valid request ID is required."),
   roomMembershipRequired("You can send only to your joined room."),
   messageLength("Enter a message between 1 and 2,000 characters."),
   invalidPayload("Send a JSON message with text and a request ID."),
   nameLocked("You have already changed your name this Session."),
   nameGuestReserved("A display name cannot contain Guest."),
   nameRussianReserved("Numbered names such as Гость 1 are reserved."),
   nameLength("Enter a display name between 1 and 24 characters."),
   nameInvisible("Use visible text without direction overrides in your display name."),
   nameTaken("That display name is already in use."),
   guestUnavailable("That guest is unavailable."),
   conversationAlreadyOpen("One of you already has an open Conversation."),
   invitationAlreadyPending("An Invitation between you is already pending."),
   invitationUnavailable("That Invitation is unavailable."),
   invitationDeclined("Invitation declined."),
   invitationEnded("Invitation is no longer available."),
   conversationUnavailable("That Conversation is unavailable."),
   foolEnded("This game has ended."),
   foolWaitTurn("Wait for the other player."),
   foolIllegalAction("That action is unavailable on this turn."),
   foolUnknownPlayer("Unknown player."),
   foolIllegalCard("That card cannot be played on this turn."),
   foolTableChanged("The table has changed. Choose a move from the current table."),
   foolPlayersUnavailable("Both players must be online and available for a new deal."),
   foolOfferUnavailable("That Fool offer is unavailable."),
   foolNoGame("There is no active Fool game."),
   foolUnknownAction("Unknown Fool action."),
   conversationUnknownAction("Unsupported conversation action.");

   final String english;

   ChatFeedback(String english)
   {
      this.english = english;
   }

   static String english(ChatFeedback feedback)
   {
      return feedback == null ? null : feedback.english;
   }

   Rejected rejection()
   {
      return new Rejected(this);
   }

   static final class Rejected extends IllegalArgumentException
   {
      final ChatFeedback feedback;

      private Rejected(ChatFeedback feedback)
      {
         super(feedback.english);
         this.feedback = feedback;
      }
   }
}
