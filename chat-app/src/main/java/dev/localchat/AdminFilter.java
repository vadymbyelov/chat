package dev.localchat;

import java.io.IOException;
import java.net.URI;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Protects only administration, leaving public chat and WebSocket identity untouched. */
@Component
final class AdminFilter extends OncePerRequestFilter
{
   static final String COOKIE = "LOCALCHAT_ADMIN";
   static final String LOGIN_ATTRIBUTE = AdminFilter.class.getName() + ".login";
   private final AdminSessions sessions;

   AdminFilter(AdminSessions sessions)
   {
      this.sessions = sessions;
   }

   @Override
   protected boolean shouldNotFilter(HttpServletRequest request)
   {
      String path = request.getServletPath();
      return !(path.equals("/admin") || path.equals("/admin.html") || path.startsWith("/admin/")
         || path.equals("/api/admin") || path.startsWith("/api/admin/"));
   }

   @Override
   protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException
   {
      response.setHeader("Cache-Control", "no-store");
      response.setHeader("X-Content-Type-Options", "nosniff");
      response.setHeader("Referrer-Policy", "no-referrer");
      response.setHeader("X-Frame-Options", "DENY");
      response.setHeader("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; "
         + "connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
      String path = request.getServletPath();
      boolean api = path.equals("/api/admin") || path.startsWith("/api/admin/");
      if (api && !sameOrigin(request))
      {
         error(response, 403, "csrf_rejected");
         return;
      }
      AdminSessions.Login login = sessions.find(cookie(request));
      boolean sessionEndpoint = path.equals("/api/admin/session") && request.getMethod().equals("GET");
      boolean loginEndpoint = path.equals("/api/admin/login") && request.getMethod().equals("POST");
      boolean publicPage = path.equals("/admin") || path.equals("/admin/") || path.equals("/admin.html");
      if (!sessionEndpoint && !loginEndpoint && !publicPage && (login == null || !login.authenticated()))
      {
         if (api)
         {
            error(response, 401, "authentication_required");
         }
         else
         {
            response.sendRedirect(request.getContextPath() + "/admin");
         }
         return;
      }
      boolean mutation = !(request.getMethod().equals("GET") || request.getMethod().equals("HEAD")
         || request.getMethod().equals("OPTIONS"));
      if (mutation && (login == null || !login.acceptsCsrf(request.getHeader("X-Admin-CSRF"))))
      {
         error(response, 403, "csrf_rejected");
         return;
      }
      request.setAttribute(LOGIN_ATTRIBUTE, login);
      if (login != null)
      {
         sessions.touch(login);
      }
      chain.doFilter(request, response);
   }

   private static String cookie(HttpServletRequest request)
   {
      Cookie[] cookies = request.getCookies();
      if (cookies != null)
      {
         for (Cookie cookie : cookies)
         {
            if (COOKIE.equals(cookie.getName()))
            {
               return cookie.getValue();
            }
         }
      }
      return null;
   }

   private static boolean sameOrigin(HttpServletRequest request)
   {
      String site = request.getHeader("Sec-Fetch-Site");
      if (site != null && !(site.equals("same-origin") || site.equals("none")))
      {
         return false;
      }
      String origin = request.getHeader("Origin");
      if (origin == null)
      {
         return true;
      }
      try
      {
         URI value = URI.create(origin);
         int port = value.getPort() == -1 ? ("https".equals(value.getScheme()) ? 443 : 80) : value.getPort();
         return value.getUserInfo() == null && value.getRawQuery() == null && value.getRawFragment() == null
            && (value.getRawPath() == null || value.getRawPath().isEmpty())
            && request.getScheme().equals(value.getScheme())
            && request.getServerName().equalsIgnoreCase(value.getHost()) && request.getServerPort() == port;
      }
      catch (IllegalArgumentException failure)
      {
         return false;
      }
   }

   static void error(HttpServletResponse response, int status, String code) throws IOException
   {
      response.setStatus(status);
      response.setContentType("application/json");
      response.getWriter().write("{\"error\":\"" + code + "\"}");
   }
}
