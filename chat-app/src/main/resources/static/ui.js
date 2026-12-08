"use strict";

const ui = (() => {
   const catalog = new Map();
   const clocks = {
      en: new Intl.DateTimeFormat("en-US", { hour: "numeric", minute: "2-digit", timeZone: "UTC" }),
      ru: new Intl.DateTimeFormat("ru-RU", { hour: "2-digit", minute: "2-digit", hourCycle: "h23", timeZone: "UTC" })
   };
   let lang = "en";
   const preferenceKey = "local-chat.language";
   let preferenceOwner;
   let pendingChoice;
   let collisions = new Set();
   let namesPending = false;
   const wordings = new Map();

   function t(key, params = {}) {
      const entry = catalog.get(key);
      if (!entry) {
         return key;
      }
      return entry[lang === "ru" ? 1 : 0].replace(/\{(\w+)\}/g, (token, field) => params[field] ?? token);
   }

   function change(value) {
      lang = value === "ru" ? "ru" : "en";
      document.documentElement.lang = lang;
      document.title = "Local Chat";
      for (const select of document.querySelectorAll(".interface-language")) {
         select.value = lang;
      }
      for (const node of document.querySelectorAll("[data-text]")) {
         node.textContent = t(node.dataset.text);
      }
      for (const attr of ["aria-label", "placeholder"]) {
         for (const node of document.querySelectorAll(`[data-${attr}]`)) {
            node.setAttribute(attr, t(node.getAttribute("data-" + attr)));
         }
      }
      document.dispatchEvent(new Event("languagechange"));
   }

   function enableSelectors() {
      for (const select of document.querySelectorAll(".interface-language")) {
         select.disabled = false;
         select.addEventListener("change", () => {
            change(select.value);
            if (preferenceOwner) {
               writeConversationStorage(preferenceKey, preferenceOwner + "/" + lang);
            } else {
               pendingChoice = lang;
            }
         });
      }
   }

   function visibleName(label) {
      return label.replace(/[\p{Cf}\u034F]/gu, "");
   }

   function labelsChanged() {
      if (namesPending) {
         return;
      }
      namesPending = true;
      queueMicrotask(() => {
         namesPending = false;
         const labels = new Set([...getChatLabels(), ...getConversationLabels()].map(visibleName));
         const next = new Set([...labels].filter(label => /^Гость \d+$/.test(label)
            && labels.has(label.replace("Гость", "Guest"))));
         if (next.size === collisions.size && [...next].every(label => collisions.has(label))) {
            return;
         }
         collisions = next;
         document.dispatchEvent(new Event("identitychange"));
      });
   }

   return {
      uuid() {
         if (typeof crypto.randomUUID === "function") return crypto.randomUUID();
         // Plain HTTP on a LAN lacks randomUUID(), but still provides secure random bytes.
         const bytes = crypto.getRandomValues(new Uint8Array(16));
         bytes[6] = (bytes[6] & 0x0f) | 0x40;
         bytes[8] = (bytes[8] & 0x3f) | 0x80;
         const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, "0")).join("");
         return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
      },
      add(entries) {
         for (const [key, pair] of Object.entries(entries)) {
            catalog.set(key, pair);
         }
      },
      get lang() { return lang; },
      t, labelsChanged, visibleName, enableSelectors,
      wording(participantId) { return wordings.get(participantId) ?? "neutral"; },
      setWording(participantId, value) {
         if (!participantId) return;
         const next = value === "masculine" || value === "feminine" ? value : "neutral";
         const previous = wordings.get(participantId) ?? "neutral";
         wordings.set(participantId, next);
         if (previous !== next) document.dispatchEvent(new Event("identitychange"));
      },
      resultClause(action, name, participantId) {
         const form = wordings.get(participantId) ?? "neutral";
         return t("wording." + action + "." + form, { name });
      },
      restore(owner, tabId) {
         preferenceOwner = owner;
         const saved = readConversationStorage(preferenceKey);
         // Earlier clients associated the preference with the tab ID instead of the Participant.
         const previous = readConversationStorage("local-chat.language." + tabId);
         const restored = saved === owner + "/ru" || (saved === null && previous === "ru") ? "ru" : "en";
         change(pendingChoice ?? restored);
         pendingChoice = undefined;
         writeConversationStorage(preferenceKey, owner + "/" + lang);
      },
      room(id) { return catalog.has("room." + id) ? t("room." + id) : id; },
      time(iso) {
         const instant = new Date(iso);
         // Use the viewer's current zone and its UTC offset at the message's instant, including DST.
         // The UTC formatters can then be reused regardless of which zone the viewer travels to.
         const localTime = instant.getTime() - instant.getTimezoneOffset() * 60_000;
         return clocks[lang].format(localTime);
      },
      name(raw) {
         if (lang !== "ru" || !/^Guest \d+$/.test(raw)) {
            return raw;
         }
         const localized = raw.replace("Guest", "Гость");
         return collisions.has(localized) ? t("assignedCollision", { name: localized }) : localized;
      },
      error(code, fallbackMessage) {
         if (code && catalog.has(code)) {
            return t(code);
         }
         return lang === "en" && fallbackMessage ? fallbackMessage : t("unknownError");
      }
   };
})();
