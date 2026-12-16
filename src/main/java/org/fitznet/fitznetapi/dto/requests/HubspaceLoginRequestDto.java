package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * Body of {@code POST /christmas-tree/hubspace/login}: the HubSpace app's email and password. The
 * password is sent to HubSpace once and never stored or logged.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HubspaceLoginRequestDto {

  @NotBlank(message = "email must not be blank")
  @Size(max = 254, message = "email must be at most 254 characters")
  String email;

  @NotBlank(message = "password must not be blank")
  @Size(max = 200, message = "password must be at most 200 characters")
  @ToString.Exclude
  String password;
}
