package dev.localchat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Exercises the real administration filter, MVC routes, credentials, and public chat boundary together. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
   properties = {"chat.conversations.database=:memory:", "chat.admin.initial-password-file="})
class AdminIntegrationTest
{
   private static final JsonMapper JSON = JsonMapper.builder().build();

   @Autowired
   WebApplicationContext context;

   @Autowired
   AdminFilter filter;

   @Autowired
   ConversationStore store;

   private MockMvc mvc;
   private String password;

   @BeforeEach
   void prepare() throws Exception
   {
      // Generate a disposable credential for each test; no deployment credential enters source or output.
      password = UUID.randomUUID().toString();
      AdminCredentials.reset(store, password.toCharArray());
      mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filter).build();
   }

   @Test
   void exposesLoginButProtectsAdministrationWithoutChangingPublicChat() throws Exception
   {
      String html = mvc.perform(read("/admin")).andExpect(status().isOk())
         .andExpect(header().string("Cache-Control", "no-store"))
         .andExpect(header().string("X-Frame-Options", "DENY"))
         .andReturn().getResponse().getContentAsString();
      // Before JavaScript resolves authentication, hidden credentials must not invite autofill or focus.
      assertThat(html).contains(
         "id=\"login-panel\" class=\"panel\" aria-labelledby=\"login-title\" hidden inert",
         "id=\"username\" name=\"username\" value=\"admin\" autocomplete=\"username\" readonly disabled",
         "id=\"password\" name=\"password\" type=\"password\" autocomplete=\"current-password\" required disabled",
         "id=\"login\" type=\"submit\" data-text=\"signIn\" disabled");
      mvc.perform(read("/admin.html")).andExpect(status().isOk());
      mvc.perform(read("/admin.js")).andExpect(status().isOk());
      mvc.perform(read("/admin.css")).andExpect(status().isOk());
      mvc.perform(read("/api/admin/overview")).andExpect(status().isUnauthorized())
         .andExpect(jsonPath("$.error").value("authentication_required"));
      mvc.perform(read("/admin/protected")).andExpect(status().is3xxRedirection())
         .andExpect(header().string("Location", "/admin"));
      mvc.perform(read("/api/rooms")).andExpect(status().isOk())
         .andExpect(jsonPath("$[0].id").value("general"));
      mvc.perform(read("/index.html")).andExpect(status().isOk());
      mvc.perform(read("/ws")).andExpect(handler().handlerType(WebSocketHttpRequestHandler.class))
         .andExpect(status().isBadRequest());
   }

   @Test
   void rejectsWrongCredentialsAndRequiresCsrfForLoginAndLogout() throws Exception
   {
      Browser anonymous = session();
      mvc.perform(write("/api/admin/login").cookie(anonymous.cookie()).content(credentials("admin", password)))
         .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("csrf_rejected"));
      mvc.perform(write("/api/admin/login").cookie(anonymous.cookie()).header("X-Admin-CSRF", "invalid")
         .content(credentials("admin", password))).andExpect(status().isForbidden());
      mvc.perform(loginRequest(anonymous, "Admin", password)).andExpect(status().isUnauthorized())
         .andExpect(jsonPath("$.error").value("invalid_credentials"));
      mvc.perform(loginRequest(anonymous, "admin", UUID.randomUUID().toString())).andExpect(status().isUnauthorized())
         .andExpect(jsonPath("$.error").value("invalid_credentials"));
      Browser authenticated = login(anonymous);
      mvc.perform(write("/api/admin/logout").cookie(authenticated.cookie()))
         .andExpect(status().isForbidden());
      mvc.perform(read("/api/admin/overview").cookie(authenticated.cookie())).andExpect(status().isOk());
   }

   @Test
   void rotatesSessionAndCsrfTokensAndKeepsConcurrentLogoutsIndependent() throws Exception
   {
      Browser anonymous = session();
      Browser first = login(anonymous);
      Browser second = login(session());
      assertThat(first.cookie().getValue()).isNotEqualTo(anonymous.cookie().getValue());
      assertThat(first.csrf()).isNotEqualTo(anonymous.csrf());
      mvc.perform(read("/api/admin/overview").cookie(anonymous.cookie())).andExpect(status().isUnauthorized());
      mvc.perform(read("/api/admin/overview").cookie(first.cookie())).andExpect(status().isOk())
         .andExpect(jsonPath("$.onlineParticipants").isNumber())
         .andExpect(jsonPath("$.openConversations").isNumber())
         .andExpect(jsonPath("$.unfinishedGames").isNumber())
         .andExpect(jsonPath("$.uptimeSeconds").isNumber())
         .andExpect(jsonPath("$.refreshedAt").isString());
      mvc.perform(write("/api/admin/logout").cookie(first.cookie()).header("X-Admin-CSRF", first.csrf()).content("{}"))
         .andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(false));
      mvc.perform(read("/api/admin/overview").cookie(first.cookie())).andExpect(status().isUnauthorized());
      mvc.perform(read("/api/admin/overview").cookie(second.cookie())).andExpect(status().isOk());
   }

   @Test
   void exposesCumulativeTotalsOnlyToAdministratorsAndRefreshDoesNotChangeThem() throws Exception
   {
      mvc.perform(read("/api/admin/overview")).andExpect(status().isUnauthorized())
         .andExpect(jsonPath("$.totalGames").doesNotExist())
         .andExpect(jsonPath("$.totalInvitationsSent").doesNotExist())
         .andExpect(jsonPath("$.totalInvitationsAccepted").doesNotExist())
         .andExpect(jsonPath("$.totalsSince").doesNotExist());
      Browser administrator = login(session());
      JsonNode before = JSON.readTree(mvc.perform(read("/api/admin/overview").cookie(administrator.cookie()))
         .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
      assertThat(Instant.parse(before.path("totalsSince").asString())).isBeforeOrEqualTo(Instant.now());
      store.transaction(() -> {
         store.invitationSent();
         store.invitationSent();
         store.invitationAccepted();
         store.gameStarted();
         return null;
      });

      for (int refresh = 0; refresh < 2; refresh++)
      {
         JsonNode after = JSON.readTree(mvc.perform(read("/api/admin/overview").cookie(administrator.cookie()))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.totalGames").isNumber())
            .andExpect(jsonPath("$.totalInvitationsSent").isNumber())
            .andExpect(jsonPath("$.totalInvitationsAccepted").isNumber())
            .andExpect(jsonPath("$.totalsSince").isString())
            .andReturn().getResponse().getContentAsString());
         assertThat(after.path("totalGames").asLong()).isEqualTo(before.path("totalGames").asLong() + 1);
         assertThat(after.path("totalInvitationsSent").asLong()).isEqualTo(before.path("totalInvitationsSent").asLong() + 2);
         assertThat(after.path("totalInvitationsAccepted").asLong()).isEqualTo(before.path("totalInvitationsAccepted").asLong() + 1);
         assertThat(after.path("totalsSince")).isEqualTo(before.path("totalsSince"));
         assertThat(after.path("onlineParticipants")).isEqualTo(before.path("onlineParticipants"));
         assertThat(after.path("openConversations")).isEqualTo(before.path("openConversations"));
         assertThat(after.path("unfinishedGames")).isEqualTo(before.path("unfinishedGames"));
      }
   }

   @Test
   void passwordResetInvalidatesEveryExistingBrowserLogin() throws Exception
   {
      Browser first = login(session());
      Browser second = login(session());
      AdminCredentials.reset(store, UUID.randomUUID().toString().toCharArray());
      mvc.perform(read("/api/admin/overview").cookie(first.cookie())).andExpect(status().isUnauthorized());
      mvc.perform(read("/api/admin/overview").cookie(second.cookie())).andExpect(status().isUnauthorized());
   }

   @Test
   void rejectsCrossOriginRequestsEvenWithValidTokens() throws Exception
   {
      Browser anonymous = session();
      mvc.perform(loginRequest(anonymous, "admin", password).header("Origin", "https://other.example"))
         .andExpect(status().isForbidden());
      mvc.perform(loginRequest(anonymous, "admin", password).header("Sec-Fetch-Site", "same-site"))
         .andExpect(status().isForbidden());
      mvc.perform(read("/api/admin/session").header("Origin", "null"))
         .andExpect(status().isForbidden());
      Browser authenticated = login(anonymous);
      mvc.perform(read("/api/admin/overview").cookie(authenticated.cookie()).header("Origin", "http://localhost:81"))
         .andExpect(status().isForbidden());
      mvc.perform(read("/api/admin/overview").cookie(authenticated.cookie()).header("Origin", "http://localhost")
         .header("Sec-Fetch-Site", "same-origin")).andExpect(status().isOk());
   }

   @Test
   void setsBrowserSessionCookieFlagsAndRejectsMalformedOrOversizedLoginBodies() throws Exception
   {
      MvcResult secure = mvc.perform(read("/api/admin/session").secure(true)).andExpect(status().isOk()).andReturn();
      assertThat(secure.getResponse().getHeader(HttpHeaders.SET_COOKIE))
         .contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/").doesNotContain("Max-Age", "Expires");
      Browser anonymous = session();
      mvc.perform(write("/api/admin/login").cookie(anonymous.cookie()).header("X-Admin-CSRF", anonymous.csrf())
         .contentType(MediaType.TEXT_PLAIN).content("{}"))
         .andExpect(status().isUnsupportedMediaType());
      mvc.perform(write("/api/admin/login").cookie(anonymous.cookie()).header("X-Admin-CSRF", anonymous.csrf())
         .content("{")).andExpect(status().isBadRequest());
      mvc.perform(write("/api/admin/login").cookie(anonymous.cookie()).header("X-Admin-CSRF", anonymous.csrf())
         .content(" ".repeat(8193))).andExpect(status().isContentTooLarge());
   }

   @Test
   void missingCredentialDisablesAdminWhileChatAndLoginEntryRemainAvailable() throws Exception
   {
      store.transaction(() -> store.execute("DELETE FROM administrator_credential"));
      Browser anonymous = session();
      mvc.perform(read("/api/admin/session").cookie(anonymous.cookie())).andExpect(status().isOk())
         .andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.authenticated").value(false));
      mvc.perform(loginRequest(anonymous, "admin", password)).andExpect(status().isServiceUnavailable())
         .andExpect(jsonPath("$.error").value("admin_disabled"));
      mvc.perform(read("/admin")).andExpect(status().isOk());
      mvc.perform(read("/api/rooms")).andExpect(status().isOk());
   }

   private Browser session() throws Exception
   {
      MvcResult result = mvc.perform(read("/api/admin/session")).andExpect(status().isOk())
         .andExpect(jsonPath("$.authenticated").value(false)).andReturn();
      return browser(result);
   }

   private Browser login(Browser anonymous) throws Exception
   {
      MvcResult result = mvc.perform(loginRequest(anonymous, "admin", password)).andExpect(status().isOk())
         .andExpect(jsonPath("$.authenticated").value(true)).andReturn();
      assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE))
         .contains("HttpOnly", "SameSite=Strict", "Path=/").doesNotContain("Max-Age", "Expires");
      return browser(result);
   }

   private MockHttpServletRequestBuilder loginRequest(Browser browser, String username, String candidate)
   {
      return write("/api/admin/login").cookie(browser.cookie()).header("X-Admin-CSRF", browser.csrf())
         .content(credentials(username, candidate));
   }

   private static Browser browser(MvcResult result) throws Exception
   {
      JsonNode state = JSON.readTree(result.getResponse().getContentAsString());
      String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
      String token = header.substring(header.indexOf('=') + 1, header.indexOf(';'));
      return new Browser(new Cookie(AdminFilter.COOKIE, token), state.path("csrfToken").asString());
   }

   private static String credentials(String username, String candidate)
   {
      return JSON.writeValueAsString(Map.of("username", username, "password", candidate));
   }

   private static MockHttpServletRequestBuilder read(String path)
   {
      return get(path).servletPath(path);
   }

   private static MockHttpServletRequestBuilder write(String path)
   {
      return post(path).servletPath(path).contentType(MediaType.APPLICATION_JSON);
   }

   private record Browser(Cookie cookie, String csrf) {}
}
