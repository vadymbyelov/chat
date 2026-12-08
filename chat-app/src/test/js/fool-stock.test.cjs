"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

function loadStockRenderer(language) {
   const document = {
      documentElement: {},
      querySelector: () => new EventTarget(),
      querySelectorAll: () => [],
      addEventListener() {},
      dispatchEvent() {},
      createElement(tag) {
         return {
            tag, dataset: {}, children: [], attributes: {},
            append(...nodes) { this.children.push(...nodes); },
            setAttribute(key, value) { this.attributes[key] = value; }
         };
      }
   };
   const context = vm.createContext({
      document, Event,
      readConversationStorage: key => key === "local-chat.language" ? "player/" + language : null,
      writeConversationStorage() {}
   });
   for (const file of ["ui.js", "fool-text.js", "fool.js"]) {
      const source = readFileSync(path.join(__dirname, "../../main/resources/static", file), "utf8");
      vm.runInContext(source, context, { filename: file });
   }
   vm.runInContext('ui.restore("player", "tab")', context);
   return context.foolStock;
}

for (const language of ["en", "ru"]) {
   test("the public draw pile shows its last card until it is drawn (" + language + ")", () => {
      const render = loadStockRenderer(language);
      for (const stockCount of [24, 2, 1, 0]) {
         const stock = render({ stockCount, indicator: stockCount ? "QH" : null });
         const count = stock.children.at(-1);
         assert.equal(count.textContent, (language === "en" ? "Stock " : "Колода: ") + stockCount);
         assert.equal(stock.children.length, stockCount ? 2 : 1);
         if (!stockCount) continue;

         const group = stock.children[0];
         assert.equal(group.attributes.role, "group");
         assert.equal(group.attributes["aria-label"], language === "en" ? "Last card" : "Последняя карта");
         const [face, back] = group.children;
         assert.equal(face.attributes.role, "img");
         assert.equal(face.attributes["aria-label"], language === "en" ? "Queen of hearts" : "дама червей");
         assert.equal(face.children[0], language === "en" ? "Q" : "Д");
         assert.equal(face.children[1].textContent, "♥");
         assert.equal(group.children.length, stockCount > 1 ? 2 : 1);
         if (back) {
            assert.equal(back.className, "fool-card-back");
            assert.equal(back.attributes["aria-hidden"], "true");
         }
      }
   });
}
