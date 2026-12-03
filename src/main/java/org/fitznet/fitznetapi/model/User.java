package org.fitznet.fitznetapi.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import java.util.HashSet;
import java.util.Set;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.AccessLevel;
import lombok.experimental.FieldDefaults;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
@Document("users")
@ToString(exclude = "password")
public class User {

  @Id String id;

  /**
   * Always stored lowercase (see {@code UsernameNormalizer}). Uniqueness is enforced by the
   * {@code username_unique} index created by {@code UsernameIndexInitializer}. Deliberately not
   * annotated with {@code @Indexed} because auto-index creation is disabled.
   */
  String username;
  @JsonIgnore String password;
  String email;

  String boardColor;

  /** Granted {@link Permission} names. Missing in legacy documents, so treat null as empty. */
  @Builder.Default Set<String> permissions = new HashSet<>();

  /**
   * Set when an admin resets the password: the user must choose a new one before they can sign in.
   * Missing in legacy documents, so treat null as false.
   */
  Boolean mustChangePassword;

  /**
   * Bumped by an admin password reset. Every JWT carries the value it was issued with, and one that
   * no longer matches is refused, so a reset ends every session the user already had. Null (legacy
   * documents and users never reset) counts as 0.
   */
  Integer sessionVersion;

  public boolean requiresPasswordChange() {
    return Boolean.TRUE.equals(mustChangePassword);
  }

  public int currentSessionVersion() {
    return sessionVersion == null ? 0 : sessionVersion;
  }
}
