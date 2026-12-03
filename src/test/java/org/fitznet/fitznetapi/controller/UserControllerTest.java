package org.fitznet.fitznetapi.controller;

import static org.mockito.ArgumentMatchers.anyInt;
import org.fitznet.fitznetapi.dto.requests.ChangePasswordRequestDto;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.mockito.MockitoAnnotations.openMocks;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.fitznet.fitznetapi.dto.UserDTO;
import org.fitznet.fitznetapi.dto.requests.LoginRequestDto;
import org.fitznet.fitznetapi.dto.requests.UpdateProfileRequestDto;
import org.fitznet.fitznetapi.dto.requests.UpdateUserRequestDto;
import org.fitznet.fitznetapi.dto.responses.DeleteUserResponseDto;
import org.fitznet.fitznetapi.dto.responses.LoginResponseDto;
import org.fitznet.fitznetapi.dto.responses.UpdateProfileResponseDto;
import org.fitznet.fitznetapi.config.GlobalExceptionHandler;
import org.fitznet.fitznetapi.dto.responses.UserResponseDto;
import org.fitznet.fitznetapi.metrics.FitzNetMetrics;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.service.UserService;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class UserControllerTest {

  @Mock private UserService userService;

  @Mock private UserRepository userRepository;

  @Mock private JwtUtil jwtUtil;

  @InjectMocks private UserController userController;

  private AutoCloseable mocks;

  @BeforeEach
  public void setUp() {
    mocks = openMocks(this);
  }

  @AfterEach
  public void tearDown() throws Exception {
    SecurityContextHolder.clearContext();
    if (mocks != null) {
      mocks.close(); // Properly clean up resources
    }
  }

  @Test
  void createUserShouldReturnCreatedUser() {
    UserDTO userDTO = new UserDTO("mattlol85", "test@example.com", "testPassword");
    User user =
        User.builder()
            .username("mattlol85")
            .email("test@example.com")
            .password("testPassword")
            .build();

    when(userService.saveUser(any(User.class))).thenReturn(user);
    when(userRepository.findByUsername(userDTO.getUsername()))
        .thenReturn(null); // Ensuring user doesn't exist
    when(userRepository.findByEmail(userDTO.getEmail()))
        .thenReturn(null); // Ensuring email doesn't exist

    UserResponseDto createdUser = userController.createUser(userDTO);

    assertNotNull(createdUser);
    assertEquals("mattlol85", createdUser.getUsername());
    verify(userService, times(1)).saveUser(any(User.class));
  }

  @Test
  void readUserShouldReturnUserWhenUserExists() {
    String username = "mattlol85";
    User user =
        User.builder()
            .username(username)
            .email("test@example.com")
            .password("testPassword")
            .build();

    when(userService.readByUsername(username)).thenReturn(user);

    UserResponseDto foundUser = userController.readUser(username);

    assertNotNull(foundUser);
    assertEquals(username, foundUser.getUsername());
    verify(userService, times(1)).readByUsername(username);
  }

  @Test
  void readUserShouldReturnNullWhenUserDoesNotExist() {
    String username = "unknownUser";

    when(userService.readByUsername(username)).thenReturn(null);

    UserResponseDto foundUser = userController.readUser(username);

    assertNull(foundUser);
    verify(userService, times(1)).readByUsername(username);
  }

  @Test
  void readAllUsersShouldReturnListOfUsers() {
    User user =
        User.builder()
            .username("mattlol85")
            .email("test@example.com")
            .password("testPassword")
            .build();

    when(userService.findAll()).thenReturn(Collections.singletonList(user));

    List<UserResponseDto> users = userController.readAllUsers();

    assertNotNull(users);
    assertEquals(1, users.size());
    assertEquals("mattlol85", users.getFirst().getUsername());
    verify(userService, times(1)).findAll();
  }

  @Test
  void deleteUserShouldDeleteAuthenticatedUser() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    when(userRepository.findByUsername("mattlol85")).thenReturn(new User());
    doNothing().when(userService).deleteUser("mattlol85");

    DeleteUserResponseDto response = userController.deleteUser();

    assertTrue(response.isSuccess());
    assertEquals("User deleted successfully", response.getMessage());
    assertEquals("mattlol85", response.getUsername());
    verify(userService, times(1)).deleteUser("mattlol85");
  }

  @Test
  void deleteUserShouldThrowNotFoundWhenAuthenticatedUserMissingFromDb() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("unknownUser", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    when(userRepository.findByUsername("unknownUser")).thenReturn(null);

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.deleteUser());

    assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
    verify(userService, times(0)).deleteUser(any());
  }

  @Test
  void updateUserShouldUpdateAuthenticatedUserSuccessfully() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateUserRequestDto updateUserRequestDto =
        new UpdateUserRequestDto("mattlol85", "newUsername", "newEmail@example.com", "newPassword123");

    User updatedUser = User.builder().username("newUsername").email("newEmail@example.com").build();
    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(updatedUser);

    UpdateProfileResponseDto response = userController.updateUser(updateUserRequestDto);

    assertTrue(response.isSuccess());
    assertEquals("newUsername", response.getUsername());
    verify(userService, times(1)).updateUser(any(UpdateUserRequestDto.class));
  }

  @Test
  void updateUserShouldIgnoreBodyUsernameAndTargetAuthenticatedUser() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    // Body claims to target another user's account
    UpdateUserRequestDto updateUserRequestDto =
        new UpdateUserRequestDto("victimUser", null, "attacker@example.com", "hijackedPassword");

    User updatedUser = User.builder().username("mattlol85").email("attacker@example.com").build();
    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(updatedUser);

    userController.updateUser(updateUserRequestDto);

    ArgumentCaptor<UpdateUserRequestDto> captor = ArgumentCaptor.forClass(UpdateUserRequestDto.class);
    verify(userService).updateUser(captor.capture());
    assertEquals("mattlol85", captor.getValue().getUsername(),
        "Update must target the authenticated principal, never the body-supplied username");
  }

  @Test
  void updateUserShouldThrowNotFoundWhenAuthenticatedUserMissingFromDb() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("unknownUser", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateUserRequestDto updateUserRequestDto =
        new UpdateUserRequestDto(null, null, "new@example.com", null);
    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(null);

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.updateUser(updateUserRequestDto));

    assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
  }

  @Test
  void loginShouldReturnSuccessWhenCredentialsAreValid() {
    LoginRequestDto loginRequest = new LoginRequestDto("mattlol85", "testPassword123");
    User user =
        User.builder()
            .username("mattlol85")
            .email("test@example.com")
            .password("$2a$10$hashedPassword")
            .build();

    when(userService.verifyPassword("mattlol85", "testPassword123")).thenReturn(true);
    when(userService.readByUsername("mattlol85")).thenReturn(user);
    when(jwtUtil.generateToken(eq("mattlol85"), any(), eq(0))).thenReturn("mock-jwt-token");

    LoginResponseDto response = userController.login(loginRequest);

    assertTrue(response.isSuccess());
    assertEquals("Login successful", response.getMessage());
    assertEquals("mattlol85", response.getUsername());
    assertEquals("test@example.com", response.getEmail());
    assertEquals("mock-jwt-token", response.getToken());
    verify(userService, times(1)).verifyPassword("mattlol85", "testPassword123");
    verify(jwtUtil, times(1)).generateToken(eq("mattlol85"), any(), eq(0));
  }

  @Test
  void loginShouldReturnFailureWhenCredentialsAreInvalid() {
    LoginRequestDto loginRequest = new LoginRequestDto("mattlol85", "wrongPassword");

    when(userService.verifyPassword("mattlol85", "wrongPassword")).thenReturn(false);

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.login(loginRequest));

    assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
    assertEquals("Invalid username or password", exception.getReason());
    verify(userService, times(1)).verifyPassword("mattlol85", "wrongPassword");
    verify(userService, times(0)).readByUsername(any());
  }

  @Test
  void updateProfileShouldReturnUpdatedUserWhenSuccessful() {
    // Set up security context with authenticated user
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateProfileRequestDto profileRequest = new UpdateProfileRequestDto("newUsername", "new@example.com", "newPassword123");

    User updatedUser = User.builder()
        .username("newUsername")
        .email("new@example.com")
        .password("$2a$10$hashedPassword")
        .build();

    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(updatedUser);

    UpdateProfileResponseDto response = userController.updateProfile(profileRequest);

    assertTrue(response.isSuccess());
    assertEquals("Profile updated successfully", response.getMessage());
    assertEquals("newUsername", response.getUsername());
    assertEquals("new@example.com", response.getEmail());
    verify(userService, times(1)).updateUser(any(UpdateUserRequestDto.class));
  }

  @Test
  void updateProfileShouldThrowNotFoundWhenUserDoesNotExist() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("unknownUser", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateProfileRequestDto profileRequest = new UpdateProfileRequestDto("newUsername", "new@example.com", null);

    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(null);

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.updateProfile(profileRequest));

    assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
  }

  @Test
  void updateProfileShouldUpdateEmailOnlyWhenUsernameUnchanged() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    // Username same as current user, only email changes
    UpdateProfileRequestDto profileRequest = new UpdateProfileRequestDto("mattlol85", "updated@example.com", null);

    User updatedUser = User.builder()
        .username("mattlol85")
        .email("updated@example.com")
        .password("$2a$10$hashedPassword")
        .build();

    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(updatedUser);

    UpdateProfileResponseDto response = userController.updateProfile(profileRequest);

    assertTrue(response.isSuccess());
    assertEquals("mattlol85", response.getUsername());
    assertEquals("updated@example.com", response.getEmail());
  }

  @Test
  void updateProfileShouldUpdatePasswordWhenProvided() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateProfileRequestDto profileRequest = new UpdateProfileRequestDto("mattlol85", "test@example.com", "newSecurePassword");

    User updatedUser = User.builder()
        .username("mattlol85")
        .email("test@example.com")
        .password("$2a$10$newHashedPassword")
        .build();

    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(updatedUser);

    UpdateProfileResponseDto response = userController.updateProfile(profileRequest);

    assertTrue(response.isSuccess());
    verify(userService, times(1)).updateUser(any(UpdateUserRequestDto.class));
  }

  @Test
  void loginShouldIncludeBoardColorInResponse() {
    LoginRequestDto loginRequest = new LoginRequestDto("mattlol85", "testPassword123");
    User user = User.builder()
        .username("mattlol85")
        .email("test@example.com")
        .password("$2a$10$hashedPassword")
        .boardColor("hsl(200,72%,50%)")
        .build();

    when(userService.verifyPassword("mattlol85", "testPassword123")).thenReturn(true);
    when(userService.readByUsername("mattlol85")).thenReturn(user);
    when(jwtUtil.generateToken("mattlol85")).thenReturn("mock-jwt-token");

    LoginResponseDto response = userController.login(loginRequest);

    assertTrue(response.isSuccess());
    assertEquals("hsl(200,72%,50%)", response.getBoardColor(),
        "Login response must include the user's boardColor");
  }

  @Test
  void updateProfileShouldIncludeBoardColorInResponse() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateProfileRequestDto profileRequest =
        new UpdateProfileRequestDto("mattlol85", "test@example.com", null);

    User updatedUser = User.builder()
        .username("mattlol85")
        .email("test@example.com")
        .boardColor("hsl(42,72%,50%)")
        .build();

    when(userService.updateUser(any(UpdateUserRequestDto.class))).thenReturn(updatedUser);

    UpdateProfileResponseDto response = userController.updateProfile(profileRequest);

    assertTrue(response.isSuccess());
    assertEquals("hsl(42,72%,50%)", response.getBoardColor(),
        "Update profile response must include the user's boardColor");
  }

  @Test
  void shouldReturnConflictWhenUsernameDiffersOnlyByCase() {
    UserDTO userDTO = new UserDTO("MattLol85", "test@example.com", "testPassword");
    when(userRepository.findByUsername("mattlol85")).thenReturn(new User());

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.createUser(userDTO));

    assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
    assertEquals("Username already taken", exception.getReason());
    verify(userService, never()).saveUser(any(User.class));
  }

  @Test
  void shouldLoginWithDifferentCasing() {
    LoginRequestDto loginRequest = new LoginRequestDto("MattLol85", "testPassword123");
    User user =
        User.builder()
            .username("mattlol85")
            .email("test@example.com")
            .password("$2a$10$hashedPassword")
            .build();

    when(userService.verifyPassword("MattLol85", "testPassword123")).thenReturn(true);
    when(userService.readByUsername("MattLol85")).thenReturn(user);
    when(jwtUtil.generateToken(eq("mattlol85"), any(), eq(0))).thenReturn("mock-jwt-token");

    LoginResponseDto response = userController.login(loginRequest);

    assertTrue(response.isSuccess());
    assertEquals("mattlol85", response.getUsername());
    verify(jwtUtil, times(1)).generateToken(eq("mattlol85"), any(), eq(0));
  }

  @Test
  void shouldRejectRenameToExistingUsernameIgnoringCase() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateProfileRequestDto profileRequest =
        new UpdateProfileRequestDto("ZMat", "test@example.com", null);
    when(userRepository.findByUsername("zmat")).thenReturn(new User());

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.updateProfile(profileRequest));

    assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
    assertEquals("Username already taken", exception.getReason());
    verify(userService, never()).updateUser(any(UpdateUserRequestDto.class));
  }

  @Test
  void shouldRejectPatchRenameToExistingUsernameIgnoringCase() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateUserRequestDto updateUserRequestDto = new UpdateUserRequestDto(null, "ZMat", null, null);
    when(userRepository.findByUsername("zmat")).thenReturn(new User());

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.updateUser(updateUserRequestDto));

    assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
    assertEquals("Username already taken", exception.getReason());
    verify(userService, never()).updateUser(any(UpdateUserRequestDto.class));
  }

  @Test
  void shouldRejectRenameToReservedName() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    UpdateProfileRequestDto profileRequest =
        new UpdateProfileRequestDto("Admin-API-Key", "test@example.com", null);

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.updateProfile(profileRequest));

    assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    assertEquals("Username is reserved", exception.getReason());
    verify(userService, never()).updateUser(any(UpdateUserRequestDto.class));
  }

  @Test
  void shouldAllowRenameThatOnlyChangesCaseOfOwnName() {
    UsernamePasswordAuthenticationToken auth =
        new UsernamePasswordAuthenticationToken("mattlol85", null, null);
    SecurityContextHolder.getContext().setAuthentication(auth);

    // Only the case of the caller's own name changes, so nothing is left to update.
    UpdateProfileRequestDto profileRequest = new UpdateProfileRequestDto("MattLol85", null, null);

    ResponseStatusException exception =
        assertThrows(ResponseStatusException.class, () -> userController.updateProfile(profileRequest));

    assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    assertEquals("No fields to update", exception.getReason());
    verify(userService, never()).updateUser(any(UpdateUserRequestDto.class));
  }

  @Test
  void shouldMapDuplicateKeyToConflict() {
    GlobalExceptionHandler handler = new GlobalExceptionHandler(mock(FitzNetMetrics.class));

    ResponseEntity<Map<String, Object>> response =
        handler.handleDuplicateKey(new DuplicateKeyException("E11000 duplicate key error"));

    assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
    assertEquals(false, response.getBody().get("success"));
    assertEquals("Username already taken", response.getBody().get("message"));
    assertEquals(409, response.getBody().get("status"));
  }

  @Test
  void shouldNotIssueTokenWhenLoginNeedsPasswordChange() {
    when(userService.verifyPassword("mattlol85", "temp-pass")).thenReturn(true);
    when(userService.readByUsername("mattlol85"))
        .thenReturn(User.builder().username("mattlol85").mustChangePassword(true).build());

    LoginResponseDto response = userController.login(new LoginRequestDto("mattlol85", "temp-pass"));

    assertFalse(response.isSuccess());
    assertTrue(response.isPasswordChangeRequired());
    assertEquals("mattlol85", response.getUsername());
    assertNull(response.getToken());
    verify(jwtUtil, never()).generateToken(any(), any(), anyInt());
  }

  @Test
  void shouldSignInWithNewSessionVersionAfterChangingPassword() {
    User updated =
        User.builder().username("mattlol85").email("m@example.com").sessionVersion(2).build();
    when(userService.changePassword("mattlol85", "temp-pass", "brandNew123")).thenReturn(updated);
    when(jwtUtil.generateToken(eq("mattlol85"), any(), eq(2))).thenReturn("fresh-token");

    LoginResponseDto response =
        userController.changePassword(
            new ChangePasswordRequestDto("mattlol85", "temp-pass", "brandNew123"));

    assertTrue(response.isSuccess());
    assertFalse(response.isPasswordChangeRequired());
    assertEquals("fresh-token", response.getToken());
  }

  @Test
  void shouldRejectChangePasswordWithWrongCurrentPassword() {
    when(userService.changePassword("mattlol85", "nope", "brandNew123")).thenReturn(null);

    ResponseStatusException ex =
        assertThrows(
            ResponseStatusException.class,
            () ->
                userController.changePassword(
                    new ChangePasswordRequestDto("mattlol85", "nope", "brandNew123")));

    assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
  }

  @Test
  void shouldRejectShortOrUnchangedNewPassword() {
    ResponseStatusException tooShort =
        assertThrows(
            ResponseStatusException.class,
            () ->
                userController.changePassword(
                    new ChangePasswordRequestDto("mattlol85", "temp-pass", "short")));
    ResponseStatusException unchanged =
        assertThrows(
            ResponseStatusException.class,
            () ->
                userController.changePassword(
                    new ChangePasswordRequestDto("mattlol85", "samePassword", "samePassword")));

    assertEquals(HttpStatus.BAD_REQUEST, tooShort.getStatusCode());
    assertEquals(HttpStatus.BAD_REQUEST, unchanged.getStatusCode());
    verify(userService, never()).changePassword(any(), any(), any());
  }
}
