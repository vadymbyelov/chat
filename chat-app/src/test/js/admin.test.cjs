"use strict";

const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

function harness(responses) {
   const elements = new Map();
   const calls = [];
   const writes = [];
   const events = [];
   const html = readFileSync(path.join(__dirname, "../../main/resources/static/admin.html"), "utf8");
   const labels = Array.from(html.matchAll(/data-text="([^"]+)"/g), match => ({ dataset: { text: match[1] }, textContent: "" }));
   const document = { documentElement: {}, querySelectorAll: selector => selector === "[data-text]" ? labels : [] };
   const parents = { "login-form": "login-panel", username: "login-form", password: "login-form", login: "login-form",
      "overview-title": "overview-panel", refresh: "overview-panel", logout: "overview-panel" };
   function element(id) {
      if (!elements.has(id)) {
         let value = "";
         let disabled = false;
         const node = {
            id, hidden: false, inert: false, textContent: "", listeners: {},
            get value() { return value; },
            set value(next) { value = next; events.push({ type: "value", id, value: next }); },
            get disabled() { return disabled; },
            set disabled(next) { disabled = next; events.push({ type: "disabled", id, value: next }); },
            setAttribute() {},
            contains(candidate) {
               for (let current = candidate; current; current = parents[current.id] && element(parents[current.id])) {
                  if (current === this) return true;
               }
               return false;
            },
            focus() {
               for (let current = this; current; current = parents[current.id] && element(parents[current.id])) {
                  if (current.hidden || current.inert || current.disabled) return;
               }
               document.activeElement = this;
               events.push({ type: "focus", id });
            },
            blur() {
               events.push({ type: "blur", id });
               if (document.activeElement === this) document.activeElement = document.body;
            },
            addEventListener(type, handler) { this.listeners[type] = handler; }
         };
         elements.set(id, node);
      }
      return elements.get(id);
   }
   document.body = element("body");
   document.activeElement = document.body;
   document.getElementById = element;
   vm.runInNewContext(readFileSync(path.join(__dirname, "../../main/resources/static/admin.js"), "utf8"), {
      document, Intl, Date,
      localStorage: { getItem: () => null, setItem: (key, value) => writes.push([key, value]) },
      fetch: async (url, options) => {
         calls.push({ url, options });
         events.push({ type: "fetch", url });
         assert.ok(responses.length, `Unexpected request: ${url}`);
         const next = responses.shift();
         if (next instanceof Error) throw next;
         return { ok: !next.status || next.status < 400, status: next.status || 200, json: async () => next.body };
      }
   });
   return {
      element, calls, writes, events, activeElement: () => document.activeElement, label: key => labels.find(node => node.dataset.text === key).textContent,
      settle: () => new Promise(resolve => setImmediate(resolve)),
      fire: (id, type = "click") => element(id).listeners[type]({ preventDefault() {}, target: element(id) })
   };
}
const anonymous = token => ({ body: { enabled: true, authenticated: false, csrfToken: token } });
const authenticated = { body: { enabled: true, authenticated: true, csrfToken: "signed-in-token" } };
const overview = { body: { status: "running", onlineParticipants: 3, openConversations: 2, unfinishedGames: 1,
   totalGames: 1234, totalInvitationsSent: 2456, totalInvitationsAccepted: 2010, totalsSince: "2026-12-01T10:00:00Z",
   uptimeSeconds: 3661, refreshedAt: "2026-12-04T12:00:00Z" } };

test("login clears the password, supplies CSRF, refreshes only on demand, and logout clears figures", async () => {
   const h = harness([anonymous("login-token"), authenticated, overview, overview, anonymous("logout-token")]);
   await h.settle();
   h.element("password").value = "test-only-password";
   await h.fire("login-form", "submit");
   assert.equal(h.element("password").value, "");
   assert.equal(h.calls[1].options.headers["X-Admin-CSRF"], "login-token");
   assert.equal(h.element("overview-panel").hidden, false);
   assert.equal(h.element("online-participants").textContent, "3");
   assert.equal(h.element("uptime").textContent, "1 h 1 m 1 s");
   assert.match(h.element("refreshed").textContent, /Last refreshed:/);
   assert.equal(h.calls.length, 3);
   await h.fire("refresh");
   assert.equal(h.calls.length, 4);
   await h.fire("logout");
   assert.equal(h.calls[4].options.headers["X-Admin-CSRF"], "signed-in-token");
   assert.equal(h.element("overview-panel").hidden, true);
   assert.equal(h.element("online-participants").textContent, "—");
   assert.equal(h.element("total-games").textContent, "—");
   assert.equal(h.element("total-invitations-sent").textContent, "—");
   assert.equal(h.element("total-invitations-accepted").textContent, "—");
   assert.equal(h.element("totals-since").textContent, "—");
});

