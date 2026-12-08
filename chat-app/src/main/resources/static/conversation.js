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
const conversationFeedback = new Map();
let roster = [];
let activeConversation;
let toastInvitationId;
let announcedInvitationId;
let announcedEndNoticeId;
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
   if (announcedInvitationId === toastInvitationId) {
      announce("");
   }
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
privateText.addEventListener("input", () => {
   if (conversationFeedback.get(privateError) === "conversation.messageLength"
       && validMessageLength(privateText.value.trim())) {
      setConversationFeedback(privateError, "");
   }
   updatePrivateControls();
});
privateExit.addEventListener("click", () => {
   if (activeConversation && publishConversation("exit", activeConversation.id)) {
      if (document.activeElement === privateExit) {
         privateViewButton.focus();
      }
      exitPending = true;
      exitTimer = setTimeout(() => {
         exitPending = false;
         privateReady = false;
         updatePrivateControls();
         requestConversationSync("conversation.checkExit");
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
   if (!validMessageLength(body)) {
      setConversationFeedback(privateError, "conversation.messageLength");
      return;
   }
   const requestId = privateRetry?.id === activeConversation.id && privateRetry.body === body
      ? privateRetry.requestId : ui.uuid();
   if (publishConversation("send", activeConversation.id, { requestId, text: body })) {
      const timer = setTimeout(() => {
         clearPrivateSend();
         setConversationFeedback(privateError, "conversation.sendUnconfirmed");
         updatePrivateControls();
      }, 8000);
      if (document.activeElement === privateSend) {
         privateText.focus();
      }
      pendingPrivateSend = timer;
      privateRetry = { requestId, body, id: activeConversation.id };
      setConversationFeedback(privateError, "");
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
   const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
   let key = readConversationStorage(conversationKeyName);
   let tabId = readConversationStorage(tabIdName);
   const navigationType = performance.getEntriesByType("navigation")[0]?.type;
   const copiedFromOpener = window.opener && navigationType !== "reload" && navigationType !== "back_forward";
   // An opener can copy sessionStorage even if the original document has released its lock.
   if (!uuid.test(key) || copiedFromOpener || await reserveConversationCredential(key) === false) {
      key = ui.uuid();
      tabId = ui.uuid();
      await reserveConversationCredential(key);
      writeConversationStorage(lastConversationName, null);
   } else if (!uuid.test(tabId)) {
      // The Conversation key still identifies the Participant on the server.
      tabId = ui.uuid();
   }
   // The new tab now owns its credentials. Later navigations in it must resume them.
   window.opener = null;
   writeConversationStorage(conversationKeyName, key);
   writeConversationStorage(tabIdName, tabId);
   ui.restore(key, tabId);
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
   if (typeof foolMotion !== "undefined") {
      foolMotion.cancel();
      renderFoolView();
   }
   ui.labelsChanged();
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
      setConversationFeedback(privateError, "conversation.interrupted");
      return false;
   }
}

function requestConversationSync(message = "conversation.connecting") {
   clearTimeout(syncTimer);
   setConversationFeedback(privateStatus, message);
   if (client.connected) {
      publishConversation("sync", activeConversation?.id ?? readConversationStorage(lastConversationName));
      syncTimer = setTimeout(() => requestConversationSync("conversation.stillConnecting"), 8000);
   }
}

function disconnectConversationView() {
   privateReady = false;
   disconnectFoolView();
   exitPending = false;
   clearTimeout(syncTimer);
   clearTimeout(exitTimer);
   clearPrivateSend();
   setConversationFeedback(privateStatus, "conversation.reconnecting");
   clearMessageList(privateMessages);
   privateEmpty.hidden = true;
   seenLines.clear();
   clearConversationRoster();
   clearInvitations();
   renderEndNotices();
   updatePrivateControls();
}

function handleConversationEvent({ type, id, data, incomingMessage, participantId, code, russianWording }) {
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
         setConversationFeedback(privateStatus, "");
         renderInvitations();
         renderEndNotices();
         updatePrivateControls();
         break;
      case "conversation-roster":
         if (!roomSwitchPending && id === selectedRoom) {
            for (const guest of data) {
               ui.setWording(guest.id, guest.russianWording);
            }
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
         ui.setWording(data.id, data.russianWording);
         const invitation = { participantId: data.id, label: data.label, incoming, roomId };
         invitations.set(id, invitation);
         if (isInvitationVisible(invitation)) {
            announceInvitation(id, invitation);
            setConversationFeedback(privateError, "");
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
               announce(() => ui.error(code, data));
            } else if (announcedInvitationId === id) {
               announce("");
            }
            renderInvitations();
         }
         break;
      }
      case "conversation-open":
         openPrivateConversation(id, data, participantId, russianWording);
         break;
      case "conversation-message":
         if (activeConversation?.id === id && !seenLines.has(data.id)) {
            seenLines.add(data.id);
            if (data.russianWording !== undefined) {
               ui.setWording(data.participantId, data.russianWording);
            }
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
            if (conversationFeedback.get(privateError) === "conversation.sendUnconfirmed") {
               setConversationFeedback(privateError, "");
            }
            updatePrivateControls();
         }
         break;
      case "conversation-ended": {
         clearPrivateConversation(id);
         const message = data.automatic
            ? "conversation.expired"
            : "conversation.ended";
         forgetConversation(id, !data.acknowledge);
         recordEndNotice(id, { message, acknowledge: data.acknowledge, expiresAt: data.expiresAt });
         break;
      }
      case "conversation-unavailable":
         clearPrivateConversation(id);
         forgetConversation(id, true);
         recordEndNotice(id, { message: "conversation.unavailable" });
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
         setConversationFeedback(privateStatus, "conversation.replaced");
         break;
      case "conversation-error":
         // A second Accept can be rejected after the first has already opened the Conversation.
         if (code === "invitationUnavailable" && activeConversation && !invitations.has(id)) {
            break;
         }
         if (id === activeConversation?.id) {
            exitPending = false;
            clearTimeout(exitTimer);
            clearPrivateSend();
         }
         setConversationFeedback(privateError, () => ui.error(code, data));
         updatePrivateControls();
         break;
   }
}

function openPrivateConversation(id, label, participantId, russianWording) {
   const fresh = activeConversation?.id !== id;
   activeConversation = { id, participantId, label };
   ui.setWording(participantId, russianWording);
   ui.labelsChanged();
   renderFoolView();
   exitPending = false;
   clearTimeout(exitTimer);
   writeConversationStorage(lastConversationName, id);
   renderPrivateTitle();
   renderEndNotices();
   setConversationFeedback(privateError, "");
   if (fresh) {
      setPrivateUnread(unreadBeforeOpen === id);
      unreadBeforeOpen = undefined;
      privateText.value = "";
      clearPrivateSend();
      privateRetry = undefined;
   }
   clearMessageList(privateMessages);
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
   const losingFocus = privateComposer.contains(document.activeElement) || document.activeElement === privateExit
      || foolPanel.contains(document.activeElement);
   activeConversation = undefined;
   ui.labelsChanged();
   clearFoolView();
   setPrivateUnread(false);
   exitPending = false;
   clearTimeout(exitTimer);
   renderPrivateTitle();
   renderEndNotices();
   clearMessageList(privateMessages);
   privateEmpty.hidden = true;
   privateText.value = "";
   setConversationFeedback(privateError, "");
   clearPrivateSend();
   privateRetry = undefined;
   seenLines.clear();
   updatePrivateControls();
   if (losingFocus) {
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
   updateFoolControls();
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

function getConversationLabels() {
   if (privateView.hidden) {
      const toast = invitations.get(toastInvitationId);
      return isInvitationVisible(toast) ? [toast.label] : [];
   }
   const labels = activeConversation ? [activeConversation.label] : roster.map(guest => guest.label);
   for (const invitation of invitations.values()) {
      if (isInvitationVisible(invitation)) {
         labels.push(invitation.label);
      }
   }
   return labels;
}

function renderPrivateTitle() {
   privateTitle.textContent = activeConversation
      ? ui.t("conversation.with", { name: ui.name(activeConversation.label) })
      : ui.t("conversation.title");
}

function renderConversationRoster(guests) {
   roster = guests;
   ui.labelsChanged();
   const focus = guestList.contains(document.activeElement) ? document.activeElement.dataset.guestId : null;
   guestList.replaceChildren();
   noGuests.hidden = guests.length > 0;
   for (const guest of guests) {
      const item = document.createElement("li");
      item.className = "conversation-card";
      const label = document.createElement("span");
      label.textContent = ui.name(guest.label);
      const invite = conversationButton(ui.t("conversation.invite"), () => publishConversation("invite", guest.id),
         ui.t("conversation.inviteGuest", { name: label.textContent }));
      invite.dataset.guestId = guest.id;
      item.append(label, invite);
      guestList.append(item);
   }
   if (focus) {
      const replacement = [...guestList.querySelectorAll("button")].find(button => button.dataset.guestId === focus);
      (replacement ?? privateTitle).focus({ preventScroll: true });
   }
}

function updateConversationParticipantLabel(participantId, label) {
   if (activeConversation?.participantId === participantId) {
      activeConversation.label = label;
      renderPrivateTitle();
      renderFoolView();
   }
   const guest = roster.find(guest => guest.id === participantId);
   if (guest && guest.label !== label) {
      guest.label = label;
      renderConversationRoster(roster);
   }
   for (const invitation of invitations.values()) {
      if (invitation.participantId === participantId && invitation.label !== label) {
         invitation.label = label;
         renderInvitations();
         renderConversationFeedback(announcement);
      }
   }
   ui.labelsChanged();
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
   announce(invitation.incoming
      ? () => ui.t("conversation.received", { name: ui.name(invitation.label) })
      : "conversation.sent", id);
}

function announce(text, invitationId) {
   announcedInvitationId = invitationId;
   announcedEndNoticeId = undefined;
   setConversationFeedback(announcement, text);
}

function setConversationFeedback(element, message) {
   conversationFeedback.set(element, message);
   renderConversationFeedback(element);
}

function renderConversationFeedback(element) {
   const message = conversationFeedback.get(element);
   const text = typeof message === "function" ? message() : message ? ui.t(message) : "";
   if (element.textContent !== text) {
      element.textContent = text;
   }
}

function renderInvitations() {
   ui.labelsChanged();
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
         card.append(conversationButton(ui.t("conversation.accept"), () => publishConversation("accept", id)),
            conversationButton(ui.t("conversation.decline"), () => publishConversation("decline", id)));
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
   const name = ui.name(invitation.label);
   const text = ui.t(invitation.incoming ? "conversation.invitedYou" : "conversation.sentTo", { name });
   card.firstElementChild.textContent = text;
   if (invitation.incoming) {
      const [accept, decline] = card.querySelectorAll("button");
      card.setAttribute("aria-label", text);
      accept.textContent = ui.t("conversation.accept");
      decline.textContent = ui.t("conversation.decline");
      accept.setAttribute("aria-label", ui.t("conversation.acceptFrom", { name }));
      decline.setAttribute("aria-label", ui.t("conversation.declineFrom", { name }));
   }
}

function renderInvitationToast() {
   const invitation = invitations.get(toastInvitationId);
   const visible = isInvitationVisible(invitation);
   const restoreFocus = !visible && invitationToast.contains(document.activeElement);
   invitationToast.hidden = !visible;
   ui.labelsChanged();
   invitationToastTitle.textContent = visible ? ui.t("conversation.toast", { name: ui.name(invitation.label) }) : "";
   if (restoreFocus) {
      privateViewButton.focus();
   }
}

function recordEndNotice(id, notice) {
   if ((notice.expiresAt === undefined || notice.expiresAt > Date.now())
       && endNotices.get(id)?.message !== notice.message) {
      announce(() => endNoticeText(id, notice));
      announcedEndNoticeId = id;
   }
   endNotices.set(id, notice);
   renderEndNotices();
}

function endNoticeText(id, notice) {
   const historical = activeConversation && activeConversation.id !== id;
   return ui.t(historical ? notice.message.replace("conversation.", "conversation.previous.") : notice.message);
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
      if (!card || card.firstChild.textContent !== endNoticeText(id, notice)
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
   if (announcedEndNoticeId !== undefined && !endNotices.has(announcedEndNoticeId)) {
      announce("");
   } else if (announcedEndNoticeId !== undefined) {
      renderConversationFeedback(announcement);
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
   const message = endNoticeText(id, notice);
   card.append(message);
   if (notice.acknowledge) {
      card.dataset.endNotice = id;
      card.tabIndex = -1;
      card.setAttribute("role", "group");
      card.setAttribute("aria-label", message);
      card.append(conversationButton(ui.t("conversation.dismiss"), () => publishConversation("dismiss", id)));
   }
   return card;
}

function updateConversationBadge() {
   const incoming = [...invitations.values()].filter(invitation => invitation.incoming && isInvitationVisible(invitation)).length;
   const label = [ui.t("conversation.title")];
   invitationCount.textContent = incoming;
   invitationCount.hidden = incoming === 0;
   if (incoming) {
      const form = new Intl.PluralRules(ui.lang).select(incoming);
      label.push(ui.t(`conversation.pending.${form}`, { count: incoming }));
   }
   if (!privateUnreadDot.hidden) {
      label.push(ui.t("conversation.unread"));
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

function renderConversationLanguage() {
   renderPrivateTitle();
   renderConversationRoster(roster);
   renderInvitations();
   renderEndNotices();
   for (const element of conversationFeedback.keys()) {
      renderConversationFeedback(element);
   }
}

document.addEventListener("languagechange", renderConversationLanguage);
document.addEventListener("identitychange", renderConversationLanguage);
