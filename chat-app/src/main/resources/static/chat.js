"use strict";

const roomList = document.querySelector("#rooms");
const roomName = document.querySelector("#room-name");
const roomUnread = document.querySelector("#room-unread");
const identity = document.querySelector("#identity");
const guest = document.querySelector("#guest");
const identityIcon = document.querySelector("#identity-icon");
const changeName = document.querySelector("#change-name");
const nameDialog = document.querySelector("#name-dialog");
const nameForm = document.querySelector("#name-form");
const displayName = document.querySelector("#display-name");
const nameError = document.querySelector("#name-error");
const cancelName = document.querySelector("#cancel-name");
const saveName = document.querySelector("#save-name");
const status = document.querySelector("#status");
const transcript = document.querySelector("#transcript");
const empty = document.querySelector("#empty");
const messages = document.querySelector("#messages");
const form = document.querySelector("#composer");
const textInput = document.querySelector("#text");
const sendButton = document.querySelector("#send");
const error = document.querySelector("#error");
const retryList = document.querySelector("#unconfirmed");

const roomButtons = new Map();
const drafts = new Map();
const retained = new Map();
const textLimit = 2000;
const roomLabelBatchSize = 150; // Keep each proof batch below Spring's WebSocket frame limit.
const nameReconnectMessage = "Reconnect to save your display name.";
const timestamp = new Intl.DateTimeFormat(undefined, { hour: "numeric", minute: "2-digit" });
let selectedRoom;
let confirmedRoom;
let roomSwitchPending = false;
let joinRequestId;
let joinTimer;
let roomSubscription;
let ready = false;
let pending;
let subscriptionNumber = 0;
let ownParticipantId;
let canChangeName = false;
let pendingName;
let connectionReplaced = false;

const brokerUrl = new URL("/ws", location.href);
brokerUrl.protocol = location.protocol === "https:" ? "wss:" : "ws:";
const client = new StompJs.Client({
   brokerURL: brokerUrl.href,
   reconnectDelay: 1250,
   connectionTimeout: 5000,
   heartbeatIncoming: 5000,
   heartbeatOutgoing: 5000,
   heartbeatStrategy: StompJs.TickerStrategy.Worker,
   discardWebsocketOnCommFailure: true,
   onConnect: () => {
      if (connectionReplaced) {
         return;
      }
      client.subscribe("/user/queue/chat", frame => handleNotice(JSON.parse(frame.body)),
         { id: "chat-control" });
      joinSelectedRoom();
      requestConversationSync();
   },
   onWebSocketClose: () => {
      clearTimeout(joinTimer);
      joinRequestId = undefined;
      roomSubscription = undefined;
      if (connectionReplaced) {
         return;
      }
      if (pendingName) {
         finishNameChange("Save unconfirmed. Your display name will be checked when you reconnect.");
      } else if (nameDialog.open && !nameError.textContent) {
         nameError.textContent = nameReconnectMessage;
      }
      setStatus("disconnected", "Reconnecting");
      disconnectConversationView();
      if (pending) {
         markUnconfirmed(pending);
      }
   },
   onStompError: frame => showError(frame.headers.message || "The chat connection was interrupted.")
});

initialize().catch(() => {
   setStatus("disconnected", "Unavailable");
   showError("Could not load rooms. Refresh the page to try again.");
});
document.addEventListener("visibilitychange", clearRoomUnreadWhenVisible);

async function initialize() {
   client.connectHeaders = await tabCredentials();
   const response = await fetch("/api/rooms");
   if (!response.ok) {
      throw new Error("Could not load rooms");
   }
   const rooms = await response.json();
   if (rooms.length === 0) {
      throw new Error("No available rooms");
   }

   for (const room of rooms) {
      const item = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "room";
      button.textContent = room.name;
      button.addEventListener("click", () => {
         showChatView(false);
         if (room.id !== selectedRoom) {
            selectRoom(room.id);
         } else if (status.dataset.state !== "join-failed") {
            return;
         }
         if (client.connected) {
            joinSelectedRoom();
         }
      });
      roomButtons.set(room.id, button);
      item.append(button);
      roomList.append(item);
   }
   selectRoom(rooms[0].id);
   client.activate();
}

function selectRoom(roomId) {
   if (selectedRoom !== undefined) {
      drafts.set(selectedRoom, textInput.value);
      roomSwitchPending = true;
      hideInvitationsForRoomSwitch();
   }
   selectedRoom = roomId;
   setRoomUnread(false);
   clearConversationRoster();
   textInput.value = drafts.get(roomId) ?? "";
   roomName.textContent = roomButtons.get(roomId).textContent;
   for (const [id, button] of roomButtons) {
      button.setAttribute("aria-current", String(id === roomId));
   }
   ready = false;
   messages.replaceChildren();
   transcript.scrollTop = 0;
   empty.hidden = false;
   showError("");
   updateControls();
}

