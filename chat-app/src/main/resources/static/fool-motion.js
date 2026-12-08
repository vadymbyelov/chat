"use strict";

// Visual flights never own game state or postpone the availability of a move.
globalThis.foolMotion = (() => {
   const flights = new Set();
   const reduced = typeof matchMedia === "function" ? matchMedia("(prefers-reduced-motion: reduce)") : null;
   let pending;
   let deferred;
   let layer;
   let observed;
   let size;
   let observer;

   const cards = table => table.flatMap(pair => [pair.attack, pair.cover].filter(Boolean));
   const shown = () => !document.hidden && !foolFolded && !foolBoard.hidden
      && (typeof isChatViewVisible !== "function" || isChatViewVisible(privateView));
   const resting = card => [...foolBoard.querySelectorAll(".fool-played-pile [data-card]")]
      .find(node => node.dataset.card === card);
   const landingTarget = flight => flight.outgoing ? flight.outgoing.targets.get(flight.card) : resting(flight.card);

   // The next Bout is already playable while this pile's final card is in flight.
   // Keep its visual copy separate so a fast next lead never cuts that landing short.
   function archiveDeferred() {
      const pile = foolBoard.querySelector(".fool-played-pile");
      const felt = foolBoard.querySelector(".fool-felt");
      const outgoing = { targets: new Map(), members: new Set() };
      if (pile && felt && layer) {
         const rect = pile.getBoundingClientRect();
         const feltRect = felt.getBoundingClientRect();
         const copy = pile.cloneNode(true);
         copy.style.position = "absolute";
         copy.style.left = rect.left - feltRect.left + "px";
         copy.style.top = rect.top - feltRect.top + "px";
         copy.style.width = rect.width + "px";
         copy.style.height = rect.height + "px";
         copy.style.zIndex = "0";
         const originals = new Map([...pile.querySelectorAll("[data-card]")]
            .map(node => [node.dataset.card, node]));
         for (const node of copy.querySelectorAll("[data-card]")) {
            const original = originals.get(node.dataset.card);
            // The archive leaves .fool-table's query container. Freeze its actual
            // narrow/wide layout before that change can alter the pile offsets.
            if (original && typeof getComputedStyle === "function") {
               node.style.transform = getComputedStyle(original).transform;
            }
            outgoing.targets.set(node.dataset.card, node);
            node.removeAttribute("data-card");
            node.removeAttribute("data-fool-flight-hidden");
         }
         outgoing.node = copy;
         layer.append(copy);
      }
      for (const flight of flights) {
         if (!flight.outgoing) {
            flight.outgoing = outgoing;
            outgoing.members.add(flight);
         }
      }
      if (!outgoing.members.size) outgoing.node?.remove();
      deferred = undefined;
   }

   function reveal() {
      for (const node of foolBoard.querySelectorAll("[data-fool-flight-hidden]")) {
         node.style.visibility = "";
         delete node.dataset.foolFlightHidden;
      }
   }

   function cancel() {
      pending = undefined;
      deferred = undefined;
      observer?.disconnect();
      observer = undefined;
      observed = undefined;
      size = undefined;
      for (const flight of flights) {
         flight.cancelled = true;
         flight.animation?.cancel();
         flight.node?.remove();
      }
      flights.clear();
      layer?.remove();
      layer = undefined;
      reveal();
   }

   function settle() {
      cancel();
      if (typeof renderFoolView === "function") {
         renderFoolView();
      }
   }

   function prepare(previous, next, event) {
      pending = undefined;
      if (previous?.gameId !== next?.gameId || !next?.game) {
         cancel();
         return;
      }
      if (deferred && next.game.table.length) {
         archiveDeferred();
      }
      if (next.revision > previous.revision + 1
          || (next.game.bout !== previous.game?.bout && !event?.play)
          || (next.game.phase === "finished" && !event?.play)) {
         cancel();
      }
      if (event?.type !== "fool-view" || !event.play || !previous?.game
          || next.revision !== previous.revision + 1 || reduced?.matches || !shown()
          || typeof Element === "undefined" || typeof Element.prototype.animate !== "function") {
         return;
      }
      const { card, seat, bout } = event.play;
      if (bout !== previous.game.bout || !card) {
         return;
      }
      const before = cards(previous.game.table);
      let table = next.game.table;
      if (!table.length && next.game.boutEnd?.cardCount === before.length + 1) {
         table = previous.game.table.map(pair => ({ ...pair }));
         const last = next.game.boutEnd.lastPair;
         if (last.cover && table.at(-1)?.attack === last.attack && !table.at(-1).cover) {
            table[table.length - 1] = { ...last };
         } else {
            table.push({ ...last });
         }
      }
      const after = cards(table);
      if (after.length !== before.length + 1 || after.at(-1) !== card
          || before.some((value, index) => value !== after[index])) {
         return;
      }
      const felt = foolBoard.querySelector(".fool-felt");
      const rect = felt?.getBoundingClientRect();
      if (!rect?.width || !rect.height) {
         return;
      }
      const mine = seat === next.seat;
      const hand = mine ? [...foolBoard.querySelectorAll(".fool-hand [data-card]")]
         .find(node => node.dataset.card === card) : undefined;
      const origin = hand?.getBoundingClientRect();
      if (mine && !origin?.width) {
         return;
      }
      pending = { card, mine, origin, rect };
      if (!next.game.table.length) {
         deferred = { gameId: next.gameId, table };
      }
   }

   function table(game) {
      return deferred && deferred.gameId === foolView?.gameId && !game.table.length
         ? deferred.table : game.table;
   }

   function finish(flight) {
      if (flight.cancelled) {
         return;
      }
      flights.delete(flight);
      flight.node.remove();
      if (flight.outgoing) {
         const outgoing = flight.outgoing;
         const target = outgoing.targets.get(flight.card);
         if (target) target.style.visibility = "";
         outgoing.members.delete(flight);
         if (!outgoing.members.size) outgoing.node?.remove();
      }
      reveal();
      for (const remaining of flights) {
         hide(landingTarget(remaining));
      }
      if (!flights.size) {
         layer?.remove();
         layer = undefined;
         if (deferred) {
            deferred = undefined;
            renderFoolView();
         }
      }
   }

   function hide(node) {
      if (node) {
         node.dataset.foolFlightHidden = "true";
         node.style.visibility = "hidden";
      }
   }

   function beforeRender() {
      const felt = foolBoard.querySelector(".fool-felt");
      if (!felt || typeof getComputedStyle !== "function") {
         return;
      }
      const rect = felt.getBoundingClientRect();
      for (const flight of flights) {
         const current = getComputedStyle(flight.node);
         flight.before = { left: rect.left, top: rect.top,
            transform: current.transform, boxShadow: current.boxShadow };
      }
   }

   function retarget(flight, target, felt) {
      const effect = flight.animation?.effect;
      if (!target || !effect?.setKeyframes || typeof getComputedStyle !== "function") {
         return;
      }
      const transform = getComputedStyle(target).transform;
      const components = transform.match(/^matrix\(([^)]+)\)$/)?.[1].split(",").map(Number);
      const linear = components?.length === 6 ? components.slice(0, 4) : [1, 0, 0, 1];
      const rect = target.getBoundingClientRect();
      const origin = felt.getBoundingClientRect();
      const node = flight.node;
      const x = rect.left + rect.width / 2 - origin.left
         - parseFloat(node.style.left) - parseFloat(node.style.width) / 2;
      const y = rect.top + rect.height / 2 - origin.top
         - parseFloat(node.style.top) - parseFloat(node.style.height) / 2;
      const endpoint = `matrix(${[...linear, x, y].map(value => Math.round(value * 10000) / 10000).join(",")})`;
      const before = flight.before;
      flight.before = undefined;
      const dx = before ? before.left - origin.left : 0;
      const dy = before ? before.top - origin.top : 0;
      if (endpoint === flight.endpoint && Math.abs(dx) < .001 && Math.abs(dy) < .001) {
         return;
      }
      const progress = effect.getComputedTiming().progress;
      if (progress === null || progress >= 1) {
         return;
      }
      // Pin the sampled frame at the current eased progress, then use the
      // remaining original timeline to meet the new resting transform.
      // Updating keyframes preserves both currentTime and the 700 ms deadline.
      const current = before ?? getComputedStyle(node);
      const sampled = current.transform.match(/^matrix\(([^)]+)\)$/)?.[1].split(",").map(Number);
      if (sampled?.length === 6) {
         sampled[4] += dx;
         sampled[5] += dy;
      }
      const frame = { transform: sampled?.length === 6 ? `matrix(${sampled.join(",")})` : current.transform,
         boxShadow: current.boxShadow };
      effect.setKeyframes([
         { ...frame, offset: 0 },
         { ...frame, offset: progress },
         { offset: 1, transform: endpoint, boxShadow: "0 2px 5px #071f294d" }
      ]);
      flight.endpoint = endpoint;
   }

   function rendered() {
      const felt = foolBoard.querySelector(".fool-felt");
      if (!felt || !shown() || reduced?.matches) {
         const landing = Boolean(deferred);
         cancel();
         if (landing && typeof renderFoolView === "function") {
            renderFoolView();
         }
         return;
      }
      if (typeof ResizeObserver === "function" && observed !== felt) {
         observer?.disconnect();
         observed = felt;
         const rect = felt.getBoundingClientRect();
         size = [rect.width, rect.height];
         observer = new ResizeObserver(entries => {
            if (entries[0]?.target !== observed || !size) {
               return;
            }
            const rect = entries[0].target.getBoundingClientRect();
            if (rect && (Math.abs(rect.width - size[0]) > 1 || Math.abs(rect.height - size[1]) > 1)) {
               settle();
            }
         });
         observer.observe(felt);
      }
      if (!pending && !flights.size) {
         return;
      }
      if (!layer) {
         layer = document.createElement("div");
         layer.className = "fool-flight-layer";
         layer.setAttribute("aria-hidden", "true");
      }
      felt.append(layer);
      if (typeof foolCard === "function") {
         const outgoingPiles = new Set([...flights].map(flight => flight.outgoing).filter(Boolean));
         for (const outgoing of outgoingPiles) {
            for (const [card, target] of outgoing.targets) {
               const localized = foolCard(card, false);
               target.replaceChildren(...localized.childNodes);
               target.setAttribute("aria-label", localized.getAttribute("aria-label"));
            }
         }
      }
      for (const flight of flights) {
         const target = landingTarget(flight);
         hide(target);
         if (target) {
            flight.node.replaceChildren(...[...target.childNodes].map(node => node.cloneNode(true)));
            retarget(flight, target, felt);
         }
      }
      if (!pending) {
         return;
      }
      const flight = pending;
      pending = undefined;
      const target = resting(flight.card);
      if (!target) {
         cancel();
         return;
      }
      const feltRect = felt.getBoundingClientRect();
      const destination = target.getBoundingClientRect();
      const node = target.cloneNode(true);
      node.className = "fool-card fool-flight-card";
      node.removeAttribute("data-latest");
      node.removeAttribute("data-card");
      node.removeAttribute("data-fool-flight-hidden");
      node.style.visibility = "";
      node.style.left = destination.left - feltRect.left + "px";
      node.style.top = destination.top - feltRect.top + "px";
      node.style.width = destination.width + "px";
      node.style.height = destination.height + "px";
      node.style.zIndex = String(Date.now());
      layer.append(node);
      flight.node = node;
      flights.add(flight);
      hide(target);
      const dx = flight.mine ? flight.origin.left - destination.left
         : feltRect.left + feltRect.width / 2 - destination.left - destination.width / 2;
      const dy = flight.mine ? flight.origin.top - destination.top
         : feltRect.top - destination.height - destination.top;
      const tilt = flight.mine ? -9 : 9;
      flight.animation = node.animate([
         { offset: 0, transform: `translate(${dx}px, ${dy}px) rotate(0deg) scale(1)`, boxShadow: "0 2px 4px #071f294d" },
         { offset: .25, transform: `translate(${dx * .56}px, ${dy * .56 - 20}px) rotate(${tilt}deg) scale(1.08)`, boxShadow: "0 18px 22px #071f2966" },
         { offset: .7, transform: `translate(${dx * .08}px, ${dy * .08 - 12}px) rotate(${tilt * .4}deg) scale(1.04)`, boxShadow: "0 10px 15px #071f2959" },
         { offset: 1, transform: "translate(0, 0) rotate(0deg) scale(1)", boxShadow: "0 2px 5px #071f294d" }
      ], { duration: 700, easing: "cubic-bezier(.2,.65,.25,1)", fill: "forwards" });
      flight.endpoint = "matrix(1,0,0,1,0,0)";
      flight.animation.finished.then(() => finish(flight), () => {});
   }

   document.addEventListener("visibilitychange", settle);
   if (typeof addEventListener === "function") {
      addEventListener("resize", settle);
   }
   reduced?.addEventListener?.("change", settle);
   return { prepare, beforeRender, rendered, table, cancel, get landing() { return Boolean(deferred); } };
})();
