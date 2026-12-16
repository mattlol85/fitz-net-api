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
 * The one HubSpace account linked to Fitz-Net and the device on it that is the Christmas tree.
 * There is a single document ({@link #SINGLETON_ID}). The refresh token is a secret: it is never
 * returned by any endpoint or logged.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
@Document("christmas_tree")
public class ChristmasTreeLink {

  public static final String SINGLETON_ID = "hubspace";

  @Id String id;

  /** The HubSpace login email. */
  String hubspaceUsername;
  String refreshToken;
  /** Short-lived bearer (the OpenID id token) and when to refresh it. */
  String bearerToken;
  Instant bearerExpiresAt;
  String accountId;

  /** The tree's HubSpace metadevice id, or null until one is chosen. */
  String deviceId;
  String deviceName;

  Instant linkedAt;
  Instant updatedAt;
}
