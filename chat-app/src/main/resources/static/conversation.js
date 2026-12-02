"use strict";

const roomView = document.querySelector("#room-view");
const privateView = document.querySelector("#conversation-view");
const roomViewButton = document.querySelector("#room-view-button");
const privateViewButton = document.querySelector("#conversation-view-button");
const privateUnreadDot = document.querySelector("#conversation-unread");
const invitationCount = document.querySelector("#invitation-count");
const invitationToast = document.querySelector("#invitation-toast");
const invitationToastTitle = document.querySelector("#invitation-toast-title");
const invitationToastReview = document.querySelector("#invitation-toast-review");
const invitationToastDismiss = document.querySelector("#invitation-toast-dismiss");
const endNoticeIndicator = document.querySelector("#conversation-end-indicator");
const privateTitle = document.querySelector("#private-title");
const privateScroll = document.querySelector("#private-transcript");
const privateMessages = document.querySelector("#private-messages");
const privateEmpty = document.querySelector("#private-empty");
const privateStatus = document.querySelector("#conversation-status");
const privateError = document.querySelector("#conversation-error");
const privateComposeArea = document.querySelector("#conversation-compose-area");
const privateComposer = document.querySelector("#conversation-composer");
const privateText = document.querySelector("#conversation-text");
const privateSend = document.querySelector("#conversation-send");
const privateExit = document.querySelector("#conversation-exit");
const privateLobby = document.querySelector("#conversation-lobby");
const guestList = document.querySelector("#conversation-guests");
const noGuests = document.querySelector("#conversation-no-guests");
const invitationList = document.querySelector("#conversation-invitations");
const noticeList = document.querySelector("#conversation-notices");
const announcement = document.querySelector("#conversation-announcement");

const conversationKeyName = "local-chat.conversation-key";
const tabIdName = "local-chat.tab-id";
const lastConversationName = "local-chat.last-conversation";
const invitations = new Map();
const endNotices = new Map();
const seenLines = new Set();
let activeConversation;
let toastInvitationId;
let announcedInvitationId;
let unreadBeforeOpen;
let pendingPrivateSend;
let privateRetry;
let privateReady = false;
let exitPending = false;
let expiryTimer;
let syncTimer;
let exitTimer;

roomViewButton.addEventListener("click", () => showChatView(false));
privateViewButton.addEventListener("click", () => showChatView(true));
invitationToastReview.addEventListener("click", () => {
   const card = [...invitationList.children].find(item => item.dataset.invitation === toastInvitationId);
   showChatView(true);
   (card ?? privateTitle).focus();
});
invitationToastDismiss.addEventListener("click", () => {
   toastInvitationId = undefined;
   renderInvitationToast();
});
endNoticeIndicator.addEventListener("click", () => {
   refreshExpiredEndNotices();
   const notice = noticeList.querySelector("[data-end-notice]");
   if (notice) {
      showChatView(true);
      notice.focus();
   }
});
document.addEventListener("visibilitychange", () => {
   clearPrivateUnreadWhenVisible();
   if (!document.hidden) {
      refreshExpiredEndNotices();
   }
});
privateText.addEventListener("input", updatePrivateControls);
privateExit.addEventListener("click", () => {
   if (activeConversation && publishConversation("exit", activeConversation.id)) {
      exitPending = true;
      exitTimer = setTimeout(() => {
         exitPending = false;
         privateReady = false;
         updatePrivateControls();
         requestConversationSync("Checking whether Exit completed…");
      }, 8000);
      updatePrivateControls();
   }
});
privateComposer.addEventListener("submit", event => {
   event.preventDefault();
   const body = privateText.value.trim();
   if (!activeConversation || pendingPrivateSend || exitPending || !body) {
      return;
   }
   if (body.length > textLimit * 2 || [...body].length > textLimit) {
      privateError.textContent = "Enter a message between 1 and 2,000 characters.";
      return;
   }
   const requestId = privateRetry?.id === activeConversation.id && privateRetry.body === body
      ? privateRetry.requestId : crypto.randomUUID();
   if (publishConversation("send", activeConversation.id, { requestId, text: body })) {
      const timer = setTimeout(() => {
         clearPrivateSend();
         privateError.textContent = "Send unconfirmed. Your draft is still here.";
         updatePrivateControls();
      }, 8000);
      pendingPrivateSend = timer;
      privateRetry = { requestId, body, id: activeConversation.id };
      privateError.textContent = "";
      updatePrivateControls();
   }
});

function readConversationStorage(key) {
   try {
      return sessionStorage.getItem(key);
   } catch {
      return null;
   }
}

