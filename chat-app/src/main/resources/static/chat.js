"use strict";

ui.add({
   roomConnecting: ["Connecting", "Подключение"],
   roomJoining: ["Joining room", "Вход в комнату"],
   roomConnected: ["Connected", "Подключено"],
   roomReconnecting: ["Reconnecting", "Повторное подключение"],
   roomLoadUnavailable: ["Unavailable", "Недоступно"],
   roomJoinUnavailable: ["Room unavailable", "Комната недоступна"],
   roomReplaced: ["Connected in another tab", "Подключено в другой вкладке"],
   roomUnread: ["Room, unread messages", "Комната, есть непрочитанные сообщения"],
   nameReconnect: ["Reconnect to save your display name.", "Чтобы сохранить имя, восстановите соединение."],
   nameUnconfirmedReconnect: ["Save unconfirmed. Your display name will be checked when you reconnect.", "Сохранение не подтверждено. Имя будет проверено после восстановления соединения."],
   nameRetry: ["You can try saving your name again.", "Попробуйте сохранить имя ещё раз."],
   nameUnconfirmed: ["Save unconfirmed. Try again when the connection is ready.", "Сохранение не подтверждено. Повторите попытку после подключения."],
   nameInterrupted: ["The connection was interrupted. Try again after reconnecting.", "Соединение прервано. Повторите попытку после подключения."],
   roomInterrupted: ["The chat connection was interrupted.", "Соединение с чатом прервано."],
   roomLoadFailed: ["Could not load rooms. Refresh the page to try again.", "Не удалось загрузить комнаты. Обновите страницу и попробуйте снова."],
   roomRetryJoin: ["Select the room again to retry.", "Чтобы повторить попытку, выберите комнату ещё раз."],
   roomInterruptedJoin: ["The connection was interrupted. Select the room again to retry.", "Соединение прервано. Выберите комнату ещё раз."],
   roomRejected: ["Send rejected in {room}", "Отправка отклонена в комнате «{room}»"],
   roomUnconfirmed: ["Send unconfirmed in {room}", "Отправка не подтверждена в комнате «{room}»"],
   roomEditMessage: ["Edit message", "Изменить сообщение"],
   roomRetry: ["Retry", "Повторить"],
   roomDismiss: ["Dismiss", "Закрыть"]
});

const roomList = document.querySelector("#rooms");
const roomName = document.querySelector("#room-name");
const roomUnread = document.querySelector("#room-unread");
const identity = document.querySelector("#identity");
const guest = document.querySelector("#guest");
const identityIcon = document.querySelector("#identity-icon");
const changeName = document.querySelector("#change-name");
const changeWording = document.querySelector("#change-wording");
const nameFields = document.querySelector("#name-fields");
const wordingDetails = document.querySelector("#russian-wording");
const wordingOptions = document.querySelector("#wording-options");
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
const transcriptAuthors = new Map([[messages, new Map()], [privateMessages, new Map()]]);
const retained = new Map();
const textLimit = 2000;
const roomLabelBatchSize = 150; // Keep each proof batch below Spring's WebSocket frame limit.
let statusKey = "roomConnecting";
let roomFeedback;
let nameFeedback;
let ownLabel;
let roomCredential;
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
let nameDialogMode = "name";
let ownWording = "neutral";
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
      client.subscribe("/user/queue/fool", frame => handleFoolEvent(JSON.parse(frame.body)),
         { id: "fool-control" });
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
         finishNameChange("nameUnconfirmedReconnect");
      } else if (nameDialog.open && !nameError.textContent) {
         setNameFeedback("nameReconnect");
      }
      setStatus("disconnected", "roomReconnecting");
      disconnectConversationView();
      if (pending) {
         markUnconfirmed(pending);
      }
   },
   onStompError: frame => {
      const code = frame.headers["error-code"];
      showError(code ? { code, message: frame.headers.message } : "roomInterrupted");
   }
});