function isChatViewVisible(view) {
   return !view.hidden && !document.hidden;
}

function clearRoomUnreadWhenVisible() {
   if (isChatViewVisible(roomView)) {
      setRoomUnread(false);
   }
}

function setRoomUnread(unread) {
   roomUnread.hidden = !unread;
   if (unread) {
      roomViewButton.setAttribute("aria-label", "Room, unread messages");
   } else {
      roomViewButton.removeAttribute("aria-label");
   }
}

function joinSelectedRoom() {
   setStatus("joining", "Joining room");
   showError("");
   clearTimeout(joinTimer);
   const previousSubscription = roomSubscription;
   roomSubscription = undefined;
   joinRequestId = crypto.randomUUID();
   try {
      previousSubscription?.unsubscribe();
      client.publish({
         destination: `/app/rooms/${selectedRoom}/join`,
         headers: { "request-id": joinRequestId }
      });
      joinTimer = setTimeout(() => failJoin("Select the room again to retry."), 8000);
   } catch {
      failJoin("The connection was interrupted. Select the room again to retry.");
   }
}

function failJoin(description) {
   clearTimeout(joinTimer);
   joinRequestId = undefined;
   setStatus("join-failed", "Room unavailable");
   showError(description);
}

function handleNotice(notice) {
   if (connectionReplaced) {
      return;
   }
   if (notice.type.startsWith("conversation-")) {
      handleConversationEvent(notice);
      return;
   }
   switch (notice.type) {
      case "joined":
         if (notice.requestId === joinRequestId && notice.roomId === selectedRoom && !roomSubscription) {
            const roomId = notice.roomId;
            const requestId = notice.requestId;
            confirmedRoom = roomId;
            if (roomSwitchPending) {
               roomSwitchPending = false;
               showInvitationsForJoinedRoom();
            }
            updateOwnIdentity(notice);
            roomSubscription = client.subscribe(`/topic/rooms/${roomId}`, frame => {
               if (roomId === selectedRoom && requestId === joinRequestId) {
                  const message = JSON.parse(frame.body);
                  renderMessage(message);
                  const incoming = message.participantId
                     ? message.participantId !== ownParticipantId : message.sender !== guest.textContent;
                  if (incoming && !isChatViewVisible(roomView)) {
                     setRoomUnread(true);
                  }
               }
            }, { id: `room-${++subscriptionNumber}` });
         }
         break;
      case "ready":
         if (notice.requestId === joinRequestId && notice.roomId === selectedRoom && roomSubscription) {
            clearTimeout(joinTimer);
            setStatus("ready", "Connected");
            if (nameError.textContent === nameReconnectMessage) {
               nameError.textContent = "";
            }
            refreshRoomLabels();
         }
         break;
      case "participant-label":
         updateParticipantLabel(notice.participantId, notice.label);
         break;
      case "session-name-changed":
         updateOwnIdentity(notice);
         break;
      case "session-name-error":
         if (pendingName?.requestId === notice.requestId) {
            displayName.setAttribute("aria-invalid", "true");
            finishNameChange(notice.message);
            if (notice.label) {
               updateOwnIdentity(notice);
            }
         }
         break;
      case "accepted":
         finishSend(notice.requestId);
         if (retained.delete(notice.requestId)) {
            renderRetries();
         }
         break;
      case "error": {
         if (joinRequestId && notice.requestId === joinRequestId) {
            failJoin(notice.message);
            break;
         }
         const failed = finishSend(notice.requestId) ?? retained.get(notice.requestId);
         if (failed) {
            retained.delete(notice.requestId);
            const currentRoom = failed.roomId === selectedRoom;
            if (currentRoom && textInput.value === "") {
               textInput.value = failed.text;
            } else {
               retained.set(notice.requestId, { ...failed, rejection: notice.message });
            }
            renderRetries();
         }
         if (failed?.roomId === selectedRoom
             || (!notice.requestId && (!notice.roomId || notice.roomId === selectedRoom))) {
            showError(notice.message);
         }
         updateControls();
         break;
      }
   }
}

function refreshRoomLabels() {
   const proofs = [...new Set([...messages.children].map(item => item.dataset.roomLabelProof).filter(Boolean))];
   try {
      for (let offset = 0; offset < proofs.length; offset += roomLabelBatchSize) {
         client.publish({
            destination: `/app/rooms/${selectedRoom}/labels`,
            headers: { "content-type": "application/json" },
            body: JSON.stringify({ proofs: proofs.slice(offset, offset + roomLabelBatchSize) })
         });
      }
   } catch {
      // The next successful reconnect can request the labels again.
   }
}

