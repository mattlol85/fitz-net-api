package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Body of {@code POST /christmas-tree/hubspace/code}: the one-time code HubSpace emailed. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HubspaceCodeRequestDto {

  @NotBlank(message = "code must not be blank")
  @Size(max = 20, message = "code must be at most 20 characters")
  String code;
}