ui.enableSelectors();
let initialization;
let deactivation;
let pageSuspended = false;
activateChat();
document.addEventListener("prerenderingchange", activateChat);
window.addEventListener("online", activateChat);
document.addEventListener("visibilitychange", () => {
   clearRoomUnreadWhenVisible();
   if (!initialization) {
      activateChat();
   }
});
window.addEventListener("pagehide", () => {
   pageSuspended = true;
   if (client.active) {
      deactivation = client.deactivate({ force: true });
   }
});
window.addEventListener("pageshow", () => {
   pageSuspended = false;
   activateChat();
});

async function activateChat() {
   // A speculative load must not create an invite target before the tab is shown.
   if (pageSuspended || connectionReplaced || (!initialization && (document.hidden || document.prerendering))) {
      return;
   }
   try {
      initialization ??= initialize().catch(error => {
         initialization = undefined;
         throw error;
      });
      await initialization;
      await deactivation;
      if (!pageSuspended && !connectionReplaced && !client.active) {
         client.activate();
      }
   } catch {
      setStatus("disconnected", "roomLoadUnavailable");
      showError("roomLoadFailed");
   }
}

async function initialize() {
   if (!client.connectHeaders["conversation-key"]) {
      client.connectHeaders = await tabCredentials();
   }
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
      button.textContent = ui.room(room.id);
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
   roomCredential = client.connectHeaders["conversation-key"];
   const savedRoom = readConversationStorage("local-chat.room");
   const restored = rooms.find(room => savedRoom === `${roomCredential}/${room.id}`);
   selectRoom(restored?.id ?? rooms[0].id);
}

function selectRoom(roomId) {
   if (selectedRoom !== undefined) {
      drafts.set(selectedRoom, textInput.value);
      textInput.value = drafts.get(roomId) ?? "";
      roomSwitchPending = true;
      hideInvitationsForRoomSwitch();
   }
   selectedRoom = roomId;
   writeConversationStorage("local-chat.room", `${roomCredential}/${roomId}`);
   setRoomUnread(false);
   clearConversationRoster();
   roomName.textContent = roomButtons.get(roomId).textContent;
   for (const [id, button] of roomButtons) {
      button.setAttribute("aria-current", String(id === roomId));
   }
   ready = false;
   clearMessageList(messages);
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
      roomViewButton.setAttribute("aria-label", ui.t("roomUnread"));
   } else {
      roomViewButton.removeAttribute("aria-label");
   }
}

function joinSelectedRoom() {
   setStatus("joining", "roomJoining");
   showError("");
   clearTimeout(joinTimer);
   const previousSubscription = roomSubscription;
   roomSubscription = undefined;
   joinRequestId = ui.uuid();
   try {
      previousSubscription?.unsubscribe();
      client.publish({
         destination: `/app/rooms/${selectedRoom}/join`,
         headers: { "request-id": joinRequestId }
      });
      joinTimer = setTimeout(() => failJoin("roomRetryJoin"), 8000);
   } catch {
      failJoin("roomInterruptedJoin");
   }
}

function failJoin(description) {
   clearTimeout(joinTimer);
   joinRequestId = undefined;
   setStatus("join-failed", "roomJoinUnavailable");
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
                     ? message.participantId !== ownParticipantId : message.sender !== ownLabel;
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
            setStatus("ready", "roomConnected");
            if (nameFeedback === "nameReconnect") {
               setNameFeedback("");
            } else if (nameFeedback === "nameUnconfirmedReconnect" && canChangeName) {
               setNameFeedback("nameRetry");
            }
            refreshRoomLabels();
         }
         break;
      case "participant-label":
         updateParticipantLabel(notice.participantId, notice.label, notice.russianWording);
         break;
      case "session-name-changed":
         updateOwnIdentity(notice);
         break;
      case "session-wording-changed": {
         const saved = pendingName?.requestId === notice.requestId && pendingName.mode === "wording";
         updateOwnIdentity(notice);
         if (saved) {
            finishNameChange();
            nameDialog.close();
         }
         break;
      }
      case "session-wording-error":
         if (pendingName?.requestId === notice.requestId && pendingName.mode === "wording") {
            finishNameChange(notice);
            if (notice.label) {
               updateOwnIdentity(notice);
            }
         }
         break;
      case "session-name-error":
         if (pendingName?.requestId === notice.requestId) {
            displayName.setAttribute("aria-invalid", "true");
            finishNameChange(notice);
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
            failJoin(notice);
            break;
         }
         const failed = finishSend(notice.requestId) ?? retained.get(notice.requestId);
         if (failed) {
            retained.delete(notice.requestId);
            const currentRoom = failed.roomId === selectedRoom;
            if (currentRoom && textInput.value === "") {
               textInput.value = failed.text;
            } else {
               retained.set(notice.requestId, { ...failed, rejection: notice });
            }
            renderRetries();
         }
         if (failed?.roomId === selectedRoom
             || (!notice.requestId && (!notice.roomId || notice.roomId === selectedRoom))) {
            showError(notice);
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
   setStatus("replaced", "roomReplaced");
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
   statusKey = label;
   status.textContent = ui.t(statusKey);
   updateControls();
}

