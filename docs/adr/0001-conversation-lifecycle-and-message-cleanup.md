# Give Conversations their own lifecycle and delete messages when they end

Local Chat’s first milestone broadcasts live messages to shared Rooms. We will give each Conversation its own membership, transcript, and lifecycle so two guests can end their exchange and delete its messages without affecting other Room activity. We will retain a minimal closure record for a limited time so a Participant who was offline can learn what happened after the messages are gone.

## Conversation lifecycle

- A Participant can invite an online guest in the same Room. Both must still be online in that Room when the recipient accepts. A disconnect or Room switch by either guest cancels the pending Invitation.
- Acceptance creates a Conversation with an empty transcript and exactly two fixed Participants. Each Participant can have one open Conversation at a time. The same guests can start another Conversation by accepting a fresh Invitation.
- Once accepted, a Conversation stays open when a Participant switches Rooms or disconnects briefly. The original browser tab retains its membership through reconnect and refresh. A newly opened tab starts as a fresh guest.
- Either Participant can use **Exit** to end the Conversation for both. The app also ends a Conversation after both Participants have been continuously disconnected for 24 hours.

## Message cleanup and end notices

- End the Conversation and delete its stored message rows in one transaction. A send that commits before the close is deleted with the transcript. A send that reaches an ended Conversation is rejected. Repeated Exit requests return the same ended state while the closure record exists.
- Connected Participants clear the transcript when they receive the end state. Returning Participants see the end notice without reloading the transcript while the closure record is available.
- Retain only the closure information needed to report the ended state and track who still needs to dismiss the notice. After Exit, the other Participant is owed a notice. After an automatic end, both are owed notices. Delete the closure record when everyone owed a notice explicitly dismisses it or seven days after the Conversation ends, whichever comes first. Later attempts to reopen it report that it is unavailable.
- Persist open Conversations, their messages, and unexpired closure records across server restarts. Enforce cleanup deadlines on startup, including deadlines that passed while the app was down.

## References

- [Local Chat glossary](../../GLOSSARY.md)
- [Modernization plan and live Room behavior](../../CHAT_MODERNIZATION_PLAN.md)
- [Conversation Exit prototype](../../chat-app/prototypes/conversation-exit-prototype.html)