function disconnectReplacedTab() {
   connectionReplaced = true;
   clearTimeout(joinTimer);
   joinRequestId = undefined;
   for (const button of roomButtons.values()) {
      button.disabled = true;
   }
   setStatus("replaced", "Connected in another tab");
   finishNameChange();
   if (nameDialog.open) {
      nameDialog.close();
   }
   if (pending) {
      markUnconfirmed(pending);
   }
   void client.deactivate();
}

function setStatus(state, label) {
   ready = state === "ready";
   status.dataset.state = state;
   status.textContent = label;
   updateControls();
}

function updateControls() {
   sendButton.disabled = !ready || Boolean(pending) || textInput.value === "";
   changeName.disabled = !ready;
   saveName.disabled = !ready || Boolean(pendingName);
   for (const button of retryList.querySelectorAll("[data-retry-room]")) {
      button.disabled = !ready || Boolean(pending) || button.dataset.retryRoom !== selectedRoom;
   }
   for (const button of retryList.querySelectorAll("[data-edit-room]")) {
      button.disabled = button.dataset.editRoom !== selectedRoom || textInput.value !== "";
   }
}

changeName.addEventListener("click", () => {
   displayName.value = "";
   nameError.textContent = "";
   displayName.removeAttribute("aria-invalid");
   nameDialog.showModal();
});
cancelName.addEventListener("click", () => nameDialog.close());
nameDialog.addEventListener("cancel", event => {
   if (pendingName) {
      event.preventDefault();
   }
});
nameDialog.addEventListener("close", () => {
   (changeName.hidden || changeName.disabled ? guest : changeName).focus();
});
displayName.addEventListener("input", () => {
   nameError.textContent = "";
   displayName.removeAttribute("aria-invalid");
});

nameForm.addEventListener("submit", event => {
   event.preventDefault();
   if (!ready || !canChangeName || pendingName) {
      return;
   }
   const name = displayName.value.trim();
   let validationError = "";
   if (/guest/i.test(name)) {
      validationError = "A display name cannot contain Guest.";
   } else if (!name || name.length > 48 || [...name].length > 24) {
      validationError = "Enter a display name between 1 and 24 characters.";
   }
   if (validationError) {
      displayName.setAttribute("aria-invalid", "true");
      nameError.textContent = validationError;
      displayName.focus();
      return;
   }
   const requestId = crypto.randomUUID();
   nameError.textContent = "";
   displayName.removeAttribute("aria-invalid");
   const timer = setTimeout(() => {
      finishNameChange("Save unconfirmed. Try again when the connection is ready.");
   }, 8000);
   pendingName = { requestId, timer };
   displayName.readOnly = true;
   cancelName.disabled = true;
   updateControls();
   try {
      client.publish({
         destination: "/app/session/name",
         headers: { "content-type": "application/json" },
         body: JSON.stringify({ requestId, name })
      });
   } catch {
      finishNameChange("The connection was interrupted. Try again after reconnecting.");
   }
});

function finishNameChange(message = "") {
   clearTimeout(pendingName?.timer);
   pendingName = undefined;
   displayName.readOnly = false;
   cancelName.disabled = false;
   nameError.textContent = message;
   if (message && nameDialog.open) {
      displayName.focus();
   }
   updateControls();
}

function updateOwnIdentity({ participantId, label, canChangeName: available }) {
   ownParticipantId = participantId;
   canChangeName = Boolean(available);
   guest.textContent = label;
   identityIcon.textContent = firstVisibleInitial(label);
   identity.hidden = false;
   changeName.hidden = !canChangeName;
   updateParticipantLabel(participantId, label);
   if (!canChangeName && nameDialog.open) {
      finishNameChange();
      nameDialog.close();
   }
}

function updateParticipantLabel(participantId, label) {
   if (!participantId || !label) {
      return;
   }
   for (const item of document.querySelectorAll(".message[data-participant-id]")) {
      if (item.dataset.participantId === participantId) {
         const byline = item.querySelector(".byline strong");
         if (byline.textContent !== label) {
            item.querySelector(".avatar").textContent = avatarLabel(label);
            byline.textContent = label;
         }
      }
   }
   updateConversationParticipantLabel(participantId, label);
}

function showError(description) {
   error.textContent = description;
}

form.addEventListener("submit", event => {
   event.preventDefault();
   const body = textInput.value;
   const refocusComposer = document.activeElement === sendButton;
   if (submitMessage(body, selectedRoom)) {
      textInput.value = "";
      updateControls();
      if (refocusComposer) {
         textInput.focus();
      }
   }
});
textInput.addEventListener("input", () => {
   showError("");
   updateControls();
});