function updateControls() {
   sendButton.disabled = !ready || Boolean(pending) || textInput.value === "";
   changeName.disabled = !ready;
   changeWording.disabled = !ready;
   wordingOptions.disabled = Boolean(pendingName);
   const disableSave = !ready || Boolean(pendingName);
   if (disableSave && document.activeElement === saveName) {
      (nameDialogMode === "name" ? displayName : wordingDetails.querySelector("summary")).focus();
   }
   saveName.disabled = disableSave;
   for (const button of retryList.querySelectorAll("[data-retry-room]")) {
      button.disabled = !ready || Boolean(pending) || button.dataset.retryRoom !== selectedRoom;
   }
   for (const button of retryList.querySelectorAll("[data-edit-room]")) {
      button.disabled = button.dataset.editRoom !== selectedRoom || textInput.value !== "";
   }
}

function openIdentityEditor(mode) {
   nameDialogMode = mode;
   nameFields.hidden = mode !== "name";
   displayName.value = "";
   wordingDetails.open = false;
   for (const option of wordingOptions.querySelectorAll("input")) {
      option.checked = option.value === ownWording;
   }
   setNameFeedback("");
   displayName.removeAttribute("aria-invalid");
   renderIdentityEditor();
   nameDialog.showModal();
   if (mode === "wording") {
      wordingDetails.querySelector("summary").focus();
   }
}

function renderIdentityEditor() {
   const editingName = nameDialogMode === "name";
   for (const [id, key] of [["name-title", editingName ? "nameTitle" : "wordingProfile"],
      ["name-help", editingName ? "nameHelp" : "wordingEditHelp"],
      ["save-name", editingName ? "save" : "wordingSave"]]) {
      const node = document.querySelector("#" + id);
      node.dataset.text = key;
      node.textContent = ui.t(key);
   }
   const exampleName = editingName ? displayName.value.trim() || ui.name(ownLabel || "Guest 7")
      : ui.name(ownLabel || "Guest 7");
   for (const example of document.querySelectorAll("[data-wording-example]")) {
      example.textContent = example.dataset.wordingExample === "neutral" ? "Победа: " + exampleName
         : exampleName + (example.dataset.wordingExample === "feminine" ? " победила" : " победил");
   }
}

changeName.addEventListener("click", () => openIdentityEditor("name"));
changeWording.addEventListener("click", () => openIdentityEditor("wording"));
cancelName.addEventListener("click", () => nameDialog.close());
nameDialog.addEventListener("cancel", event => {
   if (pendingName) {
      event.preventDefault();
   }
});
nameDialog.addEventListener("close", () => {
   const opener = nameDialogMode === "wording" ? changeWording : changeName;
   (opener.hidden || opener.disabled ? guest : opener).focus();
});
displayName.addEventListener("input", () => {
   renderIdentityEditor();
   setNameFeedback(ready ? "" : "nameReconnect");
   displayName.removeAttribute("aria-invalid");
});

