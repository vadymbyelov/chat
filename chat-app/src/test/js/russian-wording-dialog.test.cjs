"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

function harness() {
   const elements = new Map();
   const document = Object.assign(new EventTarget(), { hidden: true, documentElement: {} });
   class Element extends EventTarget {
      dataset = {};
      attributes = {};
      children = [];
      value = "";
      textContent = "";
      hidden = false;
      disabled = false;
      open = false;
      append(...nodes) { this.children.push(...nodes); }
      replaceChildren(...nodes) { this.children = nodes; }
      setAttribute(key, value) { this.attributes[key] = value; }
      removeAttribute(key) { delete this.attributes[key]; }
      focus() { document.activeElement = this; }
      showModal() { this.open = true; }
      close() { this.open = false; this.dispatchEvent(new Event("close")); }
      querySelector(selector) {
         if (selector === "input:checked") return radios.find(radio => radio.checked);
         return element(selector);
      }
      querySelectorAll(selector) { return selector === "input" ? radios : []; }
   }
   function element(selector) {
      if (!elements.has(selector)) elements.set(selector, new Element());
      return elements.get(selector);
   }
   const radios = ["masculine", "feminine", "neutral"].map(value => Object.assign(new Element(), { value, checked: value === "neutral" }));
   const languageSelector = new Element();
   const examples = radios.map(radio => Object.assign(new Element(), { dataset: { wordingExample: radio.value } }));
   document.querySelector = element;
   document.querySelectorAll = selector => selector === "[data-wording-example]" ? examples
      : selector === ".interface-language" ? [languageSelector] : [];
   document.createElement = () => new Element();
   const publications = [];
   let client;
   class Client {
      constructor(options) { client = this; Object.assign(this, options); }
      publish(request) { publications.push({ destination: request.destination, ...JSON.parse(request.body) }); }
   }
   let requestNumber = 0;
   let timerNumber = 0;
   const timers = new Map();
   const context = vm.createContext({
      document, window: new EventTarget(), Event, URL,
      location: { href: "http://localhost/", protocol: "http:" },
      StompJs: { Client, TickerStrategy: {} },
      crypto: { randomUUID: () => "request-" + ++requestNumber },
      setTimeout: callback => { timers.set(++timerNumber, callback); return timerNumber; },
      clearTimeout: id => timers.delete(id), queueMicrotask: callback => callback(),
      roomView: element("#room-view"), roomViewButton: element("#room-view-button"), privateMessages: element("#private-messages"),
      getConversationLabels: () => [], renderFoolView() {}, updateConversationParticipantLabel() {},
      disconnectConversationView() {}, clearConversationRoster() {}, readConversationStorage: () => null,
      writeConversationStorage() {}, isChatViewVisible: () => true
   });
   for (const filename of ["ui.js", "shell-text.js", "errors-text.js", "chat.js"]) {
      vm.runInContext(readFileSync(path.join(__dirname, "../../main/resources/static", filename), "utf8"), context, { filename });
   }
   function identity(russianWording = "neutral", canChangeName = true, label = "Guest 7") {
      context.updateOwnIdentity({ participantId: "self", label, russianWording, canChangeName });
   }
   identity();
   context.setStatus("ready", "roomConnected");
   return {
      element, context, publications, client, radios, examples, identity,
      open(mode) { element(mode === "name" ? "#change-name" : "#change-wording").dispatchEvent(new Event("click")); },
      choose(value) { radios.forEach(radio => { radio.checked = radio.value === value; }); },
      submit() { element("#name-form").dispatchEvent(new Event("submit", { cancelable: true })); },
      cancel() { element("#cancel-name").dispatchEvent(new Event("click")); },
      language(value) {
         languageSelector.value = value;
         languageSelector.dispatchEvent(new Event("change"));
      },
      readyNotice() {
         vm.runInContext('selectedRoom = "general"; joinRequestId = "join"; roomSubscription = {};', context);
         context.handleNotice({ type: "ready", requestId: "join", roomId: "general" });
      },
      savedPreference() { return vm.runInContext('ui.wording("self")', context); }
   };
}

test("wording can be saved without a name, and remains editable after naming", () => {
   const h = harness();
   h.open("wording");
   assert.equal(h.element("#name-fields").hidden, true);
   assert.equal(h.element("#russian-wording").open, false);
   h.choose("feminine");
   h.submit();
   assert.deepEqual(h.publications[0], { destination: "/app/session/wording", requestId: "request-1", russianWording: "feminine" });
   assert.equal(h.savedPreference(), "neutral", "draft is not a committed preference");
   h.context.handleNotice({ type: "session-wording-changed", requestId: "request-1", participantId: "self", label: "Guest 7", canChangeName: true, russianWording: "feminine" });
   assert.equal(h.savedPreference(), "feminine");
   assert.equal(h.element("#name-dialog").open, false);
   assert.equal(h.element("#change-name").hidden, false);
   h.identity("feminine", false, "Ася");
   assert.equal(h.element("#change-name").hidden, true);
   assert.equal(h.element("#change-wording").hidden, false);
   h.open("wording");
   assert.equal(h.radios.find(radio => radio.checked).value, "feminine");
});

