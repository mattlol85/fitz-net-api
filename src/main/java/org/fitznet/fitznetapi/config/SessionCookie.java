package org.fitznet.fitznetapi.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * Builds the {@code fitznet_session} cookie that carries the JWT for browser clients, so
 * first-party pages and embedded games can call {@code GET /user/me} without holding the token in
 * JavaScript. The cookie is HttpOnly and lives as long as the JWT it wraps.
 */
@Component
public class SessionCookie {

  public static final String NAME = "fitznet_session";

  private final Duration maxAge;
  private final String domain;
  private final boolean secure;

  public SessionCookie(
      @Value("${jwt.expiration}") long expirationMillis,
      @Value("${auth.session-cookie.domain:}") String domain,
      @Value("${auth.session-cookie.secure:true}") boolean secure) {
    this.maxAge = Duration.ofMillis(expirationMillis);
    this.domain = domain == null ? "" : domain.trim();
    this.secure = secure;
  }

  /** Cookie that stores {@code token} for as long as the token itself is valid. */
  public ResponseCookie issue(String token) {
    return base(token).maxAge(maxAge).build();
  }

  /** Expired cookie that makes the browser discard the session. */
  public ResponseCookie clear() {
    return base("").maxAge(Duration.ZERO).build();
  }

  private ResponseCookie.ResponseCookieBuilder base(String value) {
    ResponseCookie.ResponseCookieBuilder builder =
        ResponseCookie.from(NAME, value)
            .httpOnly(true)
            .secure(secure)
            .sameSite("Lax")
            .path("/");
    if (!domain.isEmpty()) {
      builder.domain(domain);
    }
    return builder;
  }
}
