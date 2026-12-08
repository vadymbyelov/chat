"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

test("played cards keep chronology and geometry while language and latest card change", () => {
   const document = {
      documentElement: {},
      querySelector: () => new EventTarget(),
      querySelectorAll: () => [],
      addEventListener() {},
      dispatchEvent() {},
      createElement() {
         return {
            dataset: {}, children: [], attributes: {},
            style: { setProperty(key, value) { this[key] = value; } },
            append(...nodes) { this.children.push(...nodes); },
            setAttribute(key, value) { this.attributes[key] = value; }
         };
      }
   };
   let language = "en";
   const context = vm.createContext({
      document, Event,
      readConversationStorage: key => key === "local-chat.language" ? "player/" + language : null,
      writeConversationStorage() {}
   });
   for (const file of ["ui.js", "fool-text.js", "fool.js"]) {
      const source = readFileSync(path.join(__dirname, "../../main/resources/static", file), "utf8");
      vm.runInContext(source, context, { filename: file });
   }
   const pairs = [{ attack: "6H", cover: "QH" }, { attack: "6C", cover: null }];
   const render = () => context.foolPlayedPile(pairs);
   const cards = pile => pile.children.flatMap(pair => pair.children);
   const geometry = card => ["--pile-x", "--pile-y", "--pile-rotation", "--pile-layer"]
      .map(property => card.style[property]);
   const original = render();
   assert.deepEqual(cards(original).map(card => card.attributes["aria-label"]),
      ["Six of hearts", "Queen of hearts", "Six of clubs"]);
   assert.deepEqual(cards(original).map(card => card.style["--pile-layer"]), ["1", "2", "3"]);
   assert.deepEqual(cards(original).map(card => card.dataset.latest), [undefined, undefined, "true"]);
   assert.equal(original.children[0].attributes["aria-label"], "Attack and cover");
   assert.equal(original.children[1].attributes["aria-label"], "Uncovered attack");

   language = "ru";
   vm.runInContext('ui.restore("player", "tab")', context);
   const russian = render();
   assert.equal(cards(russian)[1].children[0], "Д");
   assert.deepEqual(cards(russian).map(geometry), cards(original).map(geometry));

   pairs[1].cover = "KC";
   const covered = cards(render());
   assert.equal(covered[2].dataset.latest, undefined);
   assert.equal(covered[3].dataset.latest, "true");
   assert.equal(covered[3].attributes["aria-label"], "король треф");
   assert.deepEqual(covered.slice(0, 3).map(geometry), cards(original).map(geometry));
});
