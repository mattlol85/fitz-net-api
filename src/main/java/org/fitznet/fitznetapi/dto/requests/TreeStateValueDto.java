package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;

/**
 * One HubSpace state to write, e.g. {@code {functionClass: "power", functionInstance:
 * "light-power", value: "on"}}. {@code value} is any JSON (a string, a number, or an object such
 * as {@code {"color-rgb": {"r": 255, "g": 0, "b": 0}}}).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TreeStateValueDto {

  @NotBlank(message = "functionClass must not be blank")
  @Size(max = 80, message = "functionClass must be at most 80 characters")
  String functionClass;

  @Size(max = 80, message = "functionInstance must be at most 80 characters")
  String functionInstance;

  JsonNode value;
}