test("cancel discards staged wording and rejected combined name save preserves the editable draft", () => {
   const h = harness();
   h.open("wording"); h.choose("feminine"); h.cancel(); h.open("wording");
   assert.equal(h.radios.find(radio => radio.checked).value, "neutral");
   h.cancel(); h.open("name");
   h.element("#display-name").value = "Саша";
   h.choose("masculine"); h.submit();
   assert.deepEqual(h.publications[0], { destination: "/app/session/name", requestId: "request-1", name: "Саша", russianWording: "masculine" });
   h.context.handleNotice({ type: "session-name-error", requestId: "request-1", participantId: "self", label: "Guest 7", canChangeName: true, russianWording: "neutral", code: "nameTaken" });
   assert.equal(h.element("#name-dialog").open, true);
   assert.equal(h.element("#display-name").value, "Саша");
   assert.equal(h.radios.find(radio => radio.checked).value, "masculine");
   assert.equal(h.savedPreference(), "neutral");
   assert.equal(h.element("#save-name").disabled, false);
   assert.equal(h.element("#wording-options").disabled, false);
   assert.match(h.element("#name-error").textContent, /already in use/);
   h.element("#display-name").value = "Ася"; h.submit();
   h.context.handleNotice({ type: "session-name-changed", requestId: "request-2", participantId: "self", label: "Ася", canChangeName: false, russianWording: "masculine" });
   assert.equal(h.element("#name-dialog").open, false);
   assert.equal(h.savedPreference(), "masculine");
   assert.equal(h.element("#change-wording").hidden, false);
});

test("interface-language changes keep the name and wording draft intact", () => {
   const h = harness(); h.open("name");
   h.element("#display-name").value = "Ася";
   h.choose("feminine");
   h.language("ru");
   assert.equal(h.element("#name-title").textContent, "Сменить отображаемое имя");
   assert.equal(h.element("#display-name").value, "Ася");
   assert.equal(h.radios.find(radio => radio.checked).value, "feminine");
   assert.equal(h.element("#name-dialog").open, true);
   assert.equal(h.examples.find(example => example.dataset.wordingExample === "feminine").textContent, "Ася победила");
   h.language("en");
   assert.equal(h.element("#display-name").value, "Ася");
   assert.equal(h.radios.find(radio => radio.checked).value, "feminine");
});

test("a disconnected pending wording save unlocks the draft and reconnect accepts the authoritative preference", () => {
   const h = harness(); h.open("wording"); h.choose("feminine"); h.submit();
   assert.equal(h.element("#wording-options").disabled, true);
   assert.equal(h.element("#cancel-name").disabled, true);
   const escape = new Event("cancel", { cancelable: true });
   h.element("#name-dialog").dispatchEvent(escape);
   assert.equal(escape.defaultPrevented, true);
   h.client.onWebSocketClose();
   assert.equal(h.element("#cancel-name").disabled, false);
   assert.equal(h.element("#save-name").disabled, true);
   assert.equal(h.element("#name-dialog").open, true);
   assert.equal(h.radios.find(radio => radio.checked).value, "feminine");
   h.identity("feminine"); h.readyNotice();
   assert.equal(h.savedPreference(), "feminine");
   assert.equal(h.element("#save-name").disabled, false);
   assert.equal(h.element("#change-name").hidden, false);
   assert.equal(h.element("#change-wording").hidden, false);
   assert.match(h.element("#name-error").textContent, /try saving.*wording preference again/);
});


test("wording errors keep the selected draft while only a matching success closes the dialog", () => {
   const h = harness(); h.open("wording"); h.choose("feminine"); h.submit();
   h.context.handleNotice({ type: "session-wording-error", requestId: "request-1", participantId: "self", label: "Guest 7", canChangeName: true, russianWording: "neutral", code: "invalidPayload" });
   assert.equal(h.element("#name-dialog").open, true);
   assert.equal(h.savedPreference(), "neutral");
   assert.equal(h.radios.find(radio => radio.checked).value, "feminine");
   assert.equal(h.element("#save-name").disabled, false);
   h.submit();
   h.context.handleNotice({ type: "session-wording-changed", requestId: "earlier-request", participantId: "self", label: "Guest 7", canChangeName: true, russianWording: "neutral" });
   assert.equal(h.element("#name-dialog").open, true, "unrelated acknowledgement leaves pending edit open");
   assert.equal(h.element("#save-name").disabled, true);
   h.context.handleNotice({ type: "session-wording-changed", requestId: "request-2", participantId: "self", label: "Guest 7", canChangeName: true, russianWording: "feminine" });
   assert.equal(h.element("#name-dialog").open, false);
   assert.equal(h.savedPreference(), "feminine");
});

test("reconnect refreshes wording examples after name expiry without replacing staged edits", () => {
   const h = harness();
   h.identity("feminine", false, "Ася");
   h.open("wording");
   h.choose("masculine");
   h.client.onWebSocketClose();
   h.identity("neutral", true, "Guest 7");
   h.readyNotice();
   assert.equal(h.element("#guest").textContent, "Guest 7");
   assert.equal(h.examples.find(example => example.dataset.wordingExample === "feminine").textContent, "Guest 7 победила");
   assert.equal(h.examples.find(example => example.dataset.wordingExample === "neutral").textContent, "Победа: Guest 7");
   assert.equal(h.radios.find(radio => radio.checked).value, "masculine", "the staged form remains editable");
   assert.equal(h.element("#name-dialog").open, true);

   const naming = harness();
   naming.open("name");
   naming.element("#display-name").value = "Черновик";
   naming.element("#display-name").dispatchEvent(new Event("input"));
   naming.choose("feminine");
   naming.client.onWebSocketClose();
   naming.identity("neutral", true, "Guest 7");
   naming.readyNotice();
   assert.equal(naming.element("#display-name").value, "Черновик");
   assert.equal(naming.radios.find(radio => radio.checked).value, "feminine");
   assert.equal(naming.examples.find(example => example.dataset.wordingExample === "feminine").textContent, "Черновик победила");
});
