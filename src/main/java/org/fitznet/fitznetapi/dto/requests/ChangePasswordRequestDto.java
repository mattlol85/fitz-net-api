package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** Public: proves the current (often temporary) password and sets a new one. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = {"currentPassword", "newPassword"})
public class ChangePasswordRequestDto {
  @NotBlank String username;
  @NotBlank String currentPassword;
  @NotBlank String newPassword;
}
