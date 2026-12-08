"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

test("retained end notices identify an earlier conversation and keep their dismissal target", () => {
   const document = Object.assign(new EventTarget(), { documentElement: {} });
   class Element extends EventTarget {
      dataset = {};
      children = [];
      attributes = {};
      append(...nodes) {
         for (const node of nodes) {
            const child = typeof node === "string" ? { textContent: node } : node;
            child.parent = this;
            this.children.push(child);
         }
      }
      get firstChild() { return this.children[0]; }
      setAttribute(key, value) { this.attributes[key] = value; }
      hasAttribute(key) {
         return key === "data-end-notice" ? this.dataset.endNotice !== undefined : key in this.attributes;
      }
      querySelector(selector) {
         return this.children.find(child => selector === "button" ? child.tagName === "BUTTON"
            : child.dataset?.endNotice !== undefined) ?? null;
      }
      replaceWith(node) {
         const index = this.parent.children.indexOf(this);
         this.parent.children[index] = node;
         node.parent = this.parent;
      }
      remove() { this.parent.children = this.parent.children.filter(child => child !== this); }
      focus() { document.activeElement = this; }
   }
   const elements = new Map();
   document.querySelector = selector => {
      if (!elements.has(selector)) elements.set(selector, new Element());
      return elements.get(selector);
   };
   document.querySelectorAll = () => [];
   document.createElement = tag => Object.assign(new Element(), { tagName: tag.toUpperCase() });
   const published = [];
   const storage = new Map();
   const context = vm.createContext({
      document, Event, Date,
      setTimeout: () => 1, clearTimeout() {},
      sessionStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value) },
      client: { connected: true, publish: command => published.push(JSON.parse(command.body)) }
   });
   for (const file of ["ui.js", "conversation-text.js", "conversation.js"]) {
      vm.runInContext(readFileSync(path.join(__dirname, "../../main/resources/static", file), "utf8"), context);
   }
   // Only the retained-notice surface is represented by this fixture.
   vm.runInContext(`
      renderPrivateTitle = () => {};
      renderConversationRoster = () => {};
      renderInvitations = () => {};
      forgetConversation = () => {};
      privateReady = true;
      endNotices.set("previous", { message: "conversation.ended", acknowledge: true, expiresAt: Date.now() + 60_000 });
   `, context);
   const list = document.querySelector("#conversation-notices");
   const text = () => list.firstChild.firstChild.textContent;
   const restoreLanguage = language => {
      storage.set("local-chat.language", "participant/" + language);
      vm.runInContext('ui.restore("participant", "tab")', context);
   };
   restoreLanguage("en");
   assert.equal(text(), "Conversation ended. Its messages were deleted.");

   vm.runInContext('activeConversation = { id: "current" }; renderEndNotices()', context);
   assert.match(text(), /previous|earlier/i);
   assert.equal(list.firstChild.attributes["aria-label"], text());
   assert.equal(list.firstChild.dataset.endNotice, "previous");

   restoreLanguage("ru");
   assert.match(text(), /предыдущ|прошл/i);
   assert.equal(list.firstChild.attributes["aria-label"], text());
   list.firstChild.querySelector("button").dispatchEvent(new Event("click"));
   assert.equal(published.at(-1).id, "previous");
   assert.equal(published.length, 1);

   vm.runInContext('activeConversation = undefined; renderEndNotices()', context);
   assert.equal(text(), "Беседа завершена. Сообщения удалены.");
   vm.runInContext('activeConversation = { id: "current" }; renderEndNotices()', context);
   assert.match(text(), /предыдущ/);

   context.handleConversationEvent({ type: "conversation-dismissed", id: "previous" });
   assert.equal(list.children.length, 0);
   assert.equal(vm.runInContext("activeConversation.id", context), "current");
});
