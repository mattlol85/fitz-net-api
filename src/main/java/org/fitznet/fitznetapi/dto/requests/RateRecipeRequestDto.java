package org.fitznet.fitznetapi.dto.requests;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Body of {@code PUT /recipes/{id}/rating}: 0.5 to 3 stars in half-star steps, or null to clear the
 * rating. The service checks the range and the step.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RateRecipeRequestDto {

  Double rating;
}
