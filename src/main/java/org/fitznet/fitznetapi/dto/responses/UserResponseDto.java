package org.fitznet.fitznetapi.dto.responses;

import java.util.Set;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserResponseDto {
  String id;
  String username;
  String email;
  String boardColor;
  Set<String> permissions;
  /** An admin reset the password and the user has not chosen a new one yet. */
  boolean passwordChangeRequired;
}