function writeConversationStorage(key, value) {
   try {
      if (value === null) {
         sessionStorage.removeItem(key);
      } else {
         sessionStorage.setItem(key, value);
      }
   } catch {
      // A guest can still chat when per-tab storage is disabled.
   }
}

async function tabCredentials() {
   let key = readConversationStorage(conversationKeyName) || crypto.randomUUID();
   let tabId = readConversationStorage(tabIdName) || crypto.randomUUID();
   const navigationType = performance.getEntriesByType("navigation")[0]?.type;
   const copiedFromOpener = window.opener && navigationType !== "reload" && navigationType !== "back_forward";
   // An opener can copy sessionStorage even if the original document has released its lock.
   if (copiedFromOpener || await reserveConversationCredential(key) === false) {
      key = crypto.randomUUID();
      tabId = crypto.randomUUID();
      await reserveConversationCredential(key);
      writeConversationStorage(lastConversationName, null);
   }
   writeConversationStorage(conversationKeyName, key);
   writeConversationStorage(tabIdName, tabId);
   return { "conversation-key": key, "tab-id": tabId };
}

function reserveConversationCredential(key) {
   if (!navigator.locks) {
      return Promise.resolve(null);
   }
   return new Promise(resolve => {
      navigator.locks.request(`local-chat:${key}`, { ifAvailable: true }, lock => {
         resolve(Boolean(lock));
         if (lock) {
            return new Promise(release => {
               window.addEventListener("pagehide", function releaseOnExit(event) {
                  if (!event.persisted) {
                     window.removeEventListener("pagehide", releaseOnExit);
                     release();
                  }
               });
            });
         }
      }).catch(() => resolve(null));
   });
}

function showChatView(usePrivateView) {
   roomView.hidden = usePrivateView;
   privateView.hidden = !usePrivateView;
   roomViewButton.setAttribute("aria-pressed", String(!usePrivateView));
   privateViewButton.setAttribute("aria-pressed", String(usePrivateView));
   if (usePrivateView) {
      toastInvitationId = undefined;
      renderInvitationToast();
      privateScroll.scrollTop = privateScroll.scrollHeight;
   }
   clearRoomUnreadWhenVisible();
   clearPrivateUnreadWhenVisible();
}

function clearPrivateUnreadWhenVisible() {
   if (isChatViewVisible(privateView)) {
      unreadBeforeOpen = undefined;
      setPrivateUnread(false);
   }
}

function setPrivateUnread(unread) {
   privateUnreadDot.hidden = !unread;
   updateConversationBadge();
}

function publishConversation(action, id, fields = {}) {
   if (!client.connected || (action !== "sync" && !privateReady)) {
      return false;
   }
   try {
      client.publish({
         destination: `/app/conversations/${action}`,
         headers: { "content-type": "application/json" },
         body: JSON.stringify({ id, ...fields })
      });
      return true;
   } catch {
      privateError.textContent = "The connection was interrupted. Try again after reconnecting.";
      return false;
   }
}

function requestConversationSync(message = "Connecting to Conversations…") {
   clearTimeout(syncTimer);
   privateStatus.textContent = message;
   if (client.connected) {
      publishConversation("sync", activeConversation?.id ?? readConversationStorage(lastConversationName));
      syncTimer = setTimeout(() => requestConversationSync("Still connecting to Conversations…"), 8000);
   }
}

function disconnectConversationView() {
   privateReady = false;
   exitPending = false;
   clearTimeout(syncTimer);
   clearTimeout(exitTimer);
   clearPrivateSend();
   privateStatus.textContent = "Reconnecting…";
   privateMessages.replaceChildren();
   privateEmpty.hidden = true;
   seenLines.clear();
   clearConversationRoster();
   clearInvitations();
   renderEndNotices();
   updatePrivateControls();
}

