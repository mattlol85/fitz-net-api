package org.fitznet.fitznetapi.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.config.SessionCookie;
import org.fitznet.fitznetapi.dto.requests.LoginRequestDto;
import org.fitznet.fitznetapi.dto.responses.LoginResponseDto;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.service.UserService;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(EmbeddedMongoTestConfiguration.class)
class SessionCookieIntegrationTest {

  private static final String USERNAME = "cookieuser";
  private static final String PASSWORD = "password123";

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JwtUtil jwtUtil;
  @Autowired private UserService userService;
  @Autowired private UserRepository userRepository;

  @Value("${jwt.expiration}")
  private long expirationMillis;

  @BeforeEach
  void setUp() {
    userRepository.deleteAll();
    userService.saveUser(
        User.builder().username(USERNAME).email("cookie@example.com").password(PASSWORD).build());
  }

  @Test
  void loginShouldSetHttpOnlySessionCookieMatchingTokenLifetime() throws Exception {
    MvcResult result = login();

    String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
    assertNotNull(setCookie);
    assertTrue(setCookie.startsWith(SessionCookie.NAME + "="));
    assertTrue(setCookie.contains("HttpOnly"));
    assertTrue(setCookie.contains("Secure"));
    assertTrue(setCookie.contains("SameSite=Lax"));
    assertTrue(setCookie.contains("Path=/"));
    assertTrue(setCookie.contains("Max-Age=" + expirationMillis / 1000));
  }

  @Test
  void loginCookieShouldCarryAValidTokenForTheUser() throws Exception {
    String token = sessionToken(login());

    assertEquals(USERNAME, jwtUtil.extractUsername(token));
    assertTrue(jwtUtil.validateToken(token));
  }

  @Test
  void loginResponseBodyShouldStillReturnBearerToken() throws Exception {
    LoginResponseDto body =
        objectMapper.readValue(
            login().getResponse().getContentAsString(), LoginResponseDto.class);

    assertNotNull(body.getToken());
    assertEquals(USERNAME, jwtUtil.extractUsername(body.getToken()));
  }

  @Test
  void meShouldAuthenticateWithSessionCookieAlone() throws Exception {
    String token = sessionToken(login());

    mockMvc
        .perform(get("/user/me").cookie(new Cookie(SessionCookie.NAME, token)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.username").value(USERNAME));
  }

  @Test
  void meShouldStillAuthenticateWithBearerHeader() throws Exception {
    String token = jwtUtil.generateToken(USERNAME);

    mockMvc
        .perform(get("/user/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.username").value(USERNAME));
  }

  @Test
  void meShouldRejectRequestWithNoCredentials() throws Exception {
    mockMvc.perform(get("/user/me")).andExpect(status().isUnauthorized());
  }

  @Test
  void meShouldRejectInvalidSessionCookie() throws Exception {
    mockMvc
        .perform(get("/user/me").cookie(new Cookie(SessionCookie.NAME, "invalid.jwt.token")))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void logoutShouldExpireSessionCookie() throws Exception {
    MvcResult result = mockMvc.perform(post("/user/logout")).andExpect(status().isOk()).andReturn();

    String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
    assertNotNull(setCookie);
    assertTrue(setCookie.startsWith(SessionCookie.NAME + "=;"));
    assertTrue(setCookie.contains("Max-Age=0"));
    assertTrue(setCookie.contains("HttpOnly"));
  }

  private MvcResult login() throws Exception {
    return mockMvc
        .perform(
            post("/user/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new LoginRequestDto(USERNAME, PASSWORD))))
        .andExpect(status().isOk())
        .andReturn();
  }

  private String sessionToken(MvcResult login) {
    Cookie cookie = login.getResponse().getCookie(SessionCookie.NAME);
    assertNotNull(cookie);
    return cookie.getValue();
  }
}
