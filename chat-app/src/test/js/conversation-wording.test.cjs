"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

function harness() {
   const nodes = new Map();
   const document = new EventTarget();
   document.querySelector = key => {
      if (!nodes.has(key)) nodes.set(key, Object.assign(new EventTarget(), {
         value: "", hidden: false, focus() {}, setAttribute() {}
      }));
      return nodes.get(key);
   };
   const forms = new Map();
   const rendered = [];
   const received = [];
   const context = vm.createContext({
      document, clearTimeout() {},
      selectedRoom: "general", confirmedRoom: "general", roomSwitchPending: false,
      ui: {
         setWording(id, value) { forms.set(id, value ?? "neutral"); },
         labelsChanged() {}
      },
      renderFoolView() { rendered.push(forms.get("peer")); },
      writeConversationStorage() {}, clearMessageList() {},
      renderMessage(message) { received.push(message); }
   });
   vm.runInContext(readFileSync(path.join(__dirname, "../../main/resources/static/conversation.js"), "utf8"), context);
   vm.runInContext(`
      renderPrivateTitle = () => {};
      renderEndNotices = () => {};
      renderInvitations = () => {};
      renderConversationRoster = () => {};
      updatePrivateControls = () => {};
      setPrivateUnread = () => {};
      showChatView = () => {};
      isInvitationVisible = () => false;
      isChatViewVisible = () => true;
      privateReady = true;
   `, context);
   return { forms, rendered, received, accept: context.handleConversationEvent };
}

test("conversation restoration hydrates the peer before rendering an existing game", () => {
   const h = harness();
   h.accept({ type: "conversation-open", id: "conversation", data: "Саша", participantId: "peer", russianWording: "feminine" });
   assert.equal(h.forms.get("peer"), "feminine");
   assert.deepEqual(h.rendered, ["feminine"]);
   h.accept({ type: "conversation-open", id: "conversation", data: "Саша", participantId: "peer" });
   assert.equal(h.forms.get("peer"), "neutral", "older payloads have a neutral default");
});

test("rosters, invitations and restored messages hydrate by identity without rewriting typed text", () => {
   const h = harness();
   h.accept({ type: "conversation-roster", id: "general", data: [
      { id: "first", label: "Саша", russianWording: "masculine" },
      { id: "second", label: "Саша", russianWording: "feminine" }
   ] });
   assert.equal(h.forms.get("first"), "masculine");
   assert.equal(h.forms.get("second"), "feminine");
   h.accept({ type: "conversation-invitation", id: "invitation", data: {
      id: "peer", label: "Саша", roomId: "general", russianWording: "feminine"
   } });
   assert.equal(h.forms.get("peer"), "feminine");
   h.accept({ type: "conversation-open", id: "conversation", data: "Саша", participantId: "peer", russianWording: "feminine" });
   const message = { id: 1, participantId: "peer", sender: "Саша", russianWording: "neutral", text: "Я выиграл! <b>{winner}" };
   h.accept({ type: "conversation-message", id: "conversation", data: message });
   assert.equal(h.forms.get("peer"), "neutral");
   assert.equal(h.received[0], message);
   assert.equal(h.received[0].text, "Я выиграл! <b>{winner}");
   h.accept({ type: "conversation-message", id: "conversation", data: { ...message, russianWording: "masculine" } });
   assert.equal(h.received.length, 1, "duplicate transcript deliveries remain ignored");
   assert.equal(h.forms.get("peer"), "neutral");
});
