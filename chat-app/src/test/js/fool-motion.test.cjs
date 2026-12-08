"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

const source = readFileSync(path.join(__dirname, "../../main/resources/static/fool-motion.js"), "utf8");

function harness() {
   const animations = [];
   const rect = (left, top, width = 90, height = 117) => ({ left, top, width, height });
   class Node {
      constructor(card, box = rect(180, 90)) {
         this.dataset = card ? { card } : {};
         this.style = {};
         this.childNodes = [];
         this.box = box;
      }
      getBoundingClientRect() { return this.box; }
      setAttribute(key, value) { this[key] = value; }
      removeAttribute(key) {
         const dataKey = key.replace(/^data-/, "").replace(/-([a-z])/g, (_, letter) => letter.toUpperCase());
         delete this.dataset[dataKey];
      }
      append(node) {
         node.remove();
         this.childNodes.push(node);
         node.parent = this;
      }
      remove() {
         if (this.parent) this.parent.childNodes = this.parent.childNodes.filter(node => node !== this);
         this.parent = undefined;
      }
      replaceChildren(...nodes) { this.childNodes = nodes; }
      querySelectorAll(selector) {
         const descendants = this.childNodes.flatMap(node => [node, ...node.querySelectorAll("*")]);
         return selector === "[data-card]" ? descendants.filter(node => node.dataset.card) : descendants;
      }
      cloneNode(deep) {
         const node = new Node(undefined, this.box);
         node.dataset = { ...this.dataset };
         node.style = { ...this.style };
         if (deep) {
            for (const child of this.childNodes) node.append(child.cloneNode(true));
         }
         return node;
      }
      animate(frames, options) {
         let resolve;
         let reject;
         const animation = {
            node: this, frames, options, cancelled: false,
            finished: new Promise((yes, no) => { resolve = yes; reject = no; }),
            finish() { resolve(); },
            cancel() { this.cancelled = true; reject(new Error("cancelled")); }
         };
         animations.push(animation);
         return animation;
      }
   }
   const document = new EventTarget();
   document.hidden = false;
   document.createElement = () => new Node();
   const media = new EventTarget();
   media.matches = false;
   const windowEvents = new EventTarget();
   let felt;
   let pileNode;
   let pile = [];
   let hand = [];
   let renderCount = 0;
   const board = {
      hidden: false,
      querySelector: selector => selector === ".fool-played-pile" ? pileNode : felt,
      querySelectorAll(selector) {
         if (selector === ".fool-played-pile [data-card]") return pile;
         if (selector === ".fool-hand [data-card]") return hand;
         if (selector === "[data-fool-flight-hidden]") return pile.filter(node => node.dataset.foolFlightHidden);
         throw new Error("Unexpected query: " + selector);
      }
   };
   const context = vm.createContext({
      document, Element: Node, foolBoard: board, foolFolded: false,
      privateView: {}, isChatViewVisible: () => true,
      matchMedia: () => media,
      addEventListener: (...args) => windowEvents.addEventListener(...args),
      renderFoolView: () => { renderCount++; }
   });
   vm.runInContext(source, context);
   const motion = context.foolMotion;
   function draw(view) {
      context.foolView = view;
      felt = new Node(undefined, rect(30, 20, 520, 240));
      pile = motion.table(view.game).flatMap(pair => [pair.attack, pair.cover].filter(Boolean)).map(card => new Node(card));
      pileNode = new Node();
      for (const card of pile) pileNode.append(card);
      hand = (view.game.hand ?? []).map((card, index) => new Node(card, rect(50 + index * 100, 310)));
   }
   function accept(previous, next, play, type = "fool-view") {
      motion.prepare(previous, next, { type, play });
      draw(next);
      motion.rendered();
   }
   return { motion, context, document, media, windowEvents, animations, draw, accept,
      get pile() { return pile; }, get felt() { return felt; }, get renderCount() { return renderCount; } };
}

function view(revision, table = [], extra = {}) {
   return { gameId: "game", revision, seat: 0, game: { bout: 1, table, hand: ["6C", "7C", "6D"], ...extra } };
}

const play = (card, seat = 0, bout = 1) => ({ card, seat, bout });
const tick = () => new Promise(resolve => setImmediate(resolve));

