"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

function harness(language = "en") {
   const document = new EventTarget();
   class Node extends EventTarget {
      constructor(tag = "div") {
         super();
         this.tag = tag;
         this.children = [];
         this.attributes = {};
         this.dataset = {};
         this.className = "";
         this.style = { setProperty(key, value) { this[key] = value; } };
         this.classList = {
            contains: name => this.className.split(/\s+/).includes(name),
            add: (...names) => { this.className = [...new Set([...this.className.split(/\s+/), ...names])].join(" "); },
            toggle: (name, force) => {
               const names = new Set(this.className.split(/\s+/).filter(Boolean));
               if (force ?? !names.has(name)) names.add(name); else names.delete(name);
               this.className = [...names].join(" ");
            }
         };
      }
      append(...nodes) {
         for (const node of nodes) {
            if (typeof node === "object") {
               node.remove();
               node.parent = this;
            }
            this.children.push(node);
         }
      }
      remove() {
         if (this.parent) this.parent.children = this.parent.children.filter(node => node !== this);
         this.parent = undefined;
      }
      replaceChildren(...nodes) {
         for (const child of this.children) {
            if (typeof child !== "object") continue;
            if (child.contains(document.activeElement)) document.activeElement = document.body;
            child.parent = undefined;
         }
         this.children = [];
         this.append(...nodes);
      }
      contains(node) { return node === this || this.children.some(child => typeof child === "object" && child.contains(node)); }
      setAttribute(key, value) { this.attributes[key] = String(value); }
      removeAttribute(key) { delete this.attributes[key]; }
      getAttribute(key) { return this.attributes[key] ?? null; }
      set textContent(value) {
         this.textWrites = (this.textWrites ?? 0) + 1;
         this.replaceChildren(String(value));
      }
      get textContent() { return this.children.map(node => typeof node === "string" ? node : node.textContent).join(""); }
      focus() { document.activeElement = this; }
      querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; }
      querySelectorAll(selector) {
         const matches = (node, part) => {
            if (part === "*") return true;
            if (part.startsWith(".")) return node.classList.contains(part.slice(1));
            if (part === "button:enabled") {
               for (let parent = node; parent; parent = parent.parent) if (parent.disabled) return false;
               return node.tag === "button";
            }
            if (part.startsWith("[data-")) {
               const key = part.slice(6, -1).replace(/-([a-z])/g, (_, letter) => letter.toUpperCase());
               return node.dataset[key] !== undefined;
            }
            return node.tag === part;
         };
         const descendants = this.children.filter(node => typeof node === "object")
            .flatMap(node => [node, ...node.querySelectorAll("*")]);
         const parts = selector.split(" ");
         return descendants.filter(node => {
            if (!matches(node, parts.at(-1))) return false;
            let ancestor = node.parent;
            for (let index = parts.length - 2; index >= 0; index--) {
               while (ancestor && !matches(ancestor, parts[index])) ancestor = ancestor.parent;
               if (!ancestor) return false;
               ancestor = ancestor.parent;
            }
            return true;
         });
      }
   }
   const elements = new Map();
   const element = selector => {
      if (!elements.has(selector)) elements.set(selector, new Node());
      return elements.get(selector);
   };
   document.documentElement = {};
   document.body = new Node("body");
   document.activeElement = document.body;
   document.createElement = tag => new Node(tag);
   document.querySelector = element;
   document.querySelectorAll = () => [];
   const panel = element("#fool-panel");
   const controls = element("#fool-controls");
   panel.append(element("#fool-heading"), element("#fool-toggle"), element("#fool-status"),
      element("#fool-players"), controls, element("#fool-feedback"));
   controls.append(element("#fool-board"), element("#fool-actions"));
   const clearedTimers = [];
   const timers = new Map();
   const syncRequests = [];
   const published = [];
   let timerNumber = 0;
   const context = vm.createContext({
      document, Event,
      clearTimeout(timer) { clearedTimers.push(timer); timers.delete(timer); },
      setTimeout(callback) {
         const timer = "pending-timer-" + ++timerNumber;
         timers.set(timer, callback);
         return timer;
      },
      connectionReplaced: false, privateReady: true, exitPending: false, ownLabel: "Guest 1", ownParticipantId: "self",
      activeConversation: { id: "conversation", label: "Guest 2", participantId: "peer" },
      privateView: new Node(), privateViewButton: new Node("button"),
      client: { connected: true, publish(frame) { published.push(frame); } },
      conversationButton: (label, listener) => {
         const button = new Node("button");
         button.textContent = label;
         button.addEventListener("click", listener);
         return button;
      },
      readConversationStorage: key => key === "local-chat.language" ? "player/" + language : null,
      writeConversationStorage() {}, requestConversationSync(message) { syncRequests.push(message); },
      crypto: { randomUUID: () => "request" }
   });
   for (const file of ["ui.js", "fool-text.js", "fool.js"]) {
      const source = readFileSync(path.join(__dirname, "../../main/resources/static", file), "utf8");
      vm.runInContext(source, context, { filename: file });
   }
   const evaluate = code => vm.runInContext(code, context);
   evaluate('ui.restore("player", "tab")');
   return {
      context, document, element, evaluate, clearedTimers, syncRequests, published,
      fireTimeout() {
         assert.equal(timers.size, 1, "one game request awaits confirmation");
         const [timer, callback] = timers.entries().next().value;
         timers.delete(timer);
         callback();
      },
      language(value) { language = value; evaluate('ui.restore("player", "tab")'); },
      accept(data) { context.handleFoolEvent({ type: "fool-view", id: "conversation", data }); }
   };
}

