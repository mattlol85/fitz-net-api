package org.fitznet.fitznetapi.dto.responses;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * The one time the temporary password is shown. The admin passes it on; the user must replace it
 * at their next sign-in.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = "temporaryPassword")
public class PasswordResetResponseDto {
  String username;
  String temporaryPassword;
}
