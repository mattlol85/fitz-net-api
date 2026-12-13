package org.fitznet.fitznetapi.service;

import io.micrometer.core.instrument.Timer;
import java.security.SecureRandom;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.fitznet.fitznetapi.dto.requests.UpdateUserRequestDto;
import org.fitznet.fitznetapi.metrics.FitzNetMetrics;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.util.UsernameNormalizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
public class UserService {

  /** No 0/O, 1/l/I: the admin reads the temporary password out to the user. */
  private static final String TEMP_PASSWORD_ALPHABET =
      "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";

  private static final int TEMP_PASSWORD_GROUPS = 3;
  private static final int TEMP_PASSWORD_GROUP_LENGTH = 4;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final UserRepository userRepository;
  private final PasswordEncoder passwordEncoder;
  private final FitzNetMetrics fitzNetMetrics;
  private final UsernameRenameCascade renameCascade;

  @Autowired
  public UserService(
      UserRepository userRepository,
      PasswordEncoder passwordEncoder,
      FitzNetMetrics fitzNetMetrics,
      UsernameRenameCascade renameCascade) {
    this.userRepository = userRepository;
    this.passwordEncoder = passwordEncoder;
    this.fitzNetMetrics = fitzNetMetrics;
    this.renameCascade = renameCascade;
  }

  public User saveUser(User user) {
    Timer.Sample sample = fitzNetMetrics.startSample();
    try {
      user.setUsername(UsernameNormalizer.normalize(user.getUsername()));
      log.info("Saving user... - {}", user.getUsername());
      user.setPassword(passwordEncoder.encode(user.getPassword()));
      if (user.getBoardColor() == null || user.getBoardColor().isBlank()) {
        user.setBoardColor(generateBoardColor());
      }
      User savedUser = userRepository.save(user);
      fitzNetMetrics.recordUserOperation("create", "success", sample);
      return savedUser;
    } catch (RuntimeException ex) {
      fitzNetMetrics.recordUserOperation("create", "error", sample);
      throw ex;
    }
  }

  /**
   * Generates a vibrant HSL color that is visible on both light and dark backgrounds.
   * Saturation 72%, lightness 50% ensures rich color without being too pale or too dark.
   */
  private String generateBoardColor() {
    int hue = ThreadLocalRandom.current().nextInt(360);
    return String.format("hsl(%d,72%%,50%%)", hue);
  }

  public void deleteUser(String username) {
    Timer.Sample sample = fitzNetMetrics.startSample();
    try {
      String normalized = UsernameNormalizer.normalize(username);
      log.info("Deleting user - {}", normalized);
      userRepository.deleteByUsername(normalized);
      fitzNetMetrics.recordUserOperation("delete", "success", sample);
    } catch (RuntimeException ex) {
      fitzNetMetrics.recordUserOperation("delete", "error", sample);
      throw ex;
    }
  }

  public User readByUsername(String username) {
    return userRepository.findByUsername(UsernameNormalizer.normalize(username));
  }

