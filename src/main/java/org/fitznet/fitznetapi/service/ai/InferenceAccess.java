package org.fitznet.fitznetapi.service.ai;

import static org.fitznet.fitznetapi.dto.InferenceDto.Decision.deny;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.fitznet.fitznetapi.dto.InferenceDto.Dashboard;
import org.fitznet.fitznetapi.dto.InferenceDto.Decision;
import org.fitznet.fitznetapi.dto.InferenceDto.Issue;
import org.fitznet.fitznetapi.dto.InferenceDto.Issued;
import org.fitznet.fitznetapi.dto.InferenceDto.Key;
import org.fitznet.fitznetapi.dto.InferenceDto.Validation;
import org.fitznet.fitznetapi.model.Permissions;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.annotation.Id;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Scope and permission checks are repeated for each new request, including after a password reset. */
@Service
public class InferenceAccess {
  private static final List<String> SCOPES = List.of("models:read", "chat:write");
  private final SecureRandom random = new SecureRandom();
  private final MongoTemplate mongo;
  private final UserRepository users;
  private final int dailyLimit;

  @Document("ai_inference_keys")
  record Credential(@Id String id, String owner, int sessionVersion, String hash,
                    String name, List<String> scopes, Instant createdAt, Instant revokedAt) {
    Key view() { return new Key(id, name, scopes, createdAt, revokedAt); }
  }

  @Document("ai_inference_privacy")
  record Settings(@Id String id, boolean community) {}

  @Document("ai_inference_usage")
  record Usage(@Id String id, int used) {}

  public InferenceAccess(MongoTemplate mongo, UserRepository users,
                         @Value("${FITZ_AI_DAILY_LIMIT:500}") int dailyLimit) {
    this.mongo = mongo;
    this.users = users;
    this.dailyLimit = dailyLimit;
  }

  public Dashboard dashboard(String username) {
    String owner = user(username).getId();
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    var keys = mongo.find(query(where("owner").is(owner))
        .with(Sort.by(Sort.Direction.DESC, "createdAt")), Credential.class);
    var settings = pools(owner);
    var usage = mongo.findById(owner + ":" + today, Usage.class);
    return new Dashboard(keys.stream().map(Credential::view).toList(),
        settings.contains("community"), settings, usage == null ? 0 : usage.used(), dailyLimit,
        today.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
  }

  public Issued issue(String username, Issue input) {
    User owner = user(username);
    var scopes = input.scopes() == null ? SCOPES : input.scopes().stream().distinct().toList();
    if (scopes.isEmpty() || !SCOPES.containsAll(scopes)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported key scope");
    }
    String id = UUID.randomUUID().toString();
    byte[] entropy = new byte[32];
    random.nextBytes(entropy);
    String secret = "fitz_" + id + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
    var key = new Credential(id, owner.getId(), owner.currentSessionVersion(), hash(secret),
        input.name().strip(), scopes, Instant.now(), null);
    mongo.insert(key);
    return new Issued(key.view(), secret);
  }

  public Dashboard revoke(String username, String id) {
    var result = mongo.updateFirst(
        query(where("_id").is(id).and("owner").is(user(username).getId()).and("revokedAt").is(null)),
        new Update().set("revokedAt", Instant.now()).unset("hash"), Credential.class);
    if (result.getMatchedCount() == 0) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No active key found");
    }
    return dashboard(username);
  }

  public Dashboard privacy(String username, boolean community) {
    mongo.save(new Settings(user(username).getId(), community));
    return dashboard(username);
  }

  public Decision validate(String secret, Validation request) {
    if (request.version() != 1 || request.requestId() == null || request.requestId().isBlank()
        || request.scope() == null || !SCOPES.contains(request.scope())
        || secret == null || !secret.matches("fitz_[a-f0-9-]{36}\\.[A-Za-z0-9_-]{43}")) {
      return deny("invalid");
    }
    var key = mongo.findById(secret.substring(5, 41), Credential.class);
    if (key == null || key.revokedAt() != null || key.hash() == null
        || !MessageDigest.isEqual(key.hash().getBytes(StandardCharsets.US_ASCII),
            hash(secret).getBytes(StandardCharsets.US_ASCII))) {
      return deny("invalid");
    }
    User owner = users.findById(key.owner()).orElse(null);
    if (!eligible(owner) || owner.currentSessionVersion() != key.sessionVersion()
        || !key.scopes().contains(request.scope())) {
      return deny("forbidden");
    }
    return admit(owner.getId(), request.scope());
  }

  public Decision admitWebsite(String username) {
    return admit(user(username).getId(), "chat:write");
  }

  private Decision admit(String owner, String scope) {
    String bucket = owner + ":" + LocalDate.now(ZoneOffset.UTC);
    List<String> grants = pools(owner);
    int used;
    if ("chat:write".equals(scope)) {
      if (dailyLimit <= 0) return deny("quota");
      // The _id index makes first-use creation atomic. Every subsequent reservation must
      // satisfy used < limit in the same Mongo operation as the increment. If two requests
      // race to create today's bucket, the loser sees DuplicateKeyException and retries
      // against the now-existing document with upsert(false).
      Usage usage = reserve(bucket);
      if (usage == null) return deny("quota");
      used = usage.used();
    } else {
      Usage usage = mongo.findById(bucket, Usage.class);
      used = usage == null ? 0 : usage.used();
    }
    return new Decision(1, true, null, owner, grants, Math.max(0, dailyLimit - used));
  }

  private Usage reserve(String bucket) {
    try {
      return mongo.findAndModify(
          query(where("_id").is(bucket).and("used").lt(dailyLimit)),
          new Update().inc("used", 1),
          FindAndModifyOptions.options().upsert(true).returnNew(true),
          Usage.class);
    } catch (DuplicateKeyException conflict) {
      return mongo.findAndModify(
          query(where("_id").is(bucket).and("used").lt(dailyLimit)),
          new Update().inc("used", 1),
          FindAndModifyOptions.options().upsert(false).returnNew(true),
          Usage.class);
    }
  }

  private List<String> pools(String owner) {
    var settings = mongo.findById(owner, Settings.class);
    return settings != null && settings.community()
        ? List.of("private", "community") : List.of("private");
  }

  private User user(String username) {
    User owner = users.findByUsername(username);
    if (!eligible(owner)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "AI access required");
    return owner;
  }

  private static boolean eligible(User owner) {
    return owner != null && !owner.requiresPasswordChange() && owner.getPermissions() != null
        && (owner.getPermissions().contains(Permissions.AI_USER)
            || owner.getPermissions().contains(Permissions.ADMIN));
  }

  private static String hash(String secret) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.US_ASCII));
      return Base64.getEncoder().encodeToString(digest);
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