function view(extra = {}) {
   return {
      gameId: "game", revision: 1, peerOnline: true, seat: 0,
      game: { phase: "lead", actor: 0, attacker: 0, hand: ["6C", "8D", "QH"], opponentCount: 6,
         legalCards: ["6C"], table: [], stockCount: 18, indicator: "9H", trump: "H", cap: 6,
         discardCount: 4, bout: 2, ...extra }
   };
}

for (const language of ["en", "ru"]) {
   test("opponent card backs preserve the exact accessible count (" + language + ")", () => {
      const h = harness(language);
      for (const count of [0, 1, 6, 24, 36]) {
         h.accept(view({ opponentCount: count }));
         const opponent = h.element("#fool-board").querySelector(".fool-player-opponent");
         const hand = opponent.querySelector(".fool-opponent-hand");
         assert.equal(hand.getAttribute("role"), "img");
         assert.equal(hand.getAttribute("aria-label"), language === "en"
            ? count + (count === 1 ? " card" : " cards")
            : count + (count === 1 ? " карта" : count === 24 ? " карты" : " карт"));
         assert.equal(hand.children.length, count);
         assert(hand.children.every(card => card.classList.contains("fool-mini-card-back")));
         assert(hand.children.every(card => card.getAttribute("aria-hidden") === "true"));
      }
   });
}

test("actor emphasis is independent of role, phase and player presence", () => {
   const h = harness();
   for (const seat of [0, 1]) {
      for (const phase of ["lead", "defend", "add", "taking", "finished"]) {
         for (const online of [true, false]) {
            const data = view({ phase, actor: phase === "finished" ? null : phase === "defend" ? 1 : 0 });
            data.seat = seat;
            data.peerOnline = online;
            h.context.client.connected = online;
            h.evaluate("foolView = " + JSON.stringify({ ...data, conversationId: "conversation" }));
            const self = h.context.renderFoolPlayer(data.game, "Guest 2", seat);
            const peer = h.context.renderFoolPlayer(data.game, "Guest 2", 1 - seat);
            assert.equal(self.classList.contains("fool-player-active"), phase !== "finished" && data.game.actor === seat);
            assert.equal(peer.classList.contains("fool-player-active"), phase !== "finished" && data.game.actor !== seat);
            assert.equal(self.classList.contains("fool-player-disconnected"), !online);
            assert.equal(peer.classList.contains("fool-player-disconnected"), !online);
         }
      }
   }
});