  public User updateUser(UpdateUserRequestDto updateRequest) {
    Timer.Sample sample = fitzNetMetrics.startSample();
    try {
      if (updateRequest.getUsername() != null) {
        updateRequest.setUsername(UsernameNormalizer.normalize(updateRequest.getUsername()));
      }
      if (updateRequest.getUpdatedUsername() != null) {
        updateRequest.setUpdatedUsername(
            UsernameNormalizer.normalize(updateRequest.getUpdatedUsername()));
      }
      String from = updateRequest.getUsername();
      String to = updateRequest.getUpdatedUsername();
      boolean renaming = to != null && !to.equals(from);
      if (renaming && renameCascade.hasOwnedData(to)) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Username already taken");
      }

      log.info("Updating user: {}", from);
      User updatedUser = userRepository.findAndModifyUser(updateRequest);

      if (updatedUser == null) {
        log.warn("User not found or no fields to update: {}", from);
        fitzNetMetrics.recordUserOperation("update", "no_update", sample);
        return null;
      }

      // Owned data is keyed by username: move it too, or the user loses it.
      if (renaming) {
        renameCascade.cascade(from, to);
      }

      fitzNetMetrics.recordUserOperation("update", "success", sample);
      log.info("User updated successfully: {}", updateRequest.getUsername());
      return updatedUser;
    } catch (RuntimeException ex) {
      fitzNetMetrics.recordUserOperation("update", "error", sample);
      throw ex;
    }
  }

  public boolean verifyPassword(String username, String rawPassword) {
    Timer.Sample sample = fitzNetMetrics.startSample();
    try {
      String normalized = UsernameNormalizer.normalize(username);
      log.info("Verifying password for user: {}", normalized);
      User user = userRepository.findByUsername(normalized);
      if (user == null) {
        log.warn("User not found: {}", normalized);
        fitzNetMetrics.recordUserOperation("login", "user_not_found", sample);
        return false;
      }

      boolean passwordMatches = passwordEncoder.matches(rawPassword, user.getPassword());
      fitzNetMetrics.recordUserOperation(
          "login", passwordMatches ? "success" : "invalid_credentials", sample);
      return passwordMatches;
    } catch (RuntimeException ex) {
      fitzNetMetrics.recordUserOperation("login", "error", sample);
      throw ex;
    }
  }

  /**
   * Admin reset: replaces the password with a generated temporary one, requires a change at next
   * sign-in and invalidates every JWT issued so far. Returns the temporary password (stored only as
   * a hash), or null when the user does not exist.
   */
  public String resetPassword(String username) {
    Timer.Sample sample = fitzNetMetrics.startSample();
    try {
      String normalized = UsernameNormalizer.normalize(username);
      String temporaryPassword = generateTemporaryPassword();
      User user =
          userRepository.resetPassword(normalized, passwordEncoder.encode(temporaryPassword));
      fitzNetMetrics.recordUserOperation(
          "password_reset", user == null ? "not_found" : "success", sample);
      if (user == null) {
        return null;
      }
      log.info("Password reset for user: {}", normalized);
      return temporaryPassword;
    } catch (RuntimeException ex) {
      fitzNetMetrics.recordUserOperation("password_reset", "error", sample);
      throw ex;
    }
  }

  /**
   * Sets a new password after checking the current one, and clears the change-required flag.
   * Returns the updated user, or null when the username or current password is wrong.
   */
  public User changePassword(String username, String currentPassword, String newPassword) {
    Timer.Sample sample = fitzNetMetrics.startSample();
    try {
      String normalized = UsernameNormalizer.normalize(username);
      User user = userRepository.findByUsername(normalized);
      if (user == null || !passwordEncoder.matches(currentPassword, user.getPassword())) {
        fitzNetMetrics.recordUserOperation("change_password", "invalid_credentials", sample);
        return null;
      }
      User updated =
          userRepository.completePasswordChange(normalized, passwordEncoder.encode(newPassword));
      fitzNetMetrics.recordUserOperation(
          "change_password", updated == null ? "not_found" : "success", sample);
      log.info("Password changed for user: {}", normalized);
      return updated;
    } catch (RuntimeException ex) {
      fitzNetMetrics.recordUserOperation("change_password", "error", sample);
      throw ex;
    }
  }

  static String generateTemporaryPassword() {
    StringBuilder password = new StringBuilder();
    for (int group = 0; group < TEMP_PASSWORD_GROUPS; group++) {
      if (group > 0) {
        password.append('-');
      }
      for (int i = 0; i < TEMP_PASSWORD_GROUP_LENGTH; i++) {
        password.append(
            TEMP_PASSWORD_ALPHABET.charAt(RANDOM.nextInt(TEMP_PASSWORD_ALPHABET.length())));
      }
    }
    return password.toString();
  }

  public User setPermissions(String username, Collection<String> permissions) {
    String normalized = UsernameNormalizer.normalize(username);
    return updatePermissions("set_permissions", () -> userRepository.setPermissions(normalized, permissions));
  }

  public User addPermission(String username, String permission) {
    String normalized = UsernameNormalizer.normalize(username);
    return updatePermissions("add_permission", () -> userRepository.addPermission(normalized, permission));
  }

  public User removePermission(String username, String permission) {
    String normalized = UsernameNormalizer.normalize(username);
    return updatePermissions("remove_permission", () -> userRepository.removePermission(normalized, permission));
  }

  private User updatePermissions(String operation, Supplier<User> action) {
    Timer.Sample sample = fitzNetMetrics.startSample();
    try {
      User user = action.get();
      fitzNetMetrics.recordUserOperation(operation, user == null ? "not_found" : "success", sample);
      return user;
    } catch (RuntimeException ex) {
      fitzNetMetrics.recordUserOperation(operation, "error", sample);
      throw ex;
    }
  }

  public List<User> findAll() {
    return userRepository.findAll();
  }
}
