"use strict";

const foolPanel = document.querySelector("#fool-panel");
const foolHeading = document.querySelector("#fool-heading");
const foolStatus = document.querySelector("#fool-status");
const foolAnnouncement = document.querySelector("#fool-announcement");
const foolPlayers = document.querySelector("#fool-players");
const foolToggle = document.querySelector("#fool-toggle");
const foolBoard = document.querySelector("#fool-board");
const foolControls = document.querySelector("#fool-controls");
const foolActions = document.querySelector("#fool-actions");
const foolFeedback = document.querySelector("#fool-feedback");
const foolSuits = { C: "♣", D: "♦", H: "♥", S: "♠" };
const foolRanks = ["6", "7", "8", "9", "10", "J", "Q", "K", "A"];
let foolError;
let foolView;
let pendingFoolRequest;
let foolTimer;
let foolSyncPending = false;
let foolFolded = false;
let foolAnnouncedTurn;
let foolAnnouncedNotice;

document.addEventListener("languagechange", renderFoolView);
document.addEventListener("identitychange", renderFoolView);

function foolText(key, params) {
   return ui.t("fool." + key, params);
}

foolToggle.addEventListener("click", () => {
   foolFolded = !foolFolded;
   renderFoolView();
});

function clearFoolView() {
   if (typeof foolMotion !== "undefined") foolMotion.cancel();
   clearTimeout(foolTimer);
   pendingFoolRequest = undefined;
   foolSyncPending = false;
   foolView = undefined;
   foolFolded = false;
   foolError = undefined;
   foolAnnouncedTurn = undefined;
   foolAnnouncedNotice = undefined;
   foolAnnouncement.textContent = "";
   renderFoolView();
}

function disconnectFoolView() {
   if (connectionReplaced || !foolView?.game || foolView.game.phase === "finished") {
      clearFoolView();
      return;
   }
   if (typeof foolMotion !== "undefined") foolMotion.cancel();
   clearTimeout(foolTimer);
   pendingFoolRequest = undefined;
   foolSyncPending = false;
   foolError = undefined;
   renderFoolView();
}

function handleFoolEvent(event) {
   if (connectionReplaced || (event.type !== "fool-error" && event.type !== "fool-view")
       || event.id !== activeConversation?.id) {
      return;
   }
   if (event.requestId === pendingFoolRequest) {
      clearTimeout(foolTimer);
      pendingFoolRequest = undefined;
   }
   if (event.data && foolView && event.data.revision < foolView.revision) {
      updateFoolControls();
      return;
   }
   if (event.data) {
      if (typeof foolMotion !== "undefined") foolMotion.prepare(foolView, event.data, event);
      if (foolView?.gameId !== event.data.gameId) {
         foolFolded = false;
      }
      foolView = { ...event.data, conversationId: event.id };
      foolSyncPending = false;
   }
   foolError = event.type === "fool-error" ? { code: event.code, message: event.message } : undefined;
   renderFoolView();
}

function updateFoolControls() {
   const disabled = !privateReady || exitPending || Boolean(pendingFoolRequest) || foolSyncPending;
   if (disabled && foolControls.contains(document.activeElement)) {
      foolHeading.focus({ preventScroll: true });
   }
   foolControls.disabled = disabled;
}

function sendFoolCommand(action, card) {
   if (!client.connected || !activeConversation || foolView?.conversationId !== activeConversation.id
       || foolControls.disabled) {
      return;
   }
   const requestId = ui.uuid();
   const { gameId, revision, offerId } = foolView;
   try {
      client.publish({
         destination: `/app/conversations/${activeConversation.id}/fool/${action}`,
         headers: { "content-type": "application/json" },
         body: JSON.stringify({ requestId, gameId, revision, offerId, card })
      });
   } catch {
      foolError = { key: "connection" };
      renderFoolFeedback();
      return;
   }
   pendingFoolRequest = requestId;
   foolError = undefined;
   renderFoolFeedback();
   updateFoolControls();
   foolTimer = setTimeout(() => {
      pendingFoolRequest = undefined;
      foolSyncPending = true;
      if (typeof foolMotion !== "undefined") foolMotion.cancel();
      renderFoolView();
      requestConversationSync("conversation.checkGame");
   }, 8000);
}

function foolElement(tag, className, text) {
   const node = document.createElement(tag);
   node.className = className;
   if (text !== undefined) {
      node.textContent = text;
   }
   return node;
}

function foolAction(label, action, primary = false, container = foolActions) {
   const button = conversationButton(foolText(label), () => sendFoolCommand(action));
   button.className = primary ? "primary" : "secondary";
   button.dataset.foolAction = action;
   container.append(button);
   return button;
}

function foolRankGlyph(rank) {
   return Number.isNaN(Number(rank)) ? foolText("face." + rank) : rank;
}