test("expired authentication hides protected data and obtains a new login token", async () => {
   const h = harness([authenticated, overview, { status: 401, body: { error: "authentication_required" } }, anonymous("renewed-token"), authenticated, overview]);
   await h.settle();
   await h.fire("refresh");
   assert.equal(h.element("overview-panel").hidden, true);
   assert.equal(h.element("online-participants").textContent, "—");
   assert.match(h.element("error").textContent, /expired/);
   assert.equal(h.element("total-games").textContent, "—");
   assert.equal(h.element("totals-since").textContent, "—");
   h.element("password").value = "test-only-password";
   await h.fire("login-form", "submit");
   assert.equal(h.calls[4].options.headers["X-Admin-CSRF"], "renewed-token");
});

test("rejected stale CSRF recovers on the next attempt and rejected credentials clear password", async () => {
   const h = harness([anonymous("stale"), { status: 403, body: { error: "csrf_rejected" } }, anonymous("fresh"), { status: 401, body: { error: "invalid_credentials" } }]);
   await h.settle();
   h.element("password").value = "test-only-password";
   await h.fire("login-form", "submit");
   assert.match(h.element("error").textContent, /security token/);
   h.element("password").value = "test-only-password";
   await h.fire("login-form", "submit");
   assert.equal(h.calls[3].options.headers["X-Admin-CSRF"], "fresh");
   assert.equal(h.element("password").value, "");
   assert.match(h.element("error").textContent, /incorrect/);
});

test("disabled administration and Russian switching do not write guest preferences", async () => {
   const h = harness([{ body: { enabled: false, authenticated: false, csrfToken: null } }]);
   await h.settle();
   assert.equal(h.element("login-panel").hidden, true);
   assert.match(h.element("notice").textContent, /disabled/);
   h.element("language").value = "ru";
   await h.fire("language", "change");
   assert.match(h.element("notice").textContent, /отключено/);
   assert.deepEqual(h.writes, [["localchat.admin.language", "ru"]]);
   assert.equal(h.calls.length, 1);
});


test("activity totals and counting date localize without fetching and update only on Refresh", async () => {
   const updated = { body: { ...overview.body, totalGames: 1235, totalInvitationsSent: 2457, totalInvitationsAccepted: 2011 } };
   const h = harness([authenticated, overview, updated]);
   await h.settle();
   const expectedDate = language => new Intl.DateTimeFormat(language, { dateStyle: "medium", timeStyle: "medium" })
      .format(new Date(overview.body.totalsSince));
   for (const [id, key] of [["total-games", "totalGames"], ["total-invitations-sent", "totalInvitationsSent"], ["total-invitations-accepted", "totalInvitationsAccepted"]]) {
      assert.equal(h.element(id).textContent, new Intl.NumberFormat("en").format(overview.body[key]));
   }
   assert.equal(h.label("totalGames"), "Games played (total)");
   assert.equal(h.label("totalInvitationsSent"), "Conversation invitations sent");
   assert.equal(h.label("totalInvitationsAccepted"), "Conversation invitations accepted");
   assert.equal(h.element("totals-since").textContent, "Counting since: " + expectedDate("en"));
   h.element("language").value = "ru";
   await h.fire("language", "change");
   assert.equal(h.label("totalGames"), "Всего начатых игр");
   assert.equal(h.label("totalInvitationsSent"), "Приглашений в беседу отправлено");
   assert.equal(h.label("totalInvitationsAccepted"), "Приглашений в беседу принято");
   assert.equal(h.element("totals-since").textContent, "Учёт с: " + expectedDate("ru"));
   assert.equal(h.element("total-games").textContent, new Intl.NumberFormat("ru").format(1234));
   assert.equal(h.calls.length, 2);
   await h.fire("refresh");
   assert.equal(h.calls.length, 3);
   assert.equal(h.element("total-games").textContent, new Intl.NumberFormat("ru").format(1235));
   assert.equal(h.element("total-invitations-sent").textContent, new Intl.NumberFormat("ru").format(2457));
   assert.equal(h.element("total-invitations-accepted").textContent, new Intl.NumberFormat("ru").format(2011));
   assert.equal(h.element("totals-since").textContent, "Учёт с: " + expectedDate("ru"));
});


