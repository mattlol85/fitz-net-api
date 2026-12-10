package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Body of {@code POST /fridge} and {@code PUT /fridge/{id}} (a PUT replaces the item; its
 * {@code createdAt} never changes). {@code expiresOn} is a calendar date, {@code yyyy-MM-dd}.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FridgeItemRequestDto {

  @NotBlank(message = "name must not be blank")
  @Size(max = 80, message = "name must be at most 80 characters")
  String name;

  @Size(max = 40, message = "quantity must be at most 40 characters")
  String quantity;

  @NotBlank(message = "expiresOn must not be blank")
  @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}", message = "expiresOn must be a date like 2026-12-31")
  String expiresOn;
}