function foolCardName(card) {
   return foolText("card." + card.slice(-1), { rank: foolText("rank." + card.slice(0, -1)) });
}

function foolInlineCard(card) {
   const node = foolElement("span", "", foolRankGlyph(card.slice(0, -1)) + foolSuits[card.slice(-1)]);
   node.setAttribute("role", "img");
   node.setAttribute("aria-label", foolCardName(card));
   return node;
}

function foolCardCount(n) {
   const form = new Intl.PluralRules(ui.lang).select(n);
   return foolText("cards." + (form === "other" ? "many" : form), { n });
}

function renderFoolFeedback() {
   foolFeedback.textContent = !foolError ? "" : foolError.key ? foolText(foolError.key)
      : ui.error(foolError.code, foolError.message);
}

function foolCard(card, hand, playable) {
   const rank = card.slice(0, -1);
   const suit = card.slice(-1);
   const node = foolElement(hand ? "button" : "span", "fool-card");
   node.dataset.suit = suit;
   node.dataset.card = card;
   node.setAttribute("aria-label", foolCardName(card));
   if (hand) {
      node.type = "button";
      node.disabled = !playable;
      node.dataset.foolAction = card;
      node.addEventListener("click", () => sendFoolCommand("play", card));
   } else {
      node.setAttribute("role", "img");
   }
   node.append(foolRankGlyph(rank), foolElement("span", "fool-pip", foolSuits[suit]));
   return node;
}

function foolStock(game) {
   const stock = foolElement("div", "fool-stock");
   if (game.stockCount > 0) {
      const cards = foolElement("div", "fool-stock-cards");
      cards.setAttribute("role", "group");
      cards.setAttribute("aria-label", foolText("indicator"));
      cards.append(foolCard(game.indicator, false));
      if (game.stockCount > 1) {
         const back = foolElement("span", "fool-card-back");
         back.setAttribute("aria-hidden", "true");
         cards.append(back);
      }
      stock.append(cards);
   }
   stock.append(foolElement("span", "fool-stock-count", foolText("stock", { n: game.stockCount })));
   return stock;
}

function foolPlayedPile(pairs) {
   const pile = foolElement("div", "fool-played-pile");
   const count = pairs.reduce((total, pair) => total + (pair.cover ? 2 : 1), 0);
   let index = 0;
   for (const { attack, cover } of pairs) {
      const pair = foolElement("div", "fool-pair");
      pair.setAttribute("role", "group");
      pair.setAttribute("aria-label", foolText(cover ? "pair" : "uncovered"));
      for (const card of [attack, cover].filter(Boolean)) {
         const node = foolCard(card, false);
         const seed = foolRanks.indexOf(card.slice(0, -1)) * 4
            + Object.keys(foolSuits).indexOf(card.slice(-1)) + index * 7;
         node.style.setProperty("--pile-x", ((seed * 13 % 19) - 9) / 10 + "rem");
         node.style.setProperty("--pile-y", ((seed * 5 % 13) - 6) / 10 + "rem");
         node.style.setProperty("--pile-rotation", ((seed * 11 % 25) - 12) + "deg");
         node.style.setProperty("--pile-layer", String(index + 1));
         if (++index === count) {
            node.dataset.latest = "true";
         }
         pair.append(node);
      }
      pile.append(pair);
   }
   return pile;
}

function renderFoolView() {
   if (typeof foolMotion !== "undefined") foolMotion.beforeRender();
   renderFoolFeedback();
   const visible = activeConversation && foolView?.conversationId === activeConversation.id;
   const game = visible ? foolView.game : null;
   const playing = Boolean(game && (game.phase !== "finished"
      || (typeof foolMotion !== "undefined" && foolMotion.landing)));
   const focused = document.activeElement;
   const focus = focused?.dataset.foolAction;
   if (!visible && foolPanel.contains(focused)) {
      privateViewButton.focus();
   } else if (visible && !playing && focused === foolToggle) {
      foolHeading.focus();
   }
   foolPanel.hidden = !visible;
   foolPlayers.hidden = !playing || !foolFolded;
   foolPlayers.replaceChildren();
   foolBoard.hidden = !playing || foolFolded;
   foolToggle.hidden = !playing;
   foolToggle.textContent = foolText(foolFolded ? "show" : "hide");
   foolToggle.setAttribute("aria-expanded", String(!foolFolded));
   privateView.classList.toggle("playing-fool", playing && !foolFolded);
   foolBoard.replaceChildren();
   foolActions.replaceChildren();
   if (!visible) {
      foolStatus.textContent = "";
      foolAnnouncement.textContent = "";
      if (typeof foolMotion !== "undefined") foolMotion.cancel();
      return;
   }
   const peer = ui.name(activeConversation.label);
   let status;
   if (playing) {
      foolHeading.textContent = foolText("bout", { bout: game.bout });
      status = renderFoolGame(game, peer);
   } else {
      foolHeading.textContent = foolText("title");
      status = renderFoolOffer(game?.result, peer);
   }
   if (game?.boutEnd) {
      const end = game.boutEnd;
      const myDefense = end.defender === foolView.seat;
      const player = myDefense ? foolText("you") : peer;
      const pickupKey = myDefense ? "youPicked" : "picked";
      const attack = foolCardName(end.lastPair.attack);
      const summary = end.pickup
         ? foolText(pickupKey + (end.cardCount === 1 ? "One" : "Many"),
            { player, card: attack, cards: foolCardCount(end.cardCount) })
         : foolText("covered", { player, attack, cover: foolCardName(end.lastPair.cover) });
      status = summary + " " + status;
   }
   if (foolStatus.textContent !== status) {
      foolStatus.textContent = status;
   }
   renderFoolAnnouncement(game, status);
   updateFoolControls();
   if (focus) {
      const target = [...foolControls.querySelectorAll("button:enabled")].find(b => b.dataset.foolAction === focus);
      (target ?? foolHeading).focus({ preventScroll: true });
   }
   if (typeof foolMotion !== "undefined") foolMotion.rendered();
}