nameForm.addEventListener("submit", event => {
   event.preventDefault();
   if (!ready || (nameDialogMode === "name" && !canChangeName) || pendingName) {
      return;
   }
   const name = displayName.value.trim();
   const visibleName = ui.visibleName(name);
   let validationError = "";
   if (/guest/i.test(visibleName)) {
      validationError = "nameGuestReserved";
   } else if (/^гость [0-9]+$/iu.test(visibleName)) {
      validationError = "nameRussianReserved";
   } else if (!name || name.length > 48 || [...name].length > 24) {
      validationError = "nameLength";
   }
   if (nameDialogMode === "name" && validationError) {
      displayName.setAttribute("aria-invalid", "true");
      setNameFeedback(validationError);
      displayName.focus();
      return;
   }
   const requestId = ui.uuid();
   setNameFeedback("");
   displayName.removeAttribute("aria-invalid");
   const timer = setTimeout(() => {
      finishNameChange("nameUnconfirmed");
   }, 8000);
   pendingName = { requestId, timer, mode: nameDialogMode };
   displayName.readOnly = true;
   cancelName.disabled = true;
   updateControls();
   try {
      client.publish({
         destination: nameDialogMode === "name" ? "/app/session/name" : "/app/session/wording",
         headers: { "content-type": "application/json" },
         body: JSON.stringify({ requestId, ...(nameDialogMode === "name" ? { name } : {}),
            russianWording: wordingOptions.querySelector("input:checked").value })
      });
   } catch {
      finishNameChange("nameInterrupted");
   }
});

function finishNameChange(message = "") {
   clearTimeout(pendingName?.timer);
   pendingName = undefined;
   displayName.readOnly = false;
   cancelName.disabled = false;
   setNameFeedback(message);
   if (message && nameDialog.open) {
      (nameDialogMode === "name" ? displayName : wordingDetails.querySelector("summary")).focus();
   }
   updateControls();
}

function updateOwnIdentity({ participantId, label, canChangeName: available, russianWording }) {
   ownWording = ["masculine", "feminine"].includes(russianWording) ? russianWording : "neutral";
   ownParticipantId = participantId;
   canChangeName = Boolean(available);
   identity.hidden = false;
   changeName.hidden = !canChangeName;
   changeWording.hidden = false;
   updateParticipantLabel(participantId, label, ownWording);
   if (!canChangeName && nameDialog.open && nameDialogMode === "name") {
      finishNameChange();
      nameDialog.close();
   }
}

function updateParticipantLabel(participantId, label, russianWording) {
   if (participantId && russianWording !== undefined) {
      ui.setWording(participantId, russianWording);
      if (participantId === ownParticipantId) {
         ownWording = russianWording;
      }
   }
   if (!participantId || !label) {
      return;
   }
   if (participantId === ownParticipantId) {
      ownLabel = label;
      renderOwnLabel();
      if (nameDialog.open) {
         renderIdentityEditor();
      }
      renderFoolView();
   }
   for (const item of document.querySelectorAll(".message[data-participant-id]")) {
      if (item.dataset.participantId === participantId) {
         item.dataset.sender = label;
         renderMessageLabel(item);
      }
   }
   for (const authors of transcriptAuthors.values()) {
      if (authors.has(participantId)) {
         authors.set(participantId, label);
      }
   }
   updateConversationParticipantLabel(participantId, label);
   ui.labelsChanged();
}

function renderOwnLabel() {
   if (ownLabel) {
      guest.textContent = ui.name(ownLabel);
      identityIcon.textContent = firstVisibleInitial(guest.textContent);
   }
}

function renderMessageLabel(item) {
   const label = item.dataset.sender;
   item.querySelector(".avatar").textContent = avatarLabel(label);
   item.querySelector(".byline strong").textContent = ui.name(label);
}

function getChatLabels() {
   const visibleList = roomView.hidden ? privateMessages : messages;
   const labels = [...transcriptAuthors.get(visibleList).values()];
   if (ownLabel) {
      labels.push(ownLabel);
   }
   return labels;
}

function renderChatNames() {
   renderOwnLabel();
   for (const item of document.querySelectorAll(".message[data-sender]")) {
      renderMessageLabel(item);
   }
}

