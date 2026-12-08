# Reserve display names per Session and retain Conversation identity

Give each Participant one successful display-name change per Session. Release a chosen name after 24 hours continuously offline. Keep Conversation membership attached to the Participant so an expiring name reservation can free the name without disrupting an open Conversation.

## Choosing a name

- Show **Change name** beside the assigned `Guest N` label. Cancelling keeps that label. After the first successful change, hide the control for the rest of the Session.
- Trim surrounding whitespace and accept 1–24 characters. Allow spaces, accents, and punctuation. Reject any name containing `Guest` in any capitalization, including within a longer word, and show the reason in the name dialog. Compare chosen names case-insensitively across unexpired Sessions. A rejected submission leaves the name change available.
- Keep the assigned or chosen name and the rename lock through refresh, reconnect, and server restart while the Session is valid. A newly opened tab gets its own Participant and fresh Session.

## Propagation and expiry

- Update the Participant’s label in connected clients’ Room rosters, pending Invitations, Conversation titles, and messages already on screen. Resolve names using Participant identity so one guest's rename leaves another guest's labels alone.
- After 24 hours continuously offline, release the chosen name and show the Participant’s assigned `Guest N` fallback wherever their identity is still visible. The original tab can start a fresh Session with a new opportunity to choose a name.
- If the other Participant remains online, the original Participant can still resume the open Conversation from the original tab. The Conversation lifecycle and end-notice rules apply independently of name expiry. [Conversation lifecycle decision](0001-conversation-lifecycle-and-message-cleanup.md)

## Prototype

The [display-name prototype](../../chat-app/prototypes/session-display-name-prototype.html) demonstrates the naming rules with simulated sessions.

## Localized assigned names

With the Russian interface, the same assigned identity appears as **Guest 7** or **Гость 7** according to the viewer’s interface language. A chosen name keeps its original spelling in either language.

For new name choices, reserve the numbered **Гость N** form case-insensitively in both languages. Apply the existing English `Guest` reservation too. Other Russian names such as **Гостья** remain eligible.

Earlier versions accepted **Гость 7** as a chosen name. Honor that choice through its normal lifetime. If it appears alongside an identical assigned label in the Russian interface, give the assigned label a visible marker **автоматическое имя** that screen readers also announce. This preserves the existing name reservation and lets readers distinguish the two Participants.
