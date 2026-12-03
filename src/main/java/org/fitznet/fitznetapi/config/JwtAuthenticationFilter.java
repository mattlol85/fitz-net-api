package org.fitznet.fitznetapi.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.fitznet.fitznetapi.model.Permissions;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.service.UserService;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

  @Autowired private JwtUtil jwtUtil;
  // Lazy: UserService -> repository -> PasswordEncoder, which is defined in SecurityConfig that
  // depends on this filter.
  @Autowired @Lazy private UserService userService;

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {

    if (SecurityContextHolder.getContext().getAuthentication() == null) {
      // An Authorization header always decides, even if its token is bad. The session cookie is
      // only a fallback for requests that send no header at all (browser pages).
      String authorization = request.getHeader("Authorization");
      UsernamePasswordAuthenticationToken authenticationToken =
          authorization != null
              ? authenticate(authorization)
              : authenticateSessionCookie(request);
      if (authenticationToken != null) {
        authenticationToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authenticationToken);
      }
    }

    filterChain.doFilter(request, response);
  }

  /**
   * Authenticates a {@code Bearer <jwt>} Authorization value, or returns null when it is absent or
   * invalid. Shared with the gRPC server (GrpcAuthInterceptor).
   */
  public UsernamePasswordAuthenticationToken authenticate(String authorizationHeader) {
    if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
      return null;
    }
    return authenticateToken(authorizationHeader.substring(7));
  }

  /** Authenticates the {@code fitznet_session} cookie, or returns null when it is absent or invalid. */
  private UsernamePasswordAuthenticationToken authenticateSessionCookie(HttpServletRequest request) {
    Cookie[] cookies = request.getCookies();
    if (cookies == null) {
      return null;
    }
    for (Cookie cookie : cookies) {
      if (SessionCookie.NAME.equals(cookie.getName())) {
        return authenticateToken(cookie.getValue());
      }
    }
    return null;
  }

  /** Validates a JWT and loads its user. Returns null when the token or user is not valid. */
  private UsernamePasswordAuthenticationToken authenticateToken(String jwt) {
    if (jwt == null || jwt.isBlank()) {
      return null;
    }

    String username = null;
    try {
      username = jwtUtil.extractUsername(jwt);
    } catch (Exception e) {
      log.warn("Error extracting username from JWT: {}", e.getMessage());
    }
    if (username == null) {
      return null;
    }

    // Permissions come from the database, not the token, so revocation is immediate.
    User user = null;
    try {
      user = jwtUtil.validateToken(jwt) ? userService.readByUsername(username) : null;
    } catch (RuntimeException e) {
      // e.g. Mongo unavailable: leave the request unauthenticated so public endpoints still work
      log.warn("Could not load user {} during JWT authentication: {}", username, e.getMessage());
    }
    if (user == null || !sessionStillValid(jwt, user)) {
      return null;
    }
    Set<String> granted = user.getPermissions() == null ? Set.of() : user.getPermissions();
    List<GrantedAuthority> authorities =
        granted.stream()
            .map(p -> (GrantedAuthority) new SimpleGrantedAuthority(Permissions.authority(p)))
            .toList();
    log.debug("JWT authentication successful for user: {}", username);
    // Principal is the stored (canonical) username, not the raw token subject, so tokens
    // issued before usernames were normalized still resolve to a canonical name downstream.
    return new UsernamePasswordAuthenticationToken(user.getUsername(), null, authorities);
  }

  /**
   * An admin password reset ends every session: tokens issued before the reset carry an older
   * session version and are refused, and so is any token while a new password is still owed.
   */
  private boolean sessionStillValid(String jwt, User user) {
    if (user.requiresPasswordChange()) {
      log.debug("Rejecting JWT for {}: password change required", user.getUsername());
      return false;
    }
    if (jwtUtil.extractSessionVersion(jwt) != user.currentSessionVersion()) {
      log.debug("Rejecting JWT for {}: issued before a password reset", user.getUsername());
      return false;
    }
    return true;
  }
}