for (const language of ["en", "ru"]) {
   test("rendered roles stay with each player while turn and waiting text follow the actor (" + language + ")", () => {
      const h = harness(language);
      const labels = language === "ru"
         ? { attacker: "Атакует", defender: "Отбивается", waiting: "Ждёт", selfTurn: "Ваш ход", peerTurn: "Ход другой стороны" }
         : { attacker: "Attacker", defender: "Defender", waiting: "Waiting", selfTurn: "Your turn", peerTurn: "Their turn" };
      for (const seat of [0, 1]) {
         for (const folded of [false, true]) {
            for (const phase of ["lead", "defend", "taking"]) {
               const actor = phase === "defend" ? 1 : 0;
               const data = view({ phase, attacker: 0, actor });
               data.seat = seat;
               h.accept(data);
               h.evaluate("foolFolded = " + folded + "; renderFoolView()");
               const displayed = h.element(folded ? "#fool-players" : "#fool-board");
               const self = displayed.querySelector(".fool-player-self");
               const peer = displayed.querySelector(".fool-player-opponent");
               const selfRole = seat === 0 ? labels.attacker : labels.defender;
               const peerRole = seat === 0 ? labels.defender : labels.attacker;
               assert.equal(self.querySelector(".fool-player-meta").textContent,
                  selfRole + (language === "ru" ? " · 3 карты" : " · 3 cards"));
               assert.equal(peer.querySelector(".fool-player-meta").textContent, peerRole + ":");
               assert.equal(peer.querySelector(".fool-opponent-hand").getAttribute("aria-label"),
                  language === "ru" ? "6 карт" : "6 cards");
               assert.equal(self.querySelector(".fool-player-turn").textContent,
                  actor === seat ? labels.selfTurn : labels.waiting);
               assert.equal(peer.querySelector(".fool-player-turn").textContent,
                  actor === seat ? labels.waiting : labels.peerTurn);
            }
         }
      }
   });
}

test("open and folded tables show identities once with hand and turn actions inside the control boundary", () => {
   const h = harness();
   h.accept(view({ phase: "defend", actor: 0, attacker: 1 }));
   const board = h.element("#fool-board");
   const controls = h.element("#fool-controls");
   assert.equal(board.children.length, 3);
   assert(board.children[0].classList.contains("fool-player-opponent"));
   assert(board.children[1].classList.contains("fool-felt"));
   assert(board.children[2].classList.contains("fool-player-self"));
   assert.equal(board.querySelectorAll(".fool-player-name").length, 2);
   assert.equal(h.element("#fool-players").hidden, true);
   assert.equal(board.querySelectorAll(".fool-hand").length, 1);
   const take = board.querySelector(".fool-player-self").querySelector(".fool-player-actions").children[0];
   assert.equal(take.dataset.foolAction, "take");
   assert.equal(controls.contains(take), true);
   assert.equal(h.element("#fool-actions").children.length, 1);
   assert.equal(h.element("#fool-actions").children[0].dataset.foolAction, "resign");
   h.evaluate("foolFolded = true; renderFoolView()");
   assert.equal(board.hidden, true);
   assert.equal(h.element("#fool-players").hidden, false);
   assert.equal(h.element("#fool-players").querySelectorAll(".fool-player-name").length, 2);
   assert.equal(h.element("#fool-players").querySelectorAll(".fool-hand").length, 0);
});

test("turn announcements change once at Take and clear on language change without announcing again", () => {
   const h = harness();
   const draft = h.element("#private-draft");
   draft.focus();
   h.accept(view({ phase: "defend", actor: 1 }));
   const announcement = h.element("#fool-announcement");
   assert.equal(announcement.textContent, "Their turn");
   const first = announcement.textWrites;
   const taking = view({ phase: "taking", actor: 0 });
   taking.revision = 2;
   h.accept(taking);
   assert.equal(announcement.textContent, "Your turn");
   assert.equal(announcement.textWrites, first + 1);
   const offline = { ...taking, peerOnline: false };
   h.accept(offline);
   h.accept({ ...offline, revision: 3, game: { ...offline.game, opponentCount: 7 } });
   h.evaluate("foolFolded = true; renderFoolView()");
   assert.equal(announcement.textWrites, first + 1);
   h.language("ru");
   assert.equal(announcement.textContent, "", "remove the old-language event without repeating the turn");
   assert.equal(announcement.getAttribute("lang"), "ru");
   assert.equal(announcement.textWrites, first + 2);
   assert.equal(h.document.activeElement, draft);
   h.accept({ ...taking, revision: 4, game: { ...taking.game, phase: "defend", actor: 1 } });
   assert.equal(announcement.textContent, "Ход другой стороны");
   assert.equal(announcement.getAttribute("lang"), "ru");
   assert.equal(announcement.textWrites, first + 3);
});

