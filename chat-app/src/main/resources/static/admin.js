(() => {
   "use strict";

   const translations = {
      en: {
         title: "Administration", language: "Language", signIn: "Sign in", signOut: "Sign out",
         loginHint: "Use your administrator password to view the server overview.", username: "Username", password: "Password",
         overview: "Server overview", scope: "Current status and counts", serverStatus: "Server status",
         onlineParticipants: "Online Participants", openConversations: "Open Conversations", unfinishedGames: "Unfinished Games",
         uptime: "Server uptime", refresh: "Refresh", notRefreshed: "Not refreshed yet", running: "Running",
         countHint: "Open Conversations include those with offline members. The unfinished count excludes finished Games.",
         totals: "Activity totals", totalGames: "Games played (total)", totalInvitationsSent: "Conversation invitations sent",
         totalInvitationsAccepted: "Conversation invitations accepted", countingSince: "Counting since: ",
         totalsHint: "Finished and unfinished Games are included. Totals cover activity since the date above.",
         serverUpdate: "Activity totals are unavailable. Restart the server with the latest application, then refresh.",
         backToChat: "Back to chat", sessionHint: "Sign-in expires after 30 minutes of inactivity.",
         connecting: "Connecting…", signingIn: "Signing in…", refreshing: "Refreshing…", signingOut: "Signing out…",
         disabled: "Administration is disabled. Configure an initial password on the server to enable it.",
         expired: "Your sign-in has expired or the server restarted. Please sign in again.", signedOut: "You have signed out.",
         invalid: "The username or password is incorrect.", rateLimited: "Too many sign-in attempts. Please wait five minutes and try again.",
         csrf: "Your security token changed. Please try again.", network: "Could not reach the server. Please try again.",
         unexpected: "The request could not be completed. Please try again.", retry: "Try again", refreshedAt: "Last refreshed: ",
         days: "d", hours: "h", minutes: "m", seconds: "s"
      },
      ru: {
         title: "Администрирование", language: "Язык", signIn: "Войти", signOut: "Выйти",
         loginHint: "Введите пароль администратора, чтобы посмотреть сводку сервера.", username: "Имя пользователя", password: "Пароль",
         overview: "Сводка сервера", scope: "Текущее состояние и количество", serverStatus: "Состояние сервера",
         onlineParticipants: "Участники в сети", openConversations: "Открытые беседы", unfinishedGames: "Незавершённые игры",
         uptime: "Время работы сервера", refresh: "Обновить", notRefreshed: "Данные ещё не обновлены", running: "Работает",
         countHint: "Учитываются и беседы с участниками не в сети. Счётчик незавершённых игр не включает завершённые.",
         totals: "Итоги активности", totalGames: "Всего начатых игр", totalInvitationsSent: "Приглашений в беседу отправлено",
         totalInvitationsAccepted: "Приглашений в беседу принято", countingSince: "Учёт с: ",
         totalsHint: "Учитываются завершённые и незавершённые игры. Итоги охватывают действия с указанной выше даты.",
         serverUpdate: "Итоги активности недоступны. Перезапустите сервер с последней версией приложения и обновите данные.",
         backToChat: "Вернуться в чат", sessionHint: "Вход действует до 30 минут бездействия.",
         connecting: "Подключение…", signingIn: "Вход…", refreshing: "Обновление…", signingOut: "Выход…",
         disabled: "Администрирование отключено. Чтобы включить его, задайте начальный пароль на сервере.",
         expired: "Время входа истекло или сервер был перезапущен. Войдите снова.", signedOut: "Вы вышли.",
         invalid: "Неверное имя пользователя или пароль.", rateLimited: "Слишком много попыток входа. Подождите пять минут и повторите попытку.",
         csrf: "Защитный токен изменился. Повторите попытку.", network: "Не удалось связаться с сервером. Повторите попытку.",
         unexpected: "Не удалось выполнить запрос. Повторите попытку.", retry: "Повторить", refreshedAt: "Обновлено: ",
         days: "д", hours: "ч", minutes: "мин", seconds: "с"
      }
   };
   const byId = id => document.getElementById(id);
   let language = "en";
   try { language = localStorage.getItem("localchat.admin.language") === "ru" ? "ru" : "en"; } catch (_) { /* Storage is optional. */ }
   let session = { authenticated: false, enabled: false, csrfToken: null };
   let snapshot = null;
   let busy = false;
   let noticeKey = "connecting";
   let errorKey = "";
   let retryVisible = false;
   const text = key => translations[language][key] || "";

   function validCount(value) {
      return typeof value === "number" && Number.isFinite(value) && value >= 0;
   }

   function count(value) {
      return validCount(value) ? new Intl.NumberFormat(language).format(value) : "—";
   }

   function snapshotDate(value) {
      if (typeof value !== "string" || value.trim() === "") return null;
      const date = new Date(value);
      return Number.isFinite(date.getTime()) ? date : null;
   }

   function totalsAvailable() {
      return snapshot && ["totalGames", "totalInvitationsSent", "totalInvitationsAccepted"]
         .every(key => validCount(snapshot[key])) && snapshotDate(snapshot.totalsSince);
   }

   function duration(seconds) {
      let remaining = Math.max(0, Math.floor(Number(seconds) || 0));
      return [[86400, "days"], [3600, "hours"], [60, "minutes"], [1, "seconds"]].flatMap(([size, key]) => {
         const value = Math.floor(remaining / size);
         remaining %= size;
         return value || size === 1 ? [`${value} ${text(key)}`] : [];
      }).join(" ");
   }

   function blurLoginFocus() {
      if (byId("login-form").contains(document.activeElement)) document.activeElement.blur();
   }

   function render() {
      document.documentElement.lang = language;
      document.title = `${text("title")} · Local Chat`;
      byId("language").value = language;
      document.querySelectorAll("[data-text]").forEach(node => { node.textContent = text(node.dataset.text); });
      byId("notice").textContent = text(noticeKey || (session.authenticated && snapshot && !totalsAvailable() ? "serverUpdate" : ""));
      byId("error").textContent = text(errorKey);
      byId("retry").hidden = !retryVisible;
      byId("retry").disabled = busy;
      const loginHidden = !session.enabled || session.authenticated;
      const hidingFocusedLogin = loginHidden && byId("login-form").contains(document.activeElement);
      if (hidingFocusedLogin) blurLoginFocus();
      byId("login-panel").hidden = loginHidden;
      byId("login-panel").inert = loginHidden || busy;
      byId("overview-panel").hidden = !session.authenticated;
      ["username", "password", "login"].forEach(id => { byId(id).disabled = busy || loginHidden; });
      ["refresh", "logout"].forEach(id => { byId(id).disabled = busy || !session.authenticated; });
      if (hidingFocusedLogin && session.authenticated) byId("overview-title").focus();
      byId("login-form").setAttribute("aria-busy", String(busy));
      byId("overview-panel").setAttribute("aria-busy", String(busy));
      byId("server-status").textContent = snapshot ? text("running") : "—";
      [["online-participants", "onlineParticipants"], ["open-conversations", "openConversations"], ["unfinished-games", "unfinishedGames"],
         ["total-games", "totalGames"], ["total-invitations-sent", "totalInvitationsSent"],
         ["total-invitations-accepted", "totalInvitationsAccepted"]].forEach(([id, key]) => {
         byId(id).textContent = snapshot ? count(snapshot[key]) : "—";
      });
      byId("uptime").textContent = snapshot && validCount(snapshot.uptimeSeconds) ? duration(snapshot.uptimeSeconds) : "—";
      const since = snapshot && snapshotDate(snapshot.totalsSince);
      byId("totals-since").textContent = since
         ? text("countingSince") + new Intl.DateTimeFormat(language, { dateStyle: "medium", timeStyle: "medium" }).format(since)
         : "—";
      const refreshed = snapshot && snapshotDate(snapshot.refreshedAt);
      byId("refreshed").textContent = refreshed
         ? text("refreshedAt") + new Intl.DateTimeFormat(language, { dateStyle: "medium", timeStyle: "medium" }).format(refreshed)
         : text("notRefreshed");
   }

   async function request(path, body) {
      let response;
      try {
         response = await fetch(`/api/admin/${path}`, {
            method: body === undefined ? "GET" : "POST", credentials: "same-origin", cache: "no-store",
            headers: body === undefined ? { Accept: "application/json" } : {
               Accept: "application/json", "Content-Type": "application/json", "X-Admin-CSRF": session.csrfToken || ""
            },
            ...(body === undefined ? {} : { body: JSON.stringify(body) })
         });
      } catch (_) { throw { key: "network" }; }
      let result;
      try { result = await response.json(); } catch (_) { throw { key: "unexpected", status: response.status }; }
      if (!response.ok) {
         const keys = { invalid_credentials: "invalid", authentication_required: "expired", admin_disabled: "disabled", csrf_rejected: "csrf", rate_limited: "rateLimited" };
         throw { key: keys[result.error] || "unexpected", status: response.status };
      }
      return result;
   }

   async function recover(error) {
      errorKey = error.key || "unexpected";
      if (error.key === "expired" || error.status === 503) {
         session = { authenticated: false, enabled: error.status !== 503, csrfToken: null };
         snapshot = null;
         byId("password").value = "";
      }
      if (error.key === "expired" || error.key === "csrf") {
         try { session = await request("session"); } catch (_) { retryVisible = true; }
         if (!session.authenticated) {
            snapshot = null;
            byId("password").value = "";
         }
      }
      if (error.key === "network" || error.key === "unexpected") retryVisible = true;
   }

   async function refresh() {
      snapshot = await request("overview");
   }

   async function initialize() {
      if (busy) return;
      busy = true; retryVisible = false; errorKey = ""; noticeKey = "connecting"; render();
      try {
         session = await request("session");
         noticeKey = session.enabled ? "" : "disabled";
         if (session.authenticated) await refresh();
      } catch (error) { noticeKey = ""; await recover(error); retryVisible = true; }
      finally { busy = false; render(); }
   }

   byId("language").addEventListener("change", event => {
      language = event.target.value === "ru" ? "ru" : "en";
      try { localStorage.setItem("localchat.admin.language", language); } catch (_) { /* Storage is optional. */ }
      render();
   });
   byId("login-form").addEventListener("submit", async event => {
      event.preventDefault();
      if (busy || !session.enabled || session.authenticated) return;
      const password = byId("password").value;
      blurLoginFocus();
      byId("password").value = "";
      busy = true; errorKey = ""; noticeKey = "signingIn"; retryVisible = false; render();
      try {
         session = await request("login", { username: "admin", password });
         await refresh();
      } catch (error) { await recover(error); }
      finally {
         busy = false; noticeKey = ""; render();
         if (session.authenticated) byId("overview-title").focus();
         else if (session.enabled) byId("password").focus();
      }
   });
   byId("refresh").addEventListener("click", async () => {
      if (busy) return;
      busy = true; errorKey = ""; noticeKey = "refreshing"; retryVisible = false; render();
      try { await refresh(); } catch (error) { await recover(error); }
      finally { busy = false; noticeKey = ""; render(); }
   });
   byId("logout").addEventListener("click", async () => {
      if (busy) return;
      busy = true; errorKey = ""; noticeKey = "signingOut"; retryVisible = false; render();
      try {
         session = await request("logout", {});
         snapshot = null;
         byId("password").value = "";
         noticeKey = "signedOut";
      } catch (error) { noticeKey = ""; await recover(error); }
      finally { busy = false; render(); if (!session.authenticated && session.enabled) byId("password").focus(); }
   });
   byId("retry").addEventListener("click", initialize);
   render();
   initialize();
})();
