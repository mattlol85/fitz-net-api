package org.fitznet.fitznetapi.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class JwtAuthenticationFilterTest {

  @Mock private JwtUtil jwtUtil;
  @Mock private org.fitznet.fitznetapi.service.UserService userService;

  @InjectMocks private JwtAuthenticationFilter jwtAuthenticationFilter;

  private AutoCloseable mocks;

  private MockHttpServletRequest request;
  private MockHttpServletResponse response;
  private FilterChain filterChain;

  @BeforeEach
  void setUp() {
    mocks = MockitoAnnotations.openMocks(this);
    request = new MockHttpServletRequest();
    response = new MockHttpServletResponse();
    filterChain = mock(FilterChain.class);
    SecurityContextHolder.clearContext();
  }

  @AfterEach
  void tearDown() throws Exception {
    if (mocks != null) {
      mocks.close();
    }
    SecurityContextHolder.clearContext();
  }

  @Test
  void doFilterInternalShouldAuthenticateValidToken() throws ServletException, IOException {
    String token = "valid.jwt.token";
    String username = "testuser";

    request.addHeader("Authorization", "Bearer " + token);

    when(jwtUtil.extractUsername(token)).thenReturn(username);
    when(jwtUtil.validateToken(token)).thenReturn(true);
    when(userService.readByUsername(username))
        .thenReturn(
            org.fitznet.fitznetapi.model.User.builder()
                .username(username)
                .permissions(new java.util.HashSet<>(java.util.Set.of("RADARR")))
                .build());

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNotNull(SecurityContextHolder.getContext().getAuthentication());
    assertEquals(username, SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    assertEquals(
        java.util.List.of("PERM_RADARR"),
        SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
            .map(Object::toString)
            .toList());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldContinueUnauthenticatedWhenUserLookupFails()
      throws ServletException, IOException {
    String token = "valid.jwt.token";
    request.addHeader("Authorization", "Bearer " + token);
    when(jwtUtil.extractUsername(token)).thenReturn("testuser");
    when(jwtUtil.validateToken(token)).thenReturn(true);
    when(userService.readByUsername("testuser")).thenThrow(new RuntimeException("mongo down"));

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldNotAuthenticateWhenUserNoLongerExists()
      throws ServletException, IOException {
    String token = "valid.jwt.token";
    request.addHeader("Authorization", "Bearer " + token);
    when(jwtUtil.extractUsername(token)).thenReturn("ghost");
    when(jwtUtil.validateToken(token)).thenReturn(true);
    when(userService.readByUsername("ghost")).thenReturn(null);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void shouldUseStoredUsernameAsPrincipal() throws ServletException, IOException {
    String token = "legacy.jwt.token";
    request.addHeader("Authorization", "Bearer " + token);

    // Token minted before normalization carries a mixed-case subject
    when(jwtUtil.extractUsername(token)).thenReturn("MattLol85");
    when(jwtUtil.validateToken(token)).thenReturn(true);
    when(userService.readByUsername("MattLol85"))
        .thenReturn(
            org.fitznet.fitznetapi.model.User.builder().username("mattlol85").build());

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertEquals("mattlol85", SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    assertEquals("mattlol85", SecurityContextHolder.getContext().getAuthentication().getName());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldNotAuthenticateInvalidToken() throws ServletException, IOException {
    String token = "invalid.jwt.token";

    request.addHeader("Authorization", "Bearer " + token);

    when(jwtUtil.extractUsername(token)).thenReturn("testuser");
    when(jwtUtil.validateToken(token)).thenReturn(false);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldSkipAuthenticationWhenNoAuthorizationHeader()
      throws ServletException, IOException {
    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
    verify(jwtUtil, never()).extractUsername(anyString());
    verify(jwtUtil, never()).validateToken(anyString());
  }

  @Test
  void doFilterInternalShouldSkipAuthenticationWhenAuthorizationHeaderDoesNotStartWithBearer()
      throws ServletException, IOException {
    request.addHeader("Authorization", "Basic somebase64credentials");

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
    verify(jwtUtil, never()).extractUsername(anyString());
    verify(jwtUtil, never()).validateToken(anyString());
  }

  @Test
  void doFilterInternalShouldHandleExceptionWhenExtractingUsername()
      throws ServletException, IOException {
    String token = "malformed.token";

    request.addHeader("Authorization", "Bearer " + token);

    when(jwtUtil.extractUsername(token)).thenThrow(new RuntimeException("Invalid token"));

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldNotAuthenticateWhenUsernameIsNull()
      throws ServletException, IOException {
    String token = "token.without.username";

    request.addHeader("Authorization", "Bearer " + token);

    when(jwtUtil.extractUsername(token)).thenReturn(null);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
    verify(jwtUtil, never()).validateToken(anyString());
  }

  @Test
  void doFilterInternalShouldNotOverrideExistingAuthentication()
      throws ServletException, IOException {
    String token = "valid.jwt.token";
    String username = "testuser";

    // Set up existing authentication
    org.springframework.security.authentication.UsernamePasswordAuthenticationToken existingAuth =
        new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
            "existinguser", null, null);
    SecurityContextHolder.getContext().setAuthentication(existingAuth);

    request.addHeader("Authorization", "Bearer " + token);

    when(jwtUtil.extractUsername(token)).thenReturn(username);
    when(jwtUtil.validateToken(token)).thenReturn(true);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    // Should keep existing authentication
    assertEquals(
        "existinguser", SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldExtractTokenCorrectlyFromBearerHeader()
      throws ServletException, IOException {
    String token = "my.jwt.token";
    String bearerToken = "Bearer " + token;

    request.addHeader("Authorization", bearerToken);

    when(jwtUtil.extractUsername(token)).thenReturn("testuser");
    when(jwtUtil.validateToken(token)).thenReturn(true);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    verify(jwtUtil, times(1)).extractUsername(token);
    verify(jwtUtil, times(1)).validateToken(token);
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldAuthenticateFromSessionCookieWhenNoAuthorizationHeader()
      throws ServletException, IOException {
    String token = "cookie.jwt.token";
    request.setCookies(new Cookie(SessionCookie.NAME, token));

    when(jwtUtil.extractUsername(token)).thenReturn("testuser");
    when(jwtUtil.validateToken(token)).thenReturn(true);
    when(userService.readByUsername("testuser"))
        .thenReturn(org.fitznet.fitznetapi.model.User.builder().username("testuser").build());

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNotNull(SecurityContextHolder.getContext().getAuthentication());
    assertEquals("testuser", SecurityContextHolder.getContext().getAuthentication().getName());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldPreferBearerHeaderOverSessionCookie()
      throws ServletException, IOException {
    String headerToken = "header.jwt.token";
    request.addHeader("Authorization", "Bearer " + headerToken);
    request.setCookies(new Cookie(SessionCookie.NAME, "cookie.jwt.token"));

    when(jwtUtil.extractUsername(headerToken)).thenReturn("headeruser");
    when(jwtUtil.validateToken(headerToken)).thenReturn(true);
    when(userService.readByUsername("headeruser"))
        .thenReturn(org.fitznet.fitznetapi.model.User.builder().username("headeruser").build());

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertEquals("headeruser", SecurityContextHolder.getContext().getAuthentication().getName());
    verify(jwtUtil, never()).extractUsername("cookie.jwt.token");
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldNotFallBackToSessionCookieWhenBearerHeaderIsInvalid()
      throws ServletException, IOException {
    request.addHeader("Authorization", "Bearer bad.token");
    request.setCookies(new Cookie(SessionCookie.NAME, "cookie.jwt.token"));
    when(jwtUtil.extractUsername("bad.token")).thenThrow(new RuntimeException("Invalid"));

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(jwtUtil, never()).extractUsername("cookie.jwt.token");
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldNotAuthenticateInvalidSessionCookie()
      throws ServletException, IOException {
    String token = "invalid.jwt.token";
    request.setCookies(new Cookie(SessionCookie.NAME, token));

    when(jwtUtil.extractUsername(token)).thenReturn("testuser");
    when(jwtUtil.validateToken(token)).thenReturn(false);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void doFilterInternalShouldIgnoreCookiesWithOtherNames() throws ServletException, IOException {
    request.setCookies(new Cookie("some_other_cookie", "some.jwt.token"));

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain, times(1)).doFilter(request, response);
    verify(jwtUtil, never()).extractUsername(anyString());
  }

  @Test
  void doFilterInternalShouldAlwaysCallFilterChain() throws ServletException, IOException {
    // Test with no token
    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);
    verify(filterChain, times(1)).doFilter(request, response);

    // Reset
    reset(filterChain);

    // Test with invalid token
    request.addHeader("Authorization", "Bearer invalid.token");
    when(jwtUtil.extractUsername(anyString())).thenThrow(new RuntimeException("Invalid"));
    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);
    verify(filterChain, times(1)).doFilter(request, response);
  }

  @Test
  void shouldRejectTokenWhileUserMustChangePassword() throws ServletException, IOException {
    request.addHeader("Authorization", "Bearer valid.jwt.token");
    when(jwtUtil.extractUsername("valid.jwt.token")).thenReturn("testuser");
    when(jwtUtil.validateToken("valid.jwt.token")).thenReturn(true);
    when(userService.readByUsername("testuser"))
        .thenReturn(
            org.fitznet.fitznetapi.model.User.builder()
                .username("testuser")
                .mustChangePassword(true)
                .sessionVersion(1)
                .build());
    when(jwtUtil.extractSessionVersion("valid.jwt.token")).thenReturn(1);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    verify(filterChain).doFilter(request, response);
  }

  @Test
  void shouldRejectTokenIssuedBeforePasswordReset() throws ServletException, IOException {
    request.addHeader("Authorization", "Bearer old.jwt.token");
    when(jwtUtil.extractUsername("old.jwt.token")).thenReturn("testuser");
    when(jwtUtil.validateToken("old.jwt.token")).thenReturn(true);
    when(userService.readByUsername("testuser"))
        .thenReturn(
            org.fitznet.fitznetapi.model.User.builder()
                .username("testuser")
                .sessionVersion(1)
                .build());
    when(jwtUtil.extractSessionVersion("old.jwt.token")).thenReturn(0);

    jwtAuthenticationFilter.doFilterInternal(request, response, filterChain);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
  }
}