function submitMessage(text, roomId) {
   if (!ready || pending || roomId !== selectedRoom) {
      return false;
   }
   const trimmed = text.trim();
   if (!trimmed || trimmed.length > textLimit * 2 || [...trimmed].length > textLimit) {
      showError("Enter a message between 1 and 2,000 characters.");
      return false;
   }
   const requestId = crypto.randomUUID();
   const attempt = { requestId, roomId, text };
   pending = attempt;
   updateControls();
   showError("");

   try {
      client.publish({
         destination: `/app/rooms/${roomId}/messages`,
         headers: { "content-type": "application/json" },
         body: JSON.stringify({ text: trimmed, requestId })
      });
      attempt.timer = setTimeout(() => markUnconfirmed(attempt), 8000);
   } catch (failure) {
      markUnconfirmed(attempt);
   }
   return true;
}

function finishSend(requestId) {
   if (!pending || pending.requestId !== requestId) {
      return undefined;
   }
   const finished = pending;
   clearTimeout(finished.timer);
   pending = undefined;
   updateControls();
   return finished;
}

function markUnconfirmed(attempt) {
   if (finishSend(attempt.requestId)) {
      retained.set(attempt.requestId, attempt);
      renderRetries();
   }
}

function renderRetries() {
   const focusedButton = document.activeElement;
   const focusKey = focusedButton && retryList.contains(focusedButton) ? focusedButton.dataset.focusKey : null;
   retryList.replaceChildren();
   for (const attempt of retained.values()) {
      const card = document.createElement("div");
      card.className = "retry-card";
      const title = document.createElement("strong");
      const room = roomButtons.get(attempt.roomId).textContent;
      title.textContent = attempt.rejection ? `Send rejected in ${room}` : `Send unconfirmed in ${room}`;
      const body = document.createElement("p");
      body.textContent = attempt.text;
      const retry = document.createElement("button");
      retry.type = "button";
      retry.dataset.focusKey = `retry-${attempt.requestId}`;
      if (attempt.rejection) {
         retry.textContent = "Edit message";
         retry.dataset.editRoom = attempt.roomId;
         retry.addEventListener("click", () => {
            textInput.value = attempt.text;
            discard();
            textInput.focus();
         });
      } else {
         retry.textContent = "Retry";
         retry.dataset.retryRoom = attempt.roomId;
         retry.addEventListener("click", () => {
            if (submitMessage(attempt.text, attempt.roomId)) {
               discard();
               textInput.focus();
            }
         });
      }
      const dismiss = document.createElement("button");
      dismiss.type = "button";
      dismiss.dataset.focusKey = `dismiss-${attempt.requestId}`;
      dismiss.textContent = "Dismiss";
      dismiss.addEventListener("click", discard);
      function discard() {
         retained.delete(attempt.requestId);
         renderRetries();
      }
      card.append(title, body);
      if (attempt.rejection) {
         const reason = document.createElement("p");
         reason.textContent = attempt.rejection;
         card.append(reason);
      }
      card.append(retry, dismiss);
      retryList.append(card);
   }
   updateControls();
   if (focusKey) {
      const replacement = [...retryList.querySelectorAll("button")].find(button =>
         button.dataset.focusKey === focusKey && !button.disabled);
      (replacement ?? textInput).focus();
   }
}

function renderMessage(message, list = messages, scrollArea = transcript, placeholder = empty) {
   const followLatest = scrollArea.scrollHeight - scrollArea.clientHeight - scrollArea.scrollTop <= 8;
   const item = document.createElement("li");
   item.className = "message";
   if (message.participantId) {
      item.dataset.participantId = message.participantId;
   }
   if (message.roomLabelProof) {
      item.dataset.roomLabelProof = message.roomLabelProof;
   }
   const avatar = document.createElement("span");
   avatar.className = "avatar";
   avatar.setAttribute("aria-hidden", "true");
   avatar.textContent = avatarLabel(message.sender);
   const content = document.createElement("div");
   content.className = "message-content";
   const byline = document.createElement("div");
   byline.className = "byline";
   const author = document.createElement("strong");
   author.textContent = message.sender;
   const time = document.createElement("time");
   time.dateTime = message.sentAt;
   time.textContent = timestamp.format(new Date(message.sentAt));
   const body = document.createElement("p");
   body.className = "body";
   body.textContent = message.text;

   byline.append(author, time);
   content.append(byline, body);
   item.append(avatar, content);
   list.append(item);
   placeholder.hidden = true;
   if (followLatest) {
      scrollArea.scrollTop = scrollArea.scrollHeight;
   }
}

function avatarLabel(label) {
   return /^Guest (\d+)$/.exec(label)?.[1] ?? firstVisibleInitial(label);
}

function firstVisibleInitial(label) {
   return label.match(/[^\p{Format}\p{Mark}\p{White_Space}\u115f\u1160\u2800\u3164\uffa0]/u)?.[0].toUpperCase() ?? "";
}