for (const source of ["en", "ru"]) {
   for (const actor of [0, 1]) {
      test(`language switches clear stale turn events until the next actor change (${source}, actor ${actor})`, () => {
         const h = harness(source);
         const draft = h.element("#private-draft");
         draft.focus();
         const current = view({ phase: "defend", actor });
         h.accept(current);
         const announcement = h.element("#fool-announcement");
         const turnText = (language, own) => language === "ru"
            ? (own ? "Ваш ход" : "Ход другой стороны") : (own ? "Your turn" : "Their turn");
         assert.equal(announcement.textContent, turnText(source, actor === 0));
         assert.equal(announcement.getAttribute("lang"), source);
         const before = announcement.textWrites;
         const target = source === "en" ? "ru" : "en";
         h.language(target);
         assert.equal(announcement.textContent, "");
         assert.equal(announcement.getAttribute("lang"), target);
         assert.equal(announcement.textWrites, before + 1, "only clear the old event text");
         assert.equal(h.document.activeElement, draft);
         const turns = h.element("#fool-board").querySelectorAll(".fool-player-turn");
         assert(turns.some(node => node.textContent === turnText(target, actor === 0)),
            "current localized turn remains in the player area");

         h.accept({ ...current, revision: 2, peerOnline: false });
         h.evaluate("foolFolded = true; renderFoolView()");
         h.document.dispatchEvent(new Event("identitychange"));
         h.language(source);
         assert.equal(announcement.textContent, "", "rerenders must not restore an already announced turn");
         assert.equal(announcement.getAttribute("lang"), source);
         assert.equal(announcement.textWrites, before + 1, "an empty region need not be cleared again");
         assert.equal(h.document.activeElement, draft);

         const next = { ...current, revision: 3, game: { ...current.game, actor: 1 - actor } };
         h.accept(next);
         assert.equal(announcement.textContent, turnText(source, actor !== 0));
         assert.equal(announcement.getAttribute("lang"), source);
         assert.equal(announcement.textWrites, before + 2);
         h.accept({ ...next, revision: 4 });
         assert.equal(announcement.textWrites, before + 2, "announce the new actor exactly once");
         assert.equal(h.document.activeElement, draft);
      });
   }
}

test("turn emphasis follows current state while a previous pile is retained, and ends immediately at game finish", () => {
   const h = harness();
   h.context.foolMotion = {
      landing: true, beforeRender() {}, rendered() {}, prepare() {}, cancel() {},
      table: () => [{ attack: "6C", cover: "7C" }]
   };
   h.accept(view({ phase: "lead", actor: 1, attacker: 1, table: [] }));
   const board = h.element("#fool-board");
   assert.equal(board.querySelectorAll(".fool-played-pile").length, 1);
   assert(board.querySelector(".fool-player-opponent").classList.contains("fool-player-active"));
   assert.equal(board.querySelector(".fool-player-self").classList.contains("fool-player-active"), false);
   h.accept(view({ phase: "finished", actor: null, result: { winner: 1, reason: "empty" } }));
   assert.equal(board.hidden, false, "the retained final landing remains visible");
   assert.equal(board.querySelectorAll(".fool-player-active").length, 0);
   assert.equal(board.querySelectorAll(".fool-player-turn").length, 2);
   assert(board.querySelectorAll(".fool-player-turn").every(node => node.textContent === "Game over"));
});

