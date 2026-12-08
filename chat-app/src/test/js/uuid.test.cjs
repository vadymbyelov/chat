"use strict";
const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

function load(crypto) {
   const context = vm.createContext({ crypto });
   vm.runInContext(readFileSync(path.join(__dirname, "../../main/resources/static/ui.js"), "utf8"), context);
   return vm.runInContext("ui", context);
}

test("UUIDs retain native secure-context generation when available", () => {
   const expected = "12345678-1234-4123-8123-123456789abc";
   const crypto = { randomUUID() { assert.equal(this, crypto); return expected; } };
   assert.equal(load(crypto).uuid(), expected);
});

test("LAN HTTP UUIDs use secure bytes with UUIDv4 version and variant bits", () => {
   let calls = 0;
   const ui = load({ getRandomValues(bytes) {
      calls++;
      assert.equal(bytes.length, 16);
      bytes.set(Array.from({ length: 16 }, (_, index) => index));
      return bytes;
   } });
   assert.equal(ui.uuid(), "00010203-0405-4607-8809-0a0b0c0d0e0f");
   assert.equal(calls, 1);
});

test("UUID generation fails rather than substituting insecure randomness", () => {
   assert.throws(() => load({}).uuid(), /getRandomValues/);
});