function handleConversationEvent({ type, id, data, incomingMessage, participantId }) {
   switch (type) {
      case "conversation-synced":
         clearTimeout(syncTimer);
         unreadBeforeOpen = undefined;
         if (activeConversation && activeConversation.id !== id) {
            clearPrivateConversation(activeConversation.id);
         }
         for (const [noticeId, notice] of endNotices) {
            if (notice.acknowledge && !data.includes(noticeId)) {
               endNotices.delete(noticeId);
            }
         }
         privateReady = true;
         privateStatus.textContent = "";
         renderInvitations();
         renderEndNotices();
         updatePrivateControls();
         break;
      case "conversation-roster":
         if (!roomSwitchPending && id === selectedRoom) {
            renderConversationRoster(data);
         }
         break;
      case "conversation-invitation":
      case "conversation-invited": {
         const roomId = data.roomId ?? confirmedRoom ?? selectedRoom;
         const incoming = type === "conversation-invitation";
         if (incoming && roomId === selectedRoom && !roomView.hidden && !invitations.has(id)) {
            toastInvitationId = id;
         }
         const invitation = { participantId: data.id, label: data.label, incoming, roomId };
         invitations.set(id, invitation);
         if (isInvitationVisible(invitation)) {
            announceInvitation(id, invitation);
            privateError.textContent = "";
         }
         renderInvitations();
         break;
      }
      case "conversation-invitation-removed": {
         const invitation = invitations.get(id);
         if (invitations.delete(id)) {
            if (toastInvitationId === id) {
               toastInvitationId = undefined;
            }
            if (data && isInvitationVisible(invitation)) {
               announce(data);
            } else if (announcedInvitationId === id) {
               announce("");
            }
            renderInvitations();
         }
         break;
      }
      case "conversation-open":
         openPrivateConversation(id, data, participantId);
         break;
      case "conversation-message":
         if (activeConversation?.id === id && !seenLines.has(data.id)) {
            seenLines.add(data.id);
            renderMessage(data, privateMessages, privateScroll, privateEmpty);
            if (incomingMessage && !isChatViewVisible(privateView)) {
               setPrivateUnread(true);
            }
         } else if (!activeConversation && !privateReady && incomingMessage && !isChatViewVisible(privateView)) {
            // A live delivery can reach the subscription before the initial sync opens the Conversation.
            unreadBeforeOpen = id;
         }
         break;
      case "conversation-sent":
         if (privateRetry?.requestId === data && activeConversation?.id === id) {
            if (privateText.value.trim() === privateRetry.body) {
               privateText.value = "";
            }
            privateRetry = undefined;
            clearPrivateSend();
            updatePrivateControls();
         }
         break;
      case "conversation-ended": {
         clearPrivateConversation(id);
         const message = data.automatic
            ? "Conversation ended after both guests were disconnected for 24 hours."
            : "Conversation ended. Its messages were deleted.";
         forgetConversation(id, !data.acknowledge);
         recordEndNotice(id, { message, acknowledge: data.acknowledge, expiresAt: data.expiresAt });
         break;
      }
      case "conversation-unavailable":
         clearPrivateConversation(id);
         forgetConversation(id, true);
         recordEndNotice(id, { message: "That Conversation is unavailable." });
         break;
      case "conversation-dismissed":
         endNotices.delete(id);
         forgetConversation(id, true);
         renderEndNotices();
         break;
      case "conversation-replaced":
         disconnectReplacedTab();
         endNotices.clear();
         disconnectConversationView();
         unreadBeforeOpen = undefined;
         setPrivateUnread(false);
         privateText.value = "";
         privateRetry = undefined;
         privateStatus.textContent = "This Conversation is connected in another tab.";
         break;
      case "conversation-error":
         exitPending = false;
         clearTimeout(exitTimer);
         if (id === activeConversation?.id) {
            clearPrivateSend();
         }
         privateError.textContent = data;
         updatePrivateControls();
         break;
   }
}

function openPrivateConversation(id, label, participantId) {
   const fresh = activeConversation?.id !== id;
   activeConversation = { id, participantId };
   exitPending = false;
   clearTimeout(exitTimer);
   writeConversationStorage(lastConversationName, id);
   privateTitle.textContent = `Conversation with ${label}`;
   privateError.textContent = "";
   if (fresh) {
      setPrivateUnread(unreadBeforeOpen === id);
      unreadBeforeOpen = undefined;
      privateText.value = "";
      clearPrivateSend();
      privateRetry = undefined;
   }
   privateMessages.replaceChildren();
   seenLines.clear();
   privateEmpty.hidden = false;
   updatePrivateControls();
   if (fresh) {
      showChatView(true);
      privateViewButton.focus();
   }
}

function clearPrivateConversation(id) {
   if (activeConversation?.id !== id) {
      return;
   }
   const wasComposing = privateComposer.contains(document.activeElement) || document.activeElement === privateExit;
   activeConversation = undefined;
   setPrivateUnread(false);
   exitPending = false;
   clearTimeout(exitTimer);
   privateTitle.textContent = "Conversation";
   privateMessages.replaceChildren();
   privateEmpty.hidden = true;
   privateText.value = "";
   privateError.textContent = "";
   clearPrivateSend();
   privateRetry = undefined;
   seenLines.clear();
   updatePrivateControls();
   if (wasComposing) {
      privateViewButton.focus();
   }
}