test("disconnect retains the accepted game and actor, cancels pending requests, and reconnects without replaying a turn", () => {
   const h = harness();
   const accepted = view({ phase: "defend", actor: 0, attacker: 1 });
   h.accept(accepted);
   const announcement = h.element("#fool-announcement");
   const writes = announcement.textWrites;
   let cancelled = 0;
   h.context.foolMotion = { beforeRender() {}, rendered() {}, prepare() {}, cancel() { cancelled++; }, table: game => game.table };
   h.evaluate('pendingFoolRequest = "pending-request"; foolTimer = "request-timer"; foolFolded = true');
   h.context.client.connected = false;
   h.context.privateReady = false;
   h.context.disconnectFoolView();
   assert.equal(h.element("#fool-panel").hidden, false);
   assert.equal(h.evaluate("foolView.game.actor"), 0);
   assert.equal(h.evaluate("foolFolded"), true);
   assert.equal(h.evaluate("pendingFoolRequest"), undefined);
   assert(h.clearedTimers.includes("request-timer"));
   assert.equal(cancelled, 1);
   assert.equal(h.element("#fool-controls").disabled, true);
   const folded = h.element("#fool-players");
   const self = folded.querySelector(".fool-player-self");
   assert(self.classList.contains("fool-player-active"));
   assert(self.classList.contains("fool-player-disconnected"));
   assert.equal(self.querySelector(".fool-player-offline").textContent, "Offline");
   assert.equal(folded.querySelector(".fool-player-opponent").classList.contains("fool-player-disconnected"), false);
   assert.equal(announcement.textWrites, writes);
   h.context.client.connected = true;
   h.context.privateReady = true;
   h.accept(accepted);
   assert.equal(h.element("#fool-controls").disabled, false);
   assert.equal(folded.querySelector(".fool-player-self").classList.contains("fool-player-disconnected"), false);
   assert.equal(announcement.textWrites, writes);
});

test("disconnect clears an offer or replaced session instead of retaining stale game actions", () => {
   for (const variant of ["offer", "replaced"]) {
      const h = harness();
      if (variant === "offer") {
         h.accept({ gameId: null, revision: 1, seat: 0, peerOnline: true, offerId: "offer", offerFrom: 0 });
      } else {
         h.accept(view());
         h.context.connectionReplaced = true;
      }
      h.context.client.connected = false;
      h.context.privateReady = false;
      h.context.disconnectFoolView();
      assert.equal(h.evaluate("foolView"), undefined, variant);
      assert.equal(h.element("#fool-panel").hidden, true, variant);
      assert.equal(h.element("#fool-actions").children.length, 0, variant);
   }
});

test("an unconfirmed move retains the accepted game and stays locked until a current authoritative snapshot arrives", () => {
   const h = harness();
   const accepted = view({ phase: "defend", actor: 0, attacker: 1 });
   accepted.revision = 7;
   h.accept(accepted);
   const announcement = h.element("#fool-announcement");
   const writes = announcement.textWrites;
   h.context.sendFoolCommand("take");
   assert.equal(h.published.length, 1);
   assert.equal(h.published[0].destination, "/app/conversations/conversation/fool/take");
   assert.equal(h.element("#fool-controls").disabled, true);
   h.fireTimeout();
   assert.equal(h.element("#fool-panel").hidden, false);
   assert.equal(h.evaluate("foolView.revision"), 7);
   assert.equal(h.evaluate("foolView.game.actor"), 0);
   assert.equal(h.evaluate("pendingFoolRequest"), undefined);
   assert.equal(h.evaluate("foolSyncPending"), true);
   assert.equal(h.element("#fool-controls").disabled, true);
   assert.deepEqual(h.syncRequests, ["conversation.checkGame"]);
   assert.equal(announcement.textWrites, writes);
   h.accept({ ...accepted, revision: 6 });
   assert.equal(h.evaluate("foolSyncPending"), true, "an older view cannot settle the uncertain move");
   assert.equal(h.element("#fool-controls").disabled, true);
   h.accept(accepted);
   assert.equal(h.evaluate("foolSyncPending"), false);
   assert.equal(h.element("#fool-controls").disabled, false);
   assert.equal(announcement.textWrites, writes);
});

