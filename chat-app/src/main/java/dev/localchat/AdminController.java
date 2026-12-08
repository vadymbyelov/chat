package dev.localchat;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Controller
final class AdminController
{
   private static final JsonMapper JSON = JsonMapper.builder().build();
   private final AdminSessions sessions;
   private final AdminOverview overview;

   AdminController(AdminSessions sessions, AdminOverview overview)
   {
      this.sessions = sessions;
      this.overview = overview;
   }

   @GetMapping(value = {"/admin", "/admin/"}, produces = MediaType.TEXT_HTML_VALUE)
   @ResponseBody
   Resource page()
   {
      return new ClassPathResource("static/admin.html");
   }

   @GetMapping("/api/admin/session")
   @ResponseBody
   Object session(HttpServletRequest request, HttpServletResponse response)
   {
      try
      {
         AdminSessions.Login login = current(request);
         if (login == null)
         {
            login = sessions.anonymous();
            setCookie(request, response, login);
         }
         return state(login);
      }
      catch (AdminSessions.CapacityException failure)
      {
         response.setStatus(503);
         return Map.of("error", "busy");
      }
   }

   @PostMapping("/api/admin/login")
   @ResponseBody
   Object login(HttpServletRequest request, HttpServletResponse response) throws IOException
   {
      if (!sessions.enabled())
      {
         response.setStatus(503);
         return Map.of("error", "admin_disabled");
      }
      if (request.getContentType() == null || !request.getContentType().split(";", 2)[0].trim().equalsIgnoreCase("application/json"))
      {
         response.setStatus(415);
         return Map.of("error", "invalid_request");
      }
      byte[] body = request.getInputStream().readNBytes(8193);
      if (body.length > 8192)
      {
         response.setStatus(413);
         return Map.of("error", "invalid_request");
      }
      JsonNode json;
      try
      {
         json = JSON.readTree(body);
      }
      catch (RuntimeException failure)
      {
         response.setStatus(400);
         return Map.of("error", "invalid_request");
      }
      String username = field(json, "username");
      String password = field(json, "password");
      if (username == null || password == null || username.length() > 32 || password.length() > 1024)
      {
         response.setStatus(400);
         return Map.of("error", "invalid_request");
      }
      try
      {
         AdminSessions.Login login = sessions.authenticate(current(request), username, password, request.getRemoteAddr());
         if (login == null)
         {
            response.setStatus(401);
            return Map.of("error", "invalid_credentials");
         }
         setCookie(request, response, login);
         return state(login);
      }
      catch (AdminSessions.RateLimitException failure)
      {
         response.setStatus(429);
         response.setHeader("Retry-After", "300");
         return Map.of("error", "rate_limited");
      }
   }

   @PostMapping("/api/admin/logout")
   @ResponseBody
   Object logout(HttpServletRequest request, HttpServletResponse response)
   {
      sessions.logout(current(request));
      try
      {
         AdminSessions.Login login = sessions.anonymous();
         setCookie(request, response, login);
         return state(login);
      }
      catch (AdminSessions.CapacityException failure)
      {
         response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(AdminFilter.COOKIE, "")
            .path("/").httpOnly(true).sameSite("Strict").secure(request.isSecure()).maxAge(0).build().toString());
         response.setStatus(503);
         return Map.of("error", "busy");
      }
   }

   @GetMapping("/api/admin/overview")
   @ResponseBody
   Object overview()
   {
      return overview.snapshot();
   }

   private Object state(AdminSessions.Login login)
   {
      return Map.of("authenticated", login.authenticated(), "enabled", sessions.enabled(), "csrfToken", login.csrf);
   }

   private static String field(JsonNode json, String key)
   {
      JsonNode value = json == null ? null : json.get(key);
      return value != null && value.isString() ? value.asString() : null;
   }

   private static AdminSessions.Login current(HttpServletRequest request)
   {
      return (AdminSessions.Login) request.getAttribute(AdminFilter.LOGIN_ATTRIBUTE);
   }

   private static void setCookie(HttpServletRequest request, HttpServletResponse response, AdminSessions.Login login)
   {
      response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(AdminFilter.COOKIE, login.id)
         .path("/").httpOnly(true).sameSite("Strict").secure(request.isSecure()).build().toString());
   }
}
