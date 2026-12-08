# Chat

The chat app lets participants exchange live text messages in rooms.

## Language

**Interface language**

The language a **Participant** chooses for Local Chat’s controls, instructions, and notices in their own tab. A new Participant starts in English and can switch between English and Russian.

**Russian wording preference**

The optional grammatical form a **Participant** chooses for Russian system messages about them. It applies when another **Participant** views those messages in Russian, independently of either person's **Interface language**.

**Room**

A named space for shared chat. A **Participant** can join one room at a time in the first milestone.

_Avoid_ — Topic.

**Conversation**

A distinct exchange with its own messages and exactly two **Participants**, separate from a **Room**. Membership is fixed once the Conversation starts.

**Invitation**

A request from one **Participant** to another to start a new **Conversation**. The Conversation starts when the recipient accepts.

**Participant**

A guest taking part in chat under a **Display name**.

**Display name**

The name other Participants see for a **Participant**. The assigned name appears as `Guest N` or `Гость N` in the viewer’s **Interface language**. A Participant may choose a name once per **Session**. A chosen name is shown as entered and belongs to one Session at a time, regardless of capitalization.

**Session**

A **Participant**’s instance of Local Chat in an original browser tab. Refreshing, reconnecting, or returning after a server restart keeps the same assigned or chosen name until the Session expires. A Session expires after 24 hours continuously offline. A newly opened tab starts a new Session. A **Participant** can start a fresh Session in their original tab and remain a member of their existing **Conversation**.

### Administration

**Administrator**

The operator who signs in to the application's administration area using the fixed username `admin`. Administrator access is separate from a **Participant**'s chat identity.

### Fool

**Fool (Durak)**

The traditional card game in which the last player holding cards after the **Stock** runs out loses. Local Chat's ruleset is two-player, 36-card throw-in Fool, titled **Подкидной дурак** in Russian.

**Game offer**

A request from one online **Participant** to the other online **Participant** to play **Fool** in their open **Conversation**. Accepting the offer starts the **Game**.

**Game**

One play of **Fool**, from the initial deal to its result, between the two **Participants** in a **Conversation**.

**Resignation**

A player's decision to end the active **Game** and concede the win to the other player. The **Conversation** stays open.

**Rematch**

A fresh **Game** between the same two **Participants** in the same **Conversation**, started by accepting another **Game offer** after a result.

**Bout**

One attack and its resolution within a **Game**. It ends when the **Defender** beats the attack or takes the cards on the table.

**Attacker**

The player who leads a **Bout** by playing an attack card.

**Defender**

The player who must beat the attack in a **Bout** or take the cards on the table.

**Hand**

The cards a player currently holds in a **Game**. A player can see their own Hand, and the other player can see its size.

**Stock**

The cards that remain to be drawn after the initial deal.

**Trump suit**

The suit whose cards beat cards of every other suit during a **Game**.

**Trump indicator**

The face-up card that determines the **Trump suit** and sits at the bottom of the **Stock**.

**Throw-in**

An additional attack card whose rank matches the rank of an attack or defense card already on the table in the current **Bout**.

**Take**

The **Defender**’s commitment to collect every card on the table. The **Attacker** can still add a legal **Throw-in** before the cards enter the Defender’s **Hand**.

**Discard pile**

The cards removed from play after the **Defender** beats an entire **Bout**.

**Played pile**

The overlapping cards played on the table during the current **Bout**, including attacks, defenses, and **Throw-ins**.