test("a disconnect after an unconfirmed-move timeout retains the offline actor and resumes the authoritative game", () => {
   const h = harness();
   const accepted = view({ phase: "defend", actor: 0, attacker: 1 });
   accepted.revision = 7;
   h.accept(accepted);
   h.context.sendFoolCommand("take");
   h.fireTimeout();
   h.context.client.connected = false;
   h.context.privateReady = false;
   h.context.disconnectFoolView();
   assert.equal(h.element("#fool-panel").hidden, false);
   assert.equal(h.evaluate("foolView.game.actor"), 0);
   const self = h.element("#fool-board").querySelector(".fool-player-self");
   assert(self.classList.contains("fool-player-active"));
   assert(self.classList.contains("fool-player-disconnected"));
   assert.equal(h.element("#fool-controls").disabled, true);
   h.context.client.connected = true;
   h.accept(accepted);
   assert.equal(h.element("#fool-controls").disabled, true, "game commands wait for Conversation sync too");
   h.context.privateReady = true;
   h.context.updateFoolControls();
   assert.equal(h.element("#fool-controls").disabled, false);
   assert.equal(h.evaluate("foolView.revision"), 7);
   assert.equal(h.element("#fool-board").querySelector(".fool-player-self")
      .classList.contains("fool-player-disconnected"), false);
});

for (const action of ["take", "done", "6C"]) {
   test("focused " + action + " survives language and presence rerenders on the equivalent enabled control", () => {
      const h = harness();
      const accepted = action === "take"
         ? view({ phase: "defend", actor: 0, attacker: 1, legalCards: ["QH"], table: [{ attack: "6S" }] })
         : action === "done"
            ? view({ phase: "add", table: [{ attack: "6D", cover: "7D" }] })
            : view();
      const findAction = () => h.element("#fool-controls").querySelectorAll("button:enabled")
         .find(button => button.dataset.foolAction === action);
      h.accept(accepted);
      const original = findAction();
      assert(original, "the initial action is enabled");
      original.focus();
      h.language("ru");
      const translated = findAction();
      assert.notEqual(translated, original, "the renderer replaces the old control");
      assert.equal(h.document.activeElement, translated, "focus follows the translated equivalent");
      h.accept({ ...accepted, peerOnline: false });
      const offlinePeer = findAction();
      assert.notEqual(offlinePeer, translated);
      assert.equal(h.document.activeElement, offlinePeer, "peer presence does not steal action focus");
      assert.notEqual(h.document.activeElement, h.element("#fool-heading"));
   });
}

test("focus falls back to the heading when a turn action disappears or a hand card becomes unavailable", () => {
   for (const action of ["take", "done", "6C"]) {
      const h = harness();
      const accepted = action === "take"
         ? view({ phase: "defend", actor: 0, attacker: 1 })
         : action === "done" ? view({ phase: "add" }) : view();
      h.accept(accepted);
      const focused = h.element("#fool-controls").querySelectorAll("button:enabled")
         .find(button => button.dataset.foolAction === action);
      focused.focus();
      h.accept({ ...accepted, revision: 2, game: {
         ...accepted.game, phase: action === "take" ? "taking" : "lead", actor: 1, legalCards: []
      } });
      assert.equal(h.document.activeElement, h.element("#fool-heading"), action);
      assert.equal(h.element("#fool-controls").querySelectorAll("button:enabled")
         .some(button => button.dataset.foolAction === action), false, action + " is no longer enabled");
   }
});

test("disabling game controls moves a focused action to the heading without affecting unrelated focus", () => {
   const h = harness();
   h.accept(view({ phase: "defend", actor: 0, attacker: 1 }));
   const take = h.element("#fool-controls").querySelectorAll("button:enabled")
      .find(button => button.dataset.foolAction === "take");
   take.focus();
   h.context.privateReady = false;
   h.context.updateFoolControls();
   assert.equal(h.element("#fool-controls").disabled, true);
   assert.equal(h.document.activeElement, h.element("#fool-heading"));
   const draft = h.element("#private-draft");
   draft.focus();
   h.context.updateFoolControls();
   assert.equal(h.document.activeElement, draft);
});