function feedbackText(feedback) {
   if (!feedback) {
      return "";
   }
   return typeof feedback === "string" ? ui.t(feedback) : ui.error(feedback.code, feedback.message);
}

function setNameFeedback(feedback) {
   nameFeedback = feedback;
   const wordingFeedback = nameDialogMode === "wording" && typeof feedback === "string"
      && feedback.startsWith("name") ? feedback.replace(/^name/, "wording") : feedback;
   nameError.textContent = feedbackText(wordingFeedback);
}

function showError(feedback) {
   roomFeedback = feedback;
   error.textContent = feedbackText(feedback);
}

function refreshMessageTimes() {
   for (const time of document.querySelectorAll(".message time")) {
      const label = ui.time(time.dateTime);
      if (time.textContent !== label) {
         time.textContent = label;
      }
   }
}

window.addEventListener("focus", refreshMessageTimes);
document.addEventListener("identitychange", renderChatNames);
document.addEventListener("languagechange", () => {
   for (const [id, button] of roomButtons) {
      button.textContent = ui.room(id);
   }
   if (selectedRoom) {
      roomName.textContent = ui.room(selectedRoom);
   }
   status.textContent = ui.t(statusKey);
   setRoomUnread(!roomUnread.hidden);
   renderChatNames();
   refreshMessageTimes();
   showError(roomFeedback);
   setNameFeedback(nameFeedback);
   renderIdentityEditor();
   renderRetries();
});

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
   if ((roomFeedback === "messageLength" || roomFeedback?.code === "messageLength")
       && validMessageLength(textInput.value.trim())) {
      showError("");
   }
   updateControls();
});

function validMessageLength(trimmed) {
   if (!trimmed.length || trimmed.length > textLimit * 2) {
      return false;
   }
   return trimmed.length <= textLimit || [...trimmed].length <= textLimit;
}

function submitMessage(text, roomId) {
   if (!ready || pending || roomId !== selectedRoom) {
      return false;
   }
   const trimmed = text.trim();
   if (!validMessageLength(trimmed)) {
      showError("messageLength");
      return false;
   }
   const requestId = ui.uuid();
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
      title.textContent = ui.t(attempt.rejection ? "roomRejected" : "roomUnconfirmed", { room });
      const body = document.createElement("p");
      body.textContent = attempt.text;
      const retry = document.createElement("button");
      retry.type = "button";
      retry.dataset.focusKey = `retry-${attempt.requestId}`;
      if (attempt.rejection) {
         retry.textContent = ui.t("roomEditMessage");
         retry.dataset.editRoom = attempt.roomId;
         retry.addEventListener("click", () => {
            textInput.value = attempt.text;
            discard();
            textInput.focus();
         });
      } else {
         retry.textContent = ui.t("roomRetry");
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
      dismiss.textContent = ui.t("roomDismiss");
      dismiss.addEventListener("click", discard);
      function discard() {
         retained.delete(attempt.requestId);
         renderRetries();
      }
      card.append(title, body);
      if (attempt.rejection) {
         const reason = document.createElement("p");
         reason.textContent = feedbackText(attempt.rejection);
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

function clearMessageList(list) {
   list.replaceChildren();
   transcriptAuthors.get(list).clear();
   ui.labelsChanged();
}

function renderMessage(message, list = messages, scrollArea = transcript, placeholder = empty) {
   const followLatest = scrollArea.scrollHeight - scrollArea.clientHeight - scrollArea.scrollTop <= 8;
   const item = document.createElement("li");
   item.className = "message";
   item.dataset.sender = message.sender;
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
   author.textContent = ui.name(message.sender);
   const time = document.createElement("time");
   time.dateTime = message.sentAt;
   time.textContent = ui.time(message.sentAt);
   const body = document.createElement("p");
   body.className = "body";
   body.textContent = message.text;

   byline.append(author, time);
   content.append(byline, body);
   item.append(avatar, content);
   list.append(item);
   const authors = transcriptAuthors.get(list);
   const authorKey = message.participantId || message.sender;
   if (authors.get(authorKey) !== message.sender) {
      authors.set(authorKey, message.sender);
      ui.labelsChanged();
   }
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
