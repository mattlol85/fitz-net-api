package org.fitznet.fitznetapi.model;

import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One item in a user's fridge (Lori-Net's expiration tracker). Every user has their own fridge;
 * {@code ownerUsername} scopes every query.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
@Document("fridge_items")
public class FridgeItem {

  @Id String id;

  String ownerUsername;
  String name;
  /** Free text ("2", "half a carton"), or null. */
  String quantity;
  /**
   * The expiration date as an ISO calendar date ({@code yyyy-MM-dd}). Stored as a string, not a
   * Mongo date, so it never shifts with a time zone, and it still sorts in date order.
   */
  String expiresOn;
  /** The "date added": set by the server on create and never changed. */
  Instant createdAt;
  Instant updatedAt;
}