test("a folded active game keeps separate Resign available inside the disabled-control boundary", () => {
   const h = harness();
   h.accept(view({ phase: "defend", actor: 0, attacker: 1 }));
   h.evaluate("foolFolded = true; renderFoolView()");
   assert.equal(h.element("#fool-board").hidden, true);
   assert.equal(h.element("#fool-players").hidden, false);
   const actions = h.element("#fool-actions");
   assert.equal(actions.children.length, 1, "only the separate concession action remains");
   const resign = actions.children[0];
   assert.equal(resign.dataset.foolAction, "resign");
   assert.equal(h.element("#fool-controls").contains(resign), true);
   assert.equal(h.element("#fool-controls").querySelectorAll("button:enabled").includes(resign), true);
   h.language("ru");
   assert.equal(actions.children[0].textContent, "Сдаться");
   h.context.privateReady = false;
   h.context.updateFoolControls();
   assert.equal(h.element("#fool-controls").disabled, true);
   assert.equal(h.element("#fool-controls").querySelectorAll("button:enabled").length, 0);
   h.context.privateReady = true;
   h.accept(view({ phase: "finished", actor: null, result: { winner: 1, reason: "resign" } }));
   assert.equal(h.element("#fool-controls").querySelectorAll("[data-fool-action]")
      .some(button => button.dataset.foolAction === "resign"), false);
});

test("Russian results name the same winner and losing player from either seat", () => {
   for (const seat of [0, 1]) {
      for (const winner of [0, 1]) {
         for (const reason of ["resign", "cards"]) {
            const h = harness("ru");
            h.context.ownLabel = "Guest " + (seat + 1);
            h.context.activeConversation.label = "Guest " + (2 - seat);
            const data = view({ phase: "finished", actor: null, result: { winner, reason } });
            data.seat = seat;
            h.accept(data);
            const losingAction = reason === "resign" ? "Сдача" : "Поражение";
            const expected = `Игра окончена. Победа: Гость ${winner + 1}. ${losingAction}: Гость ${2 - winner}.`;
            assert.equal(h.element("#fool-status").textContent, expected);
            assert.equal(h.element("#fool-announcement").textContent, expected);
            assert.equal(h.element("#fool-actions").children[0].dataset.foolAction, "offer");
         }
      }
   }
});

test("resignation keeps chosen names literal through language and identity changes", () => {
   const h = harness("ru");
   h.context.ownLabel = "Ася <b>$&{winner}";
   h.context.activeConversation.label = "李 &{loser}";
   h.accept(view({ phase: "finished", actor: null, result: { winner: 1, reason: "resign" } }));
   const status = h.element("#fool-status");
   const expected = "Игра окончена. Победа: 李 &{loser}. Сдача: Ася <b>$&{winner}.";
   assert.equal(status.textContent, expected);
   assert(status.children.every(child => typeof child === "string"), "names are rendered as text, not markup");
   h.language("en");
   assert.equal(status.textContent, "李 &{loser} won by resignation.");
   h.language("ru");
   assert.equal(status.textContent, expected);
   h.context.ownLabel = "Мария";
   h.context.activeConversation.label = "Никита";
   h.document.dispatchEvent(new Event("identitychange"));
   assert.equal(status.textContent, "Игра окончена. Победа: Никита. Сдача: Мария.");
   assert.equal(h.element("#fool-announcement").textContent, status.textContent);
   h.accept(view({ phase: "finished", actor: null, result: { winner: 1, reason: "cards" } }));
   assert.equal(status.textContent, "Игра окончена. Победа: Никита. Поражение: Мария.");
});

test("English result notices and both draw notices retain their existing wording", () => {
   for (const language of ["en", "ru"]) {
      const h = harness(language);
      for (const winner of [0, 1]) {
         if (language === "en") {
            h.accept(view({ phase: "finished", actor: null, result: { winner, reason: "resign" } }));
            assert.equal(h.element("#fool-status").textContent,
               winner === 0 ? "You won by resignation." : "Guest 2 won by resignation.");
         }
         h.accept(view({ phase: "finished", actor: null, result: { winner, reason: "cards" } }));
         assert.equal(h.element("#fool-status").textContent, language === "en"
            ? (winner === 0 ? "You won the game." : "Guest 2 won the game.")
            : `Игра окончена. Победа: Гость ${winner + 1}. Поражение: Гость ${2 - winner}.`);
      }
      h.accept(view({ phase: "finished", actor: null, result: { winner: null, reason: "draw" } }));
      assert.equal(h.element("#fool-status").textContent,
         language === "en" ? "The game ended in a draw." : "Игра закончилась вничью.");
   }
});