test("submitting a focused password releases autofill before clearing and keeps hidden credentials disabled", async () => {
   const h = harness([anonymous("login-token"), authenticated, overview, anonymous("logout-token")]);
   await h.settle();
   h.element("password").value = "test-only-password";
   h.element("password").focus();
   assert.equal(h.activeElement(), h.element("password"));
   h.events.length = 0;
   await h.fire("login-form", "submit");
   const blurred = h.events.findIndex(event => event.type === "blur" && event.id === "password");
   const cleared = h.events.findIndex(event => event.type === "value" && event.id === "password" && event.value === "");
   const disabled = h.events.findIndex(event => event.type === "disabled" && event.id === "password" && event.value);
   const request = h.events.findIndex(event => event.type === "fetch" && event.url.endsWith("/login"));
   assert.ok(blurred >= 0 && blurred < cleared && blurred < disabled && blurred < request,
      "Release credential focus before changing its value or disabling the input");
   assert.equal(h.element("login-panel").hidden, true);
   assert.equal(h.element("login-panel").inert, true);
   for (const id of ["username", "password", "login"]) assert.equal(h.element(id).disabled, true, id);
   assert.equal(h.activeElement(), h.element("overview-title"));
   h.element("password").focus();
   assert.equal(h.activeElement(), h.element("overview-title"), "A hidden credential cannot regain focus");
   await h.fire("logout");
   assert.equal(h.element("login-panel").hidden, false);
   assert.equal(h.element("login-panel").inert, false);
   for (const id of ["username", "password", "login"]) assert.equal(h.element(id).disabled, false, id);
   assert.equal(h.activeElement(), h.element("password"));
});

test("successful authentication moves focus away from credentials even if overview refresh fails", async () => {
   const h = harness([anonymous("login-token"), authenticated, new Error("offline")]);
   await h.settle();
   h.element("password").value = "test-only-password";
   h.element("password").focus();
   await h.fire("login-form", "submit");
   assert.equal(h.element("overview-panel").hidden, false);
   assert.equal(h.element("password").disabled, true);
   assert.equal(h.element("login-panel").inert, true);
   assert.equal(h.activeElement(), h.element("overview-title"));
   assert.match(h.element("error").textContent, /Could not reach/);
   h.element("language").focus();
   h.element("language").value = "ru";
   await h.fire("language", "change");
   assert.equal(h.activeElement(), h.element("language"), "A normal rerender preserves focus");
});

test("older overview responses show unavailable totals and a localized restart notice until refreshed", async () => {
   const legacy = { body: { status: "running", onlineParticipants: 1, openConversations: 2, unfinishedGames: 0,
      uptimeSeconds: 120, refreshedAt: overview.body.refreshedAt } };
   const zeros = { body: { ...overview.body, totalGames: 0, totalInvitationsSent: 0, totalInvitationsAccepted: 0 } };
   const h = harness([authenticated, legacy, zeros]);
   await h.settle();
   for (const id of ["total-games", "total-invitations-sent", "total-invitations-accepted", "totals-since"]) {
      assert.equal(h.element(id).textContent, "—", id);
   }
   assert.equal(h.element("unfinished-games").textContent, "0");
   assert.match(h.element("notice").textContent, /Restart the server/);
   h.element("language").value = "ru";
   await h.fire("language", "change");
   assert.match(h.element("notice").textContent, /Перезапустите сервер/);
   assert.equal(h.calls.length, 2, "Language switching does not fetch or invent totals");
   await h.fire("refresh");
   for (const id of ["total-games", "total-invitations-sent", "total-invitations-accepted"]) {
      assert.equal(h.element(id).textContent, "0", id);
   }
   assert.equal(h.element("notice").textContent, "");
});

test("malformed counters and an absent date never display NaN, Infinity, or a fabricated zero", async () => {
   const h = harness([authenticated, { body: { ...overview.body, onlineParticipants: "3", openConversations: null,
      unfinishedGames: Infinity, totalGames: NaN, totalInvitationsSent: "12", totalInvitationsAccepted: -1,
      totalsSince: null, uptimeSeconds: Infinity } }]);
   await h.settle();
   for (const id of ["online-participants", "open-conversations", "unfinished-games", "total-games",
      "total-invitations-sent", "total-invitations-accepted", "totals-since", "uptime"]) {
      assert.equal(h.element(id).textContent, "—", id);
   }
   assert.match(h.element("notice").textContent, /Restart the server/);
});
