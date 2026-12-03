package org.fitznet.fitznetapi.dto.responses;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Set;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class LoginResponseDto {
  @JsonProperty("success") boolean success;
  @JsonProperty("message") String message;
  @JsonProperty("username") String username;
  @JsonProperty("email") String email;
  @JsonProperty("token") String token;
  @JsonProperty("boardColor") String boardColor;
  @JsonProperty("permissions") Set<String> permissions;

  /**
   * True when the credentials were right but an admin reset the password: no token is issued until
   * the user sets a new one through {@code POST /user/change-password}.
   */
  @JsonProperty("passwordChangeRequired") boolean passwordChangeRequired;

  /** A successful sign-in. */
  public static LoginResponseDto signedIn(
      String message, String username, String email, String token, String boardColor,
      Set<String> permissions) {
    return new LoginResponseDto(true, message, username, email, token, boardColor, permissions, false);
  }

  /** Right credentials, but the password must be changed first. Carries no token. */
  public static LoginResponseDto passwordChangeRequired(String username) {
    return new LoginResponseDto(
        false, "Password change required", username, null, null, null, Set.of(), true);
  }
}