function forgetConversation(id, shouldForget) {
   if (shouldForget && readConversationStorage(lastConversationName) === id) {
      writeConversationStorage(lastConversationName, null);
   }
}

function clearPrivateSend() {
   clearTimeout(pendingPrivateSend);
   pendingPrivateSend = undefined;
}

function updatePrivateControls() {
   privateLobby.hidden = Boolean(activeConversation);
   privateComposeArea.hidden = !activeConversation;
   privateExit.hidden = !activeConversation;
   privateExit.disabled = !privateReady || exitPending;
   privateText.disabled = !privateReady || exitPending;
   privateSend.disabled = !privateReady || exitPending || Boolean(pendingPrivateSend) || privateText.value.trim() === "";
}

function clearConversationRoster() {
   renderConversationRoster([]);
}

function renderConversationRoster(guests) {
   const focus = guestList.contains(document.activeElement) ? document.activeElement.dataset.guestId : null;
   guestList.replaceChildren();
   noGuests.hidden = guests.length > 0;
   for (const guest of guests) {
      const item = document.createElement("li");
      item.className = "conversation-card";
      const label = document.createElement("span");
      label.textContent = guest.label;
      const invite = conversationButton("Invite", () => publishConversation("invite", guest.id),
         `Invite ${guest.label}`);
      invite.dataset.guestId = guest.id;
      item.append(label, invite);
      guestList.append(item);
      if (guest.id === focus) {
         invite.focus();
      }
   }
}

function updateConversationParticipantLabel(participantId, label) {
   if (activeConversation?.participantId === participantId) {
      privateTitle.textContent = `Conversation with ${label}`;
   }
   for (const item of guestList.children) {
      const invite = item.querySelector("button");
      if (invite.dataset.guestId === participantId) {
         item.firstElementChild.textContent = label;
         invite.setAttribute("aria-label", `Invite ${label}`);
      }
   }
   let invitationChanged = false;
   for (const [id, invitation] of invitations) {
      if (invitation.participantId === participantId && invitation.label !== label) {
         invitation.label = label;
         invitationChanged = true;
         if (announcedInvitationId === id && isInvitationVisible(invitation)) {
            announceInvitation(id, invitation);
         }
      }
   }
   if (invitationChanged) {
      renderInvitations();
   }
}

function clearInvitations() {
   invitations.clear();
   hideInvitationsForRoomSwitch();
}

function hideInvitationsForRoomSwitch() {
   toastInvitationId = undefined;
   if (announcedInvitationId !== undefined) {
      announce("");
   }
   renderInvitations();
}

function isInvitationVisible(invitation) {
   return Boolean(invitation) && !roomSwitchPending && invitation.roomId === selectedRoom;
}

function showInvitationsForJoinedRoom() {
   renderInvitations();
   const incoming = [...invitations].findLast(([, invitation]) => invitation.incoming && isInvitationVisible(invitation));
   if (incoming) {
      announceInvitation(...incoming);
   }
}

function announceInvitation(id, invitation) {
   announce(invitation.incoming ? `${invitation.label} invited you to a Conversation.` : "Invitation sent.", id);
}

function announce(text, invitationId) {
   announcedInvitationId = invitationId;
   if (announcement.textContent !== text) {
      announcement.textContent = text;
   }
}

function renderInvitations() {
   const focusedCard = document.activeElement?.closest("[data-invitation]");
   const rendered = new Set();
   for (const card of [...invitationList.children]) {
      const id = card.dataset.invitation;
      const invitation = invitations.get(id);
      if (isInvitationVisible(invitation)) {
         updateInvitationCard(card, invitation);
         rendered.add(id);
      } else {
         card.remove();
      }
   }
   for (const [id, invitation] of invitations) {
      if (rendered.has(id) || !isInvitationVisible(invitation)) {
         continue;
      }
      const card = document.createElement("div");
      card.className = "conversation-card";
      card.dataset.invitation = id;
      card.append(document.createElement("span"));
      if (invitation.incoming) {
         card.tabIndex = -1;
         card.setAttribute("role", "group");
         card.append(conversationButton("Accept", () => publishConversation("accept", id)),
            conversationButton("Decline", () => publishConversation("decline", id)));
      }
      updateInvitationCard(card, invitation);
      invitationList.append(card);
   }
   if (focusedCard && !isInvitationVisible(invitations.get(focusedCard.dataset.invitation))) {
      (invitationList.querySelector("[data-invitation][tabindex]") ?? privateTitle).focus();
   }
   updateConversationBadge();
   renderInvitationToast();
}

