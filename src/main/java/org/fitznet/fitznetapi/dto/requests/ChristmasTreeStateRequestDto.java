package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Body of {@code PUT /christmas-tree/tree/state}: states sent to the tree in one command. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChristmasTreeStateRequestDto {

  @NotEmpty(message = "values must not be empty")
  @Size(max = 20, message = "values must have at most 20 entries")
  List<@Valid @NotNull(message = "values must not contain null") TreeStateValueDto> values;
}
