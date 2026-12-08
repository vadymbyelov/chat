"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

test("focus follows a remotely finished game and a disconnected table", () => {
   const document = new EventTarget();
   class Control extends EventTarget {
      dataset = {};
      children = [];
      append(child) { this.children.push(child); }
      replaceChildren() { this.children = []; }
      contains(element) { return element === this || this.children.some(child => child.contains(element)); }
      setAttribute() {}
      focus() { document.activeElement = this; }
   }
   const elements = new Map();
   document.querySelector = selector => {
      if (!elements.has(selector)) elements.set(selector, new Control());
      return elements.get(selector);
   };
   const privateViewButton = new Control();
   const context = vm.createContext({
      document, clearTimeout, privateViewButton, connectionReplaced: false,
      privateReady: true, exitPending: false, ownLabel: "Guest 1", ownParticipantId: "self",
      activeConversation: { id: "conversation", label: "Guest 2", participantId: "peer" },
      privateView: { classList: { toggle() {} } },
      conversationButton: () => new Control(),
      ui: { t: key => key, name: name => name, resultClause: (action, name) => action + ": " + name }
   });
   const source = readFileSync(path.join(__dirname, "../../main/resources/static/fool.js"), "utf8");
   vm.runInContext(source, context);

   const panel = document.querySelector("#fool-panel");
   const toggle = document.querySelector("#fool-toggle");
   const heading = document.querySelector("#fool-heading");
   panel.append(toggle);
   panel.append(heading);
   toggle.focus();
   context.handleFoolEvent({
      type: "fool-view", id: "conversation",
      data: { revision: 2, peerOnline: true, seat: 0,
         game: { phase: "finished", result: { winner: 0, reason: "resign" } } }
   });
   assert.equal(toggle.hidden, true);
   assert.equal(document.activeElement, heading);

   context.clearFoolView();
   assert.equal(panel.hidden, true);
   assert.equal(document.activeElement, privateViewButton);
});