function updateInvitationCard(card, invitation) {
   const label = invitation.label;
   const text = invitation.incoming ? `${label} invited you.` : `Invitation sent to ${label}.`;
   if (card.firstElementChild.textContent === text) {
      return;
   }
   card.firstElementChild.textContent = text;
   if (invitation.incoming) {
      const [accept, decline] = card.querySelectorAll("button");
      card.setAttribute("aria-label", text);
      accept.setAttribute("aria-label", `Accept Invitation from ${label}`);
      decline.setAttribute("aria-label", `Decline Invitation from ${label}`);
   }
}

function renderInvitationToast() {
   const invitation = invitations.get(toastInvitationId);
   const visible = isInvitationVisible(invitation);
   const restoreFocus = !visible && invitationToast.contains(document.activeElement);
   invitationToast.hidden = !visible;
   invitationToastTitle.textContent = visible ? `${invitation.label} invited you` : "";
   if (restoreFocus) {
      privateViewButton.focus();
   }
}

function recordEndNotice(id, notice) {
   if ((notice.expiresAt === undefined || notice.expiresAt > Date.now())
       && endNotices.get(id)?.message !== notice.message) {
      announce(notice.message);
   }
   endNotices.set(id, notice);
   renderEndNotices();
}

function refreshExpiredEndNotices() {
   const now = Date.now();
   if ([...endNotices.values()].some(notice => notice.expiresAt <= now)) {
      renderEndNotices();
   }
}

function renderEndNotices() {
   clearTimeout(expiryTimer);
   const focused = document.activeElement;
   const focusedNoticeId = focused?.closest("[data-end-notice]")?.dataset.endNotice;
   const rendered = new Map([...noticeList.children].map(card => [card.dataset.noticeId, card]));
   let focusTarget;
   let nextExpiry = Infinity;
   const now = Date.now();
   for (const [id, notice] of endNotices) {
      if (notice.expiresAt <= now) {
         endNotices.delete(id);
         forgetConversation(id, true);
         continue;
      }
      const previous = rendered.get(id);
      let card = previous;
      if (!card || card.firstChild.textContent !== notice.message
          || card.hasAttribute("data-end-notice") !== Boolean(notice.acknowledge)) {
         card = createEndNoticeCard(id, notice);
         if (previous) {
            previous.replaceWith(card);
         } else {
            noticeList.append(card);
         }
      }
      rendered.delete(id);
      if (notice.acknowledge) {
         const dismiss = card.querySelector("button");
         dismiss.disabled = !privateReady;
         if (id === focusedNoticeId) {
            focusTarget = focused.tagName === "BUTTON" && !dismiss.disabled ? dismiss : card;
         }
      }
      nextExpiry = Math.min(nextExpiry, notice.expiresAt ?? Infinity);
   }
   for (const card of rendered.values()) {
      card.remove();
   }
   if (Number.isFinite(nextExpiry)) {
      expiryTimer = setTimeout(renderEndNotices, Math.max(0, nextExpiry - now));
   }
   const firstOwedNotice = noticeList.querySelector("[data-end-notice]");
   endNoticeIndicator.hidden = !firstOwedNotice;
   if (focusedNoticeId) {
      const target = focusTarget ?? firstOwedNotice ?? privateViewButton;
      if (target !== document.activeElement) {
         target.focus();
      }
   } else if (!firstOwedNotice && focused === endNoticeIndicator) {
      privateViewButton.focus();
   }
}

function createEndNoticeCard(id, notice) {
   const card = document.createElement("div");
   card.className = "conversation-card";
   card.dataset.noticeId = id;
   card.append(notice.message);
   if (notice.acknowledge) {
      card.dataset.endNotice = id;
      card.tabIndex = -1;
      card.setAttribute("role", "group");
      card.setAttribute("aria-label", notice.message);
      card.append(conversationButton("Dismiss notice", () => publishConversation("dismiss", id)));
   }
   return card;
}

function updateConversationBadge() {
   const incoming = [...invitations.values()].filter(invitation => invitation.incoming && isInvitationVisible(invitation)).length;
   const label = ["Conversation"];
   invitationCount.textContent = incoming;
   invitationCount.hidden = incoming === 0;
   if (incoming) {
      label.push(`${incoming} pending ${incoming === 1 ? "Invitation" : "Invitations"}`);
   }
   if (!privateUnreadDot.hidden) {
      label.push("unread Conversation messages");
   }
   privateViewButton.setAttribute("aria-label", label.join(", "));
}

function conversationButton(label, action, accessibleLabel = label) {
   const button = document.createElement("button");
   button.type = "button";
   button.className = "secondary";
   button.textContent = label;
   button.setAttribute("aria-label", accessibleLabel);
   button.addEventListener("click", action);
   return button;
}
