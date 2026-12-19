package org.fitznet.fitznetapi.controller;

import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.fitznet.fitznetapi.config.AdminApiKeyFilter;
import org.fitznet.fitznetapi.dto.InferenceDto.Dashboard;
import org.fitznet.fitznetapi.dto.InferenceDto.Decision;
import org.fitznet.fitznetapi.dto.InferenceDto.Issue;
import org.fitznet.fitznetapi.dto.InferenceDto.Issued;
import org.fitznet.fitznetapi.dto.InferenceDto.Privacy;
import org.fitznet.fitznetapi.dto.InferenceDto.Validation;
import org.fitznet.fitznetapi.service.ai.InferenceAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class InferenceController {
  private static final String AI = "hasAnyAuthority('PERM_AI_USER','PERM_ADMIN')";
  private final InferenceAccess access;
  private final byte[] gatewayToken;

  public InferenceController(InferenceAccess access, @Value("${FITZ_AI_SERVICE_TOKEN:}") String token) {
    this.access = access;
    gatewayToken = token.isBlank() ? null : token.getBytes(StandardCharsets.UTF_8);
  }

  @PreAuthorize(AI)
  @GetMapping("/ai/inference")
  public Dashboard dashboard() {
    return access.dashboard(username());
  }

  @PreAuthorize(AI)
  @PostMapping("/ai/inference/keys")
  public Issued issueKey(@RequestBody @Valid Issue request) {
    return access.issue(username(), request);
  }

  @PreAuthorize(AI)
  @DeleteMapping("/ai/inference/keys/{id}")
  public Dashboard revokeKey(@PathVariable String id) {
    return access.revoke(username(), id);
  }

  @PreAuthorize(AI)
  @PutMapping("/ai/inference/privacy")
  public Dashboard setPrivacy(@RequestBody @Valid Privacy request) {
    return access.privacy(username(), request.communityOptIn());
  }

  @PostMapping("/internal/ai/validate")
  public Decision validate(
      @RequestHeader(value = "X-Fitz-Service-Token", required = false) String serviceToken,
      @RequestHeader(value = "X-Fitz-Inference-Key", required = false) String key,
      @RequestBody(required = false) @Valid Validation request) {
    requireGateway(serviceToken);
    if (request == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Validation body required");
    }
    return access.validate(key, request);
  }

  private void requireGateway(String presented) {
    if (gatewayToken == null || presented == null
        || !MessageDigest.isEqual(gatewayToken, presented.getBytes(StandardCharsets.UTF_8))) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Gateway authentication required");
    }
  }

  private static String username() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth instanceof AdminApiKeyFilter.ApiKeyAuthentication) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "User account required");
    }
    return auth.getName();
  }
}
