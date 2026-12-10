package org.fitznet.fitznetapi.dto.responses;

import java.time.Instant;
import org.fitznet.fitznetapi.model.FridgeItem;

/** One fridge item. {@code expiresOn} is {@code yyyy-MM-dd}; {@code createdAt} is the date added. */
public record FridgeItemDto(
    String id, String name, String quantity, String expiresOn, Instant createdAt, Instant updatedAt) {

  public static FridgeItemDto from(FridgeItem item) {
    return new FridgeItemDto(
        item.getId(),
        item.getName(),
        item.getQuantity(),
        item.getExpiresOn(),
        item.getCreatedAt(),
        item.getUpdatedAt());
  }
}
