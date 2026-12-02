# Chat

The chat app lets participants exchange live text messages in rooms.

## Language

**Room**

A named space for shared chat. A **Participant** can join one room at a time in the first milestone.

_Avoid_ — Topic, the corresponding term in the original RMI example.

**Conversation**

A distinct exchange with its own messages and exactly two **Participants**, separate from a **Room**. Membership is fixed once the Conversation starts.

**Invitation**

A request from one **Participant** to another to start a new **Conversation**. The Conversation starts when the recipient accepts.

**Participant**

A guest taking part in chat under a **Display name**.

**Display name**

The name other Participants see for a **Participant**. It starts with an automatically assigned `Guest N` name, which the Participant may replace once per **Session**. A chosen name belongs to one Session at a time, regardless of capitalization.

**Session**

A **Participant**’s instance of Local Chat in an original browser tab. Refreshing, reconnecting, or returning after a server restart keeps the same assigned or chosen name until the Session expires. A Session expires after 24 hours continuously offline. A newly opened tab starts a new Session. A **Participant** can start a fresh Session in their original tab and remain a member of their existing **Conversation**.
