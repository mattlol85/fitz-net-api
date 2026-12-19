package org.fitznet.fitznetapi.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class InferenceDto {
  private InferenceDto() {}

  public record Issue(@NotBlank @Size(max = 64) String name, List<@NotBlank String> scopes) {}

  public record Privacy(@NotNull Boolean communityOptIn) {}

  public record Key(String id, String name, List<String> scopes, Instant createdAt, Instant revokedAt) {}

  public record Issued(Key key, String secret) {
    @Override public String toString() { return "Issued[redacted]"; }
  }

  public record Dashboard(
      List<Key> keys, boolean communityOptIn, List<String> poolIds, int usedRequests,
      int dailyLimit, Instant resetsAt) {}

  public record Validation(int version, String requestId, String scope) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Decision(
      int version, boolean allowed, String reason, String subjectId,
      List<String> poolIds, Integer remainingRequests) {
    public static Decision deny(String reason) {
      return new Decision(1, false, reason, null, null, null);
    }
  }
}
