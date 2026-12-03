package org.fitznet.fitznetapi.util;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class JwtUtil {

  @Value("${jwt.secret}")
  private String secret;

  @Value("${jwt.expiration}")
  private Long expiration;

  @PostConstruct
  void validateSecret() {
    if (secret == null || secret.isBlank()) {
      throw new IllegalStateException(
          "JWT_SECRET environment variable must be set - refusing to start without a signing key");
    }
    if (secret.getBytes(StandardCharsets.UTF_8).length < 32) {
      throw new IllegalStateException("JWT secret must be at least 32 bytes for HS256");
    }
  }

  private SecretKey getSigningKey() {
    return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
  }

  public String extractUsername(String token) {
    return extractClaim(token, Claims::getSubject);
  }

  public Date extractExpiration(String token) {
    return extractClaim(token, Claims::getExpiration);
  }

  /** Claim holding the user's session version (see {@code User.sessionVersion}). */
  static final String SESSION_VERSION_CLAIM = "sv";

  /** The session version the token was issued with; 0 for tokens that predate the claim. */
  public int extractSessionVersion(String token) {
    Number version = extractClaim(token, claims -> claims.get(SESSION_VERSION_CLAIM, Number.class));
    return version == null ? 0 : version.intValue();
  }

  public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
    final Claims claims = extractAllClaims(token);
    return claimsResolver.apply(claims);
  }

  private Claims extractAllClaims(String token) {
    return Jwts.parser()
        .verifyWith(getSigningKey())
        .build()
        .parseSignedClaims(token)
        .getPayload();
  }

  private Boolean isTokenExpired(String token) {
    return extractExpiration(token).before(new Date());
  }

  public String generateToken(String username) {
    return generateToken(username, List.of());
  }

  /** The {@code permissions} claim is a UI convenience only; the API re-checks the database. */
  public String generateToken(String username, Collection<String> permissions) {
    return generateToken(username, permissions, 0);
  }

  /** As above, bound to the user's session version so an admin password reset revokes it. */
  public String generateToken(String username, Collection<String> permissions, int sessionVersion) {
    Map<String, Object> claims = new HashMap<>();
    claims.put("permissions", List.copyOf(permissions));
    claims.put(SESSION_VERSION_CLAIM, sessionVersion);
    return createToken(claims, username);
  }

  private String createToken(Map<String, Object> claims, String subject) {
    return Jwts.builder()
        .claims(claims)
        .subject(subject)
        .issuedAt(new Date(System.currentTimeMillis()))
        .expiration(new Date(System.currentTimeMillis() + expiration))
        .signWith(getSigningKey())
        .compact();
  }

  public Boolean validateToken(String token, String username) {
    final String extractedUsername = extractUsername(token);
    return (extractedUsername.equals(username) && !isTokenExpired(token));
  }

  public Boolean validateToken(String token) {
    try {
      return !isTokenExpired(token);
    } catch (Exception e) {
      return false;
    }
  }
}

