"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

function loadClient(storage = new Map()) {
   const selector = new EventTarget();
   const document = {
      documentElement: {},
      querySelectorAll: query => query === ".interface-language" ? [selector] : [],
      querySelector: () => new EventTarget(),
      createElement: () => ({ setAttribute(name, value) { this[name] = value; } }),
      addEventListener() {},
      dispatchEvent() {}
   };
   const context = vm.createContext({
      document, Event,
      readConversationStorage: key => storage.get(key) ?? null,
      writeConversationStorage: (key, value) => storage.set(key, value)
   });
   for (const file of ["ui.js", "shell-text.js", "errors-text.js", "conversation-text.js", "fool-text.js", "fool.js"]) {
      const source = readFileSync(path.join(__dirname, "../../main/resources/static", file), "utf8");
      vm.runInContext(source, context, { filename: file });
   }
   const ui = vm.runInContext("ui", context);
   ui.enableSelectors();
   return {
      ui,
      select(language) {
         selector.value = language;
         selector.dispatchEvent(new Event("change"));
         assert.equal(document.documentElement.lang, language);
      },
      card: context.foolInlineCard,
      count: context.foolCardCount
   };
}

test("a migrated language preference follows its participant across tab ID recovery", () => {
   const storage = new Map([["local-chat.language.old-tab", "ru"]]);
   const original = loadClient(storage);
   original.ui.restore("original-participant", "old-tab");
   assert.equal(original.ui.lang, "ru");

   const recovered = loadClient(storage);
   recovered.ui.restore("original-participant", "replacement-tab");
   assert.equal(recovered.ui.lang, "ru");
   const child = loadClient(new Map(storage));
   child.ui.restore("fresh-participant", "fresh-tab");
   assert.equal(child.ui.lang, "en");

   recovered.select("en");
   const reloaded = loadClient(storage);
   reloaded.ui.restore("original-participant", "old-tab");
   assert.equal(reloaded.ui.lang, "en");
});

test("the same card, count and assigned name follow the viewer's language", () => {
   const { ui, select, card, count } = loadClient();
   assert.equal(ui.lang, "en");
   assert.equal(card("QH").textContent, "Q♥");
   assert.equal(card("QH")["aria-label"], "Queen of hearts");

   select("ru");
   assert.equal(card("QH").textContent, "Д♥");
   assert.equal(card("QH")["aria-label"], "дама червей");
   assert.deepEqual([1, 2, 5, 11, 21].map(count), ["1 карта", "2 карты", "5 карт", "11 карт", "21 карта"]);
   assert.equal(ui.name("Guest 7"), "Гость 7");
   assert.equal(ui.name("Гостья"), "Гостья");

   select("en");
   assert.equal(count(21), "21 cards");
   assert.equal(ui.name("Guest 7"), "Guest 7");
   assert.equal(card("QH")["aria-label"], "Queen of hearts");
});

test("conversation headings localize assigned names and preserve chosen names in either script", () => {
   const { ui, select } = loadClient();
   const heading = label => ui.t("conversation.with", { name: ui.name(label) });

   select("ru");
   assert.equal(heading("Guest 7"), "Беседа: Гость 7");
   assert.equal(heading("Сафари Ирина"), "Беседа: Сафари Ирина");
   assert.equal(heading("Safari Rowan"), "Беседа: Safari Rowan");

   select("en");
   assert.equal(heading("Guest 7"), "Conversation with Guest 7");
   assert.equal(heading("Сафари Ирина"), "Conversation with Сафари Ирина");
   assert.equal(heading("Safari Rowan"), "Conversation with Safari Rowan");
});

test("existing timestamps reflect the viewer's zone, midnight and daylight saving time", () => {
   const originalZone = process.env.TZ;
   try {
      process.env.TZ = "America/Los_Angeles";
      const { ui, select } = loadClient();
      select("ru");
      const midnight = "2026-01-01T08:00:00Z";
      assert.equal(ui.time(midnight), "00:00");
      assert.equal(ui.time("2026-03-08T09:59:00Z"), "01:59");
      assert.equal(ui.time("2026-03-08T10:00:00Z"), "03:00");
      process.env.TZ = "Asia/Kathmandu";
      assert.equal(ui.time(midnight), "13:45");
   } finally {
      if (originalZone === undefined) delete process.env.TZ;
      else process.env.TZ = originalZone;
   }
});