test("Russian result clauses independently follow both subjects across seats and result reasons", () => {
   const phrases = {
      neutral: { win: name => "Победа: " + name, cards: name => "Поражение: " + name, resign: name => "Сдача: " + name },
      masculine: { win: name => name + " победил", cards: name => name + " проиграл", resign: name => name + " сдался" },
      feminine: { win: name => name + " победила", cards: name => name + " проиграла", resign: name => name + " сдалась" }
   };
   for (const selfForm of Object.keys(phrases)) {
      for (const peerForm of Object.keys(phrases)) {
         for (const seat of [0, 1]) {
            for (const winner of [0, 1]) {
               for (const reason of ["cards", "resign"]) {
                  const h = harness("ru");
                  h.context.ownLabel = "Ася";
                  h.context.activeConversation.label = "Саша";
                  h.evaluate(`ui.setWording("self", "${selfForm}"); ui.setWording("peer", "${peerForm}")`);
                  const data = view({ phase: "finished", actor: null, result: { winner, reason } });
                  data.seat = seat;
                  h.accept(data);
                  const mine = winner === seat;
                  const win = phrases[mine ? selfForm : peerForm].win(mine ? "Ася" : "Саша");
                  const lose = phrases[mine ? peerForm : selfForm][reason](mine ? "Саша" : "Ася");
                  const expected = `Игра окончена. ${win}. ${lose}.`;
                  assert.equal(h.element("#fool-status").textContent, expected,
                     `${selfForm}/${peerForm}, viewer seat ${seat}, winner seat ${winner}, ${reason}`);
                  assert.equal(h.element("#fool-announcement").textContent, expected);
               }
            }
         }
      }
   }
});

test("preference updates rerender an existing result using stable identities even with identical labels", () => {
   const h = harness("ru");
   h.context.ownLabel = "Саша";
   h.context.activeConversation.label = "Саша";
   h.accept(view({ phase: "finished", actor: null, result: { winner: 0, reason: "resign" } }));
   const status = h.element("#fool-status");
   assert.equal(status.textContent, "Игра окончена. Победа: Саша. Сдача: Саша.");
   h.evaluate('ui.setWording("self", "feminine")');
   assert.equal(status.textContent, "Игра окончена. Саша победила. Сдача: Саша.");
   h.evaluate('ui.setWording("peer", "masculine")');
   assert.equal(status.textContent, "Игра окончена. Саша победила. Саша сдался.");
   h.language("en");
   assert.equal(status.textContent, "You won by resignation.");
   h.language("ru");
   assert.equal(status.textContent, "Игра окончена. Саша победила. Саша сдался.");
   h.evaluate('ui.setWording("peer", "neutral")');
   assert.equal(status.textContent, "Игра окончена. Саша победила. Сдача: Саша.");
   h.evaluate('ui.setWording("self", "neutral")');
   assert.equal(status.textContent, "Игра окончена. Победа: Саша. Сдача: Саша.");
   assert.equal(h.element("#fool-announcement").textContent, status.textContent);
});

test("chosen names remain literal in grammatical clauses and unknown preferences default to neutral", () => {
   const h = harness("ru");
   h.context.ownLabel = "Ася <b>$&{name}";
   h.context.activeConversation.label = "李 &{winnerClause}";
   h.evaluate('ui.setWording("self", "feminine"); ui.setWording("peer", "masculine")');
   h.accept(view({ phase: "finished", actor: null, result: { winner: 0, reason: "cards" } }));
   const status = h.element("#fool-status");
   assert.equal(status.textContent, "Игра окончена. Ася <b>$&{name} победила. 李 &{winnerClause} проиграл.");
   assert(status.children.every(child => typeof child === "string"), "names are text, never markup");
   h.evaluate('ui.setWording("self", "unexpected-value")');
   assert.equal(status.textContent, "Игра окончена. Победа: Ася <b>$&{name}. 李 &{winnerClause} проиграл.");
});