function renderFoolAnnouncement(game, status) {
   if (game && game.phase !== "finished") {
      const turn = foolView.gameId + ":" + game.actor;
      if (foolAnnouncedTurn !== turn) {
         foolAnnouncement.textContent = foolText(game.actor === foolView.seat ? "yourTurn" : "theirTurn");
         foolAnnouncement.setAttribute("lang", ui.lang);
         foolAnnouncedTurn = turn;
      } else if (foolAnnouncement.getAttribute("lang") !== ui.lang) {
         // Remove the previous-language event without announcing the same turn again.
         if (foolAnnouncement.textContent) {
            foolAnnouncement.textContent = "";
         }
         foolAnnouncement.setAttribute("lang", ui.lang);
      }
      foolAnnouncedNotice = undefined;
   } else {
      foolAnnouncedTurn = undefined;
      if (foolAnnouncedNotice !== status) {
         foolAnnouncement.textContent = status;
         foolAnnouncement.setAttribute("lang", ui.lang);
         foolAnnouncedNotice = status;
      }
   }
}

function renderFoolOffer(result, peer) {
   const status = [];
   if (result) {
      if (result.reason === "draw") {
         status.push(foolText("draw"));
      } else {
         const mine = result.winner === foolView.seat;
         const player = mine ? foolText("you") : peer;
         const self = ui.name(ownLabel ?? "");
         status.push(foolText(result.reason === "resign" ? "resigned" : "won", {
            player, winner: mine ? self : peer, loser: mine ? peer : self,
            winnerClause: ui.resultClause("win", mine ? self : peer,
               mine ? ownParticipantId : activeConversation.participantId),
            loserClause: ui.resultClause(result.reason === "resign" ? "resign" : "lose",
               mine ? peer : self, mine ? activeConversation.participantId : ownParticipantId)
         }));
      }
   }
   if (foolView.offerId) {
      if (foolView.offerFrom === foolView.seat) {
         status.push(foolText("waiting", { peer }));
         foolAction("withdraw", "withdraw");
      } else {
         status.push(foolText("invited", { peer }));
         foolAction("accept", "accept", true);
         foolAction("decline", "decline");
      }
   } else {
      if (!foolView.peerOnline) {
         status.push(foolText("offline", { peer }), foolText("bothOnline"));
      }
      foolAction(result ? "again" : "play", "offer", true).disabled = !foolView.peerOnline;
   }
   return status.join(" ");
}

