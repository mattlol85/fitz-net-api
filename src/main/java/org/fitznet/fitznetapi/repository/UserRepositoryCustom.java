package org.fitznet.fitznetapi.repository;

import java.util.Collection;
import org.fitznet.fitznetapi.dto.requests.UpdateUserRequestDto;
import org.fitznet.fitznetapi.model.User;

public interface UserRepositoryCustom {
  User findAndModifyUser(UpdateUserRequestDto updateRequest);

  /** Replace the permission set; returns the updated user or null if not found. */
  User setPermissions(String username, Collection<String> permissions);

  User addPermission(String username, String permission);

  User removePermission(String username, String permission);

  /**
   * Admin reset: store the (already hashed) temporary password, require a change at next sign-in
   * and bump the session version so existing JWTs stop working. Returns the updated user or null if not found.
   */
  User resetPassword(String username, String passwordHash);

  /** Store a new (already hashed) password and clear the change-required flag. */
  User completePasswordChange(String username, String passwordHash);

  /** Revoke a permission from every user (used when a permission is deleted). */
  void removePermissionFromAll(String permission);
}