test("only consecutive accepted plays animate; snapshots, errors, gaps and duplicate views never replay", () => {
   for (const variant of ["snapshot", "error", "gap", "duplicate", "new-game", "first-view", "wrong-bout"]) {
      const h = harness();
      let previous = view(3);
      const next = view(4, [{ attack: "6C", cover: null }]);
      let metadata = play("6C");
      let type = "fool-view";
      if (variant === "snapshot") metadata = null;
      if (variant === "error") type = "fool-error";
      if (variant === "gap") next.revision = 5;
      if (variant === "duplicate") next.revision = 3;
      if (variant === "new-game") next.gameId = "rematch";
      if (variant === "first-view") previous = undefined;
      if (variant === "wrong-bout") metadata.bout = 2;
      h.draw(previous ?? view(3));
      h.accept(previous, next, metadata, type);
      assert.equal(h.animations.length, 0, variant);
      assert.equal(h.pile[0].style.visibility, undefined, variant);
   }
});

test("own accepted card uses its actual hand origin and lands after 700ms with the resting duplicate hidden", async () => {
   const h = harness();
   const before = view(3);
   const after = view(4, [{ attack: "7C", cover: null }]);
   h.draw(before);
   h.accept(before, after, play("7C"));
   assert.equal(h.animations.length, 1);
   const flight = h.animations[0];
   assert.equal(flight.options.duration, 700);
   assert.match(flight.frames[0].transform, /translate\(-30px, 220px\)/);
   assert.equal(flight.frames.at(-1).transform, "translate(0, 0) rotate(0deg) scale(1)");
   assert.equal(h.pile[0].style.visibility, "hidden");
   assert.equal(h.felt.childNodes[0]["aria-hidden"], "true");
   flight.finish();
   await tick();
   assert.equal(h.pile[0].style.visibility, "");
   assert.equal(h.felt.childNodes.length, 0);
});

test("successive accepted cards overlap and completing an older flight does not reveal a newer one", async () => {
   const h = harness();
   const before = view(3);
   const attack = view(4, [{ attack: "6C", cover: null }]);
   const cover = view(5, [{ attack: "6C", cover: "7C" }]);
   h.draw(before);
   h.accept(before, attack, play("6C"));
   h.accept(attack, cover, play("7C", 1));
   assert.equal(h.animations.length, 2);
   assert.deepEqual(h.pile.map(node => node.style.visibility), ["hidden", "hidden"]);
   assert.equal(h.felt.childNodes[0].childNodes.length, 2);
   assert.match(h.animations[1].frames[0].transform, /translate\(65px, -187px\)/);
   h.animations[0].finish();
   await tick();
   assert.deepEqual(h.pile.map(node => node.style.visibility), ["", "hidden"]);
   h.animations[1].finish();
   await tick();
   assert.deepEqual(h.pile.map(node => node.style.visibility), ["", ""]);
});

test("a finishing defense or final throw-in reconstructs the cleared pile until its landing", async () => {
   for (const variant of ["cover", "throw-in"]) {
      const h = harness();
      const previousTable = [{ attack: "6C", cover: variant === "cover" ? null : "7C" }];
      const lastPair = variant === "cover" ? { attack: "6C", cover: "7C" } : { attack: "6D", cover: null };
      const card = variant === "cover" ? "7C" : "6D";
      const before = view(3, previousTable);
      const after = view(4, [], { bout: 2, boutEnd: { lastPair, cardCount: variant === "cover" ? 2 : 3 } });
      h.draw(before);
      h.accept(before, after, play(card));
      assert.equal(h.motion.landing, true, variant);
      assert.deepEqual(h.pile.map(node => node.dataset.card), variant === "cover" ? ["6C", "7C"] : ["6C", "7C", "6D"]);
      assert.equal(h.animations.length, 1);
      h.animations[0].finish();
      await tick();
      assert.equal(h.motion.landing, false);
      assert.equal(h.motion.table(after.game).length, 0);
      assert.equal(h.renderCount, 1);
   }
});

test("cancelling an interrupted final landing clears visuals and late completion cannot restore them", async () => {
   const h = harness();
   const before = view(3, [{ attack: "6C", cover: null }]);
   const after = view(4, [], { bout: 2, boutEnd: { lastPair: { attack: "6C", cover: "7C" }, cardCount: 2 } });
   h.draw(before);
   h.accept(before, after, play("7C"));
   h.motion.cancel();
   assert.equal(h.animations[0].cancelled, true);
   assert.equal(h.motion.landing, false);
   assert.equal(h.felt.childNodes.length, 0);
   assert.equal(h.pile[1].style.visibility, "");
   h.animations[0].finish();
   await tick();
   assert.equal(h.renderCount, 0);
});

