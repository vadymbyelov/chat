"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");
const { setImmediate: settle } = require("node:timers/promises");

test("only a presented page joins chat and a restored page resumes its own session", async () => {
   class Element extends EventTarget {
      dataset = {};
      append() {}
      replaceChildren() {}
      setAttribute() {}
      removeAttribute() {}
      querySelectorAll() { return []; }
   }
   const document = Object.assign(new EventTarget(), {
      hidden: true,
      prerendering: true,
      querySelector: () => new Element(),
      createElement: () => new Element()
   });
   const window = new EventTarget();
   const events = [];
   let loadRooms;
   let closeSocket;
   class Client {
      connectHeaders = {};
      activate() { this.active = true; events.push("connect"); }
      deactivate(options) {
         assert.equal(options.force, true);
         this.active = false;
         events.push("disconnect");
         return new Promise(resolve => { closeSocket = resolve; });
      }
   }
   const context = {
      document, window, URL, location: { href: "http://localhost/" },
      StompJs: { Client, TickerStrategy: {} },
      ui: { add() {}, enableSelectors() {}, labelsChanged() {}, room: id => id, t: key => key },
      roomView: new Element(), roomViewButton: new Element(), privateMessages: new Element(),
      clearConversationRoster() {}, readConversationStorage() {}, writeConversationStorage() {},
      tabCredentials() { events.push("credentials"); return { "conversation-key": "first" }; },
      fetch() { return new Promise(resolve => { loadRooms = resolve; }); }
   };
   const source = readFileSync(path.join(__dirname, "../../main/resources/static/chat.js"), "utf8");
   vm.runInNewContext(source, context);
   window.dispatchEvent(new Event("pageshow"));
   document.hidden = false;
   document.dispatchEvent(new Event("visibilitychange"));
   assert.deepEqual(events, []);

   document.prerendering = false;
   document.dispatchEvent(new Event("prerenderingchange"));
   await settle();
   window.dispatchEvent(new Event("pagehide"));
   loadRooms({ ok: false });
   await settle();
   assert.deepEqual(events, ["credentials"]);

   window.dispatchEvent(new Event("pageshow"));
   await settle();
   loadRooms({ ok: false });
   await settle();
   window.dispatchEvent(new Event("online"));
   await settle();
   window.dispatchEvent(new Event("pagehide"));
   loadRooms({ ok: true, json: () => [{ id: "general" }] });
   await settle();
   assert.deepEqual(events, ["credentials"]);
   window.dispatchEvent(new Event("pageshow"));
   await settle();
   document.hidden = true;
   document.dispatchEvent(new Event("visibilitychange"));
   assert.deepEqual(events, ["credentials", "connect"]);
   window.dispatchEvent(new Event("pagehide"));
   assert.deepEqual(events, ["credentials", "connect", "disconnect"]);
   window.dispatchEvent(new Event("pageshow"));
   await settle();
   assert.deepEqual(events, ["credentials", "connect", "disconnect"]);
   window.dispatchEvent(new Event("pagehide"));
   closeSocket();
   await settle();
   assert.deepEqual(events, ["credentials", "connect", "disconnect"]);
   window.dispatchEvent(new Event("pageshow"));
   await settle();
   assert.deepEqual(events, ["credentials", "connect", "disconnect", "connect"]);
});
