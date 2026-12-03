package org.fitznet.fitznetapi.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.dto.responses.LoginResponseDto;
import org.fitznet.fitznetapi.dto.responses.PasswordResetResponseDto;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/** Admin password reset end to end: reset, forced change at sign-in, and session revocation. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(EmbeddedMongoTestConfiguration.class)
class PasswordResetIntegrationTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private UserRepository userRepository;
  @Autowired private UserService userService;

  @BeforeEach
  void setUp() {
    userRepository.deleteAll();
    userService.saveUser(
        User.builder()
            .username("boss")
            .email("boss@example.com")
            .password("bossPassword1")
            .permissions(new HashSet<>(Set.of("ADMIN")))
            .build());
    userService.saveUser(
        User.builder().username("alice").email("alice@example.com").password("oldPassword1").build());
  }

  @Test
  void shouldForcePasswordChangeAfterAdminReset() throws Exception {
    String adminToken = login("boss", "bossPassword1").getToken();
    String aliceOldToken = login("alice", "oldPassword1").getToken();

    PasswordResetResponseDto reset =
        read(
            mockMvc
                .perform(
                    post("/admin/users/Alice/password-reset")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice")),
            PasswordResetResponseDto.class);
    String temporary = reset.getTemporaryPassword();
    assertNotNull(temporary);

    // Existing sessions end at once, and the old password no longer works.
    me(aliceOldToken).andExpect(status().isUnauthorized());
    postJson("/user/login", Map.of("username", "alice", "password", "oldPassword1"))
        .andExpect(status().isUnauthorized());

    // The admin list shows the pending change.
    mockMvc
        .perform(get("/admin/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
        .andExpect(jsonPath("$[?(@.username=='alice')].passwordChangeRequired").value(true));

    // The temporary password only unlocks the change-password step: no token, no cookie.
    postJson("/user/login", Map.of("username", "alice", "password", temporary))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.passwordChangeRequired").value(true))
        .andExpect(jsonPath("$.token").doesNotExist())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

    LoginResponseDto changed =
        read(
            postJson(
                    "/user/change-password",
                    Map.of(
                        "username", "alice",
                        "currentPassword", temporary,
                        "newPassword", "freshPassword1"))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.SET_COOKIE)),
            LoginResponseDto.class);
    assertTrue(changed.isSuccess());
    assertFalse(changed.isPasswordChangeRequired());
    assertNotEquals(aliceOldToken, changed.getToken());

    me(changed.getToken())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.passwordChangeRequired").value(false));
    // A token from before the reset stays dead after the change.
    me(aliceOldToken).andExpect(status().isUnauthorized());
    // The temporary password is single-use.
    postJson("/user/login", Map.of("username", "alice", "password", temporary))
        .andExpect(status().isUnauthorized());
    assertTrue(login("alice", "freshPassword1").isSuccess());
  }

  @Test
  void shouldRejectResetByNonAdmin() throws Exception {
    String aliceToken = login("alice", "oldPassword1").getToken();

    mockMvc
        .perform(
            post("/admin/users/boss/password-reset")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
        .andExpect(status().isForbidden());
    mockMvc.perform(post("/admin/users/boss/password-reset")).andExpect(status().isUnauthorized());
    assertNull(userRepository.findByUsername("boss").getMustChangePassword());
  }

  @Test
  void shouldReturnNotFoundWhenResettingUnknownUser() throws Exception {
    String adminToken = login("boss", "bossPassword1").getToken();

    mockMvc
        .perform(
            post("/admin/users/ghost/password-reset")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
        .andExpect(status().isNotFound());
  }

  @Test
  void shouldRejectChangePasswordWithWrongCurrentPassword() throws Exception {
    postJson(
            "/user/change-password",
            Map.of("username", "alice", "currentPassword", "nope", "newPassword", "freshPassword1"))
        .andExpect(status().isUnauthorized());
    postJson(
            "/user/change-password",
            Map.of("username", "alice", "currentPassword", "oldPassword1", "newPassword", "short"))
        .andExpect(status().isBadRequest());
    postJson("/user/change-password", Map.of("username", "alice"))
        .andExpect(status().isBadRequest());
  }

  private LoginResponseDto login(String username, String password) throws Exception {
    return read(
        postJson("/user/login", Map.of("username", username, "password", password))
            .andExpect(status().isOk()),
        LoginResponseDto.class);
  }

  private ResultActions me(String token) throws Exception {
    return mockMvc.perform(get("/user/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
  }

  private ResultActions postJson(String path, Object body) throws Exception {
    return mockMvc.perform(
        post(path)
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body)));
  }

  private <T> T read(ResultActions result, Class<T> type) throws Exception {
    return objectMapper.readValue(result.andReturn().getResponse().getContentAsString(), type);
  }
}