test("hidden, folded and reduced-motion tables render accepted cards directly", () => {
   for (const variant of ["hidden", "folded", "reduced"]) {
      const h = harness();
      const before = view(3);
      const after = view(4, [{ attack: "6C", cover: null }]);
      h.draw(before);
      if (variant === "hidden") h.document.hidden = true;
      if (variant === "folded") h.context.foolFolded = true;
      if (variant === "reduced") h.media.matches = true;
      h.accept(before, after, play("6C"));
      assert.equal(h.animations.length, 0, variant);
      assert.equal(h.motion.landing, false);
   }
});

test("visibility, resize and reduced-motion changes cancel active flights and render authoritative state", async () => {
   for (const variant of ["visibility", "resize", "reduced"]) {
      const h = harness();
      const before = view(3);
      const after = view(4, [{ attack: "6C", cover: null }]);
      h.draw(before);
      h.accept(before, after, play("6C"));
      if (variant === "visibility") h.document.dispatchEvent(new Event("visibilitychange"));
      if (variant === "resize") h.windowEvents.dispatchEvent(new Event("resize"));
      if (variant === "reduced") h.media.dispatchEvent(new Event("change"));
      assert.equal(h.animations[0].cancelled, true, variant);
      assert.equal(h.pile[0].style.visibility, "", variant);
      assert.equal(h.renderCount, 1, variant);
      await tick();
   }
});

test("hiding or folding between acceptance and rendering clears the deferred visual pile immediately", () => {
   for (const variant of ["hidden", "folded"]) {
      const h = harness();
      const before = view(3, [{ attack: "6C", cover: null }]);
      const after = view(4, [], { bout: 2, boutEnd: { lastPair: { attack: "6C", cover: "7C" }, cardCount: 2 } });
      h.draw(before);
      h.motion.prepare(before, after, { type: "fool-view", play: play("7C") });
      h.draw(after);
      assert.equal(h.motion.landing, true);
      if (variant === "hidden") h.document.hidden = true;
      if (variant === "folded") h.context.foolFolded = true;
      h.motion.rendered();
      assert.equal(h.motion.landing, false);
      assert.equal(h.motion.table(after.game).length, 0);
      assert.equal(h.renderCount, 1, variant);
      assert.equal(h.animations.length, 0);
   }
});

test("the next Bout starts immediately while the previous Bout's final card finishes landing", async () => {
   const h = harness();
   const defending = view(3, [{ attack: "6C", cover: null }]);
   const cleared = view(4, [], { bout: 2,
      boutEnd: { lastPair: { attack: "6C", cover: "7C" }, cardCount: 2 } });
   const nextAttack = view(5, [{ attack: "6D", cover: null }], { bout: 2 });
   h.draw(defending);
   h.accept(defending, cleared, play("7C", 1));
   const finalCover = h.animations[0];
   h.accept(cleared, nextAttack, play("6D", 0, 2));
   assert.equal(h.animations.length, 2, "the next accepted play starts without waiting");
   assert.equal(finalCover.cancelled, false, "the previous final landing keeps running");
   assert.equal(h.motion.landing, false, "the outgoing pile cannot override the current Bout");
   assert.deepEqual(h.pile.map(node => node.dataset.card), ["6D"]);
   assert.equal(h.pile[0].style.visibility, "hidden");
   finalCover.finish();
   await tick();
   assert.equal(h.animations[1].cancelled, false);
   assert.equal(h.pile[0].style.visibility, "hidden", "old completion cannot reveal the new card early");
   h.animations[1].finish();
   await tick();
   assert.equal(h.pile[0].style.visibility, "");
   assert.equal(h.felt.childNodes.length, 0);
});

test("cancelling overlapping Bouts ignores both late animation completions", async () => {
   const h = harness();
   const defending = view(3, [{ attack: "6C", cover: null }]);
   const cleared = view(4, [], { bout: 2,
      boutEnd: { lastPair: { attack: "6C", cover: "7C" }, cardCount: 2 } });
   const nextAttack = view(5, [{ attack: "6D", cover: null }], { bout: 2 });
   h.draw(defending);
   h.accept(defending, cleared, play("7C", 1));
   h.accept(cleared, nextAttack, play("6D", 0, 2));
   h.motion.cancel();
   assert.equal(h.animations.length, 2);
   assert(h.animations.every(animation => animation.cancelled));
   for (const animation of h.animations) animation.finish();
   await tick();
   assert.equal(h.motion.landing, false);
   assert.equal(h.felt.childNodes.length, 0);
   assert.equal(h.pile[0].style.visibility, "");
   assert.equal(h.renderCount, 0);
});