function renderFoolGame(game, peer) {
   const mine = game.actor === foolView.seat;
   const hasPlay = game.legalCards.length > 0;
   const myInstruction = {
      lead: "lead",
      defend: hasPlay ? "defend" : "cannotDefend",
      add: hasPlay ? "add" : "finish",
      taking: hasPlay ? "taking" : "finishPickup"
   };
   const status = [];
   const lastPair = game.table.at(-1);
   if (lastPair) {
      status.push(foolText(lastPair.cover ? "latestCover" : "latestAttack", {
         attack: foolCardName(lastPair.attack), cover: lastPair.cover && foolCardName(lastPair.cover)
      }));
   }
   if (!foolView.peerOnline) {
      status.push(foolText("offline", { peer }));
   }
   if (game.phase !== "finished") {
      status.push(foolText(mine ? myInstruction[game.phase] : "peer." + game.phase, { peer }));
   }
   if (foolFolded) {
      renderFoolPlayers(game, peer);
      if (game.phase === "finished") {
         return renderFoolOffer(game.result, peer);
      }
      foolAction("resign", "resign");
      return status.join(" ");
   }
   const felt = foolElement("div", "fool-felt");
   const meta = foolElement("div", "fool-meta");
   meta.append(foolElement("span", "", foolText("attacks", { count: game.table.length, cap: game.cap })));
   const table = foolElement("div", "fool-table");
   table.setAttribute("role", "group");
   table.setAttribute("aria-label", foolText("table"));
   table.append(foolStock(game));
   const played = typeof foolMotion === "undefined" ? game.table : foolMotion.table(game);
   if (played.length) {
      table.append(foolPlayedPile(played));
   }
   const suit = foolSuits[game.trump] + " " + foolText("suit." + game.trump);
   const stats = foolElement("p", "fool-stats", foolText("trump", { suit }));
   stats.append(" · " + foolText("discard", { n: game.discardCount }));
   felt.append(meta, table, stats);
   if (game.bout === 1) {
      const reveal = foolElement("p", "fool-stats");
      if (game.openerCard) {
         const label = game.firstAttacker === foolView.seat ? foolText("myReveal") : foolText("reveal", { opener: peer });
         reveal.append(label + " ", foolInlineCard(game.openerCard), ".");
      } else {
         reveal.textContent = foolText("random");
      }
      felt.append(reveal);
   }
   const hand = foolElement("div", "fool-hand");
   const order = card => Object.keys(foolSuits).indexOf(card.slice(-1)) * 9 + foolRanks.indexOf(card.slice(0, -1));
   for (const card of [...game.hand].sort((left, right) => order(left) - order(right))) {
      hand.append(foolCard(card, true, game.legalCards.includes(card)));
   }
   const opponent = renderFoolPlayer(game, peer, 1 - foolView.seat);
   const self = renderFoolPlayer(game, peer, foolView.seat);
   hand.setAttribute("role", "group");
   hand.setAttribute("aria-label", foolText("hand"));
   self.append(hand);
   foolBoard.append(opponent, felt, self);
   if (game.phase === "finished") {
      return renderFoolOffer(game.result, peer);
   }
   if (mine && game.phase === "defend") {
      const actions = foolElement("div", "fool-player-actions");
      self.querySelector(".fool-player-status").append(actions);
      foolAction("take", "take", true, actions);
   } else if (mine && (game.phase === "add" || game.phase === "taking")) {
      const actions = foolElement("div", "fool-player-actions");
      self.querySelector(".fool-player-status").append(actions);
      foolAction(game.phase === "taking" ? "stopAdding" : "done", "done", true, actions);
   }
   foolAction("resign", "resign");
   return status.join(" ");
}

function renderFoolPlayers(game, peer) {
   for (const seat of [1 - foolView.seat, foolView.seat]) {
      foolPlayers.append(renderFoolPlayer(game, peer, seat));
   }
}

function renderFoolPlayer(game, peer, seat) {
   const mine = seat === foolView.seat;
   const active = game.phase !== "finished" && seat === game.actor;
   const offline = mine ? !client.connected || connectionReplaced : !foolView.peerOnline;
   const area = foolElement("section", "fool-player-area " + (mine ? "fool-player-self" : "fool-player-opponent"));
   area.classList.toggle("fool-player-active", active);
   area.classList.toggle("fool-player-disconnected", offline);
   const heading = foolElement("div", "fool-player-heading");
   const name = mine ? ui.name(ownLabel ?? "") : peer;
   heading.append(foolElement("strong", "fool-player-name", foolText(mine ? "self" : "opponent", { name })));
   const meta = foolElement("div", "fool-player-meta");
   const role = foolText(seat === game.attacker ? "attacker" : "defender");
   const count = foolCardCount(mine ? game.hand.length : game.opponentCount);
   if (mine) {
      meta.textContent = role + " · " + count;
   } else {
      const backs = foolElement("span", "fool-opponent-hand");
      backs.setAttribute("role", "img");
      backs.setAttribute("aria-label", count);
      for (let i = 0; i < game.opponentCount; i++) {
         const back = foolElement("span", "fool-mini-card-back");
         back.setAttribute("aria-hidden", "true");
         backs.append(back);
      }
      meta.append(foolElement("span", "", role + ":"), backs);
   }
   const status = foolElement("div", "fool-player-status");
   const state = game.phase === "finished" ? "gameOver" : active ? mine ? "yourTurn" : "theirTurn" : "waitingTurn";
   status.append(foolElement("strong", "fool-player-turn", foolText(state)));
   if (offline) {
      status.append(foolElement("span", "fool-player-offline", foolText("playerOffline")));
   }
   area.append(heading, meta, status);
   return area;
}
