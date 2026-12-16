package org.fitznet.fitznetapi.service.christmastree;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fitznet.fitznetapi.dto.requests.ChristmasTreeStateRequestDto;
import org.fitznet.fitznetapi.dto.requests.TreeStateValueDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeStatusDto;
import org.fitznet.fitznetapi.dto.responses.HubspaceDeviceDto;
import org.fitznet.fitznetapi.dto.responses.HubspaceDeviceListDto;
import org.fitznet.fitznetapi.dto.responses.TreeStateDto;
import org.fitznet.fitznetapi.dto.responses.TreeStateListDto;
import org.fitznet.fitznetapi.model.ChristmasTreeLink;
import org.fitznet.fitznetapi.repository.ChristmasTreeLinkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The HubSpace Christmas tree: one HubSpace account linked by an admin, one device on it chosen as
 * the tree, and commands to that device only. Users never reach any other device on the account.
 *
 * <p>Errors: 400 for a rejected password or code, 412 when the tree is not set up (no account, no
 * device, an expired HubSpace session, or no login waiting for a code), 502 when HubSpace fails.
 */
@Service
public class ChristmasTreeService {

  private static final Logger log = LoggerFactory.getLogger(ChristmasTreeService.class);

  /** How long a login may wait for its emailed code. */
  static final Duration CODE_TTL = Duration.ofMinutes(10);

  private final ChristmasTreeLinkRepository links;
  private final HubspaceClient hubspace;
  private final ObjectMapper json;
  private final Clock clock;

  /** At most one login waits for a code at a time; held in memory only (it carries cookies). */
  private PendingCode pending;

  private record PendingCode(String email, HubspaceClient.PendingLogin login, Instant expiresAt) {}

  @Autowired
  public ChristmasTreeService(
      ChristmasTreeLinkRepository links, HubspaceClient hubspace, ObjectMapper json) {
    this(links, hubspace, json, Clock.systemUTC());
  }

  ChristmasTreeService(
      ChristmasTreeLinkRepository links, HubspaceClient hubspace, ObjectMapper json, Clock clock) {
    this.links = links;
    this.hubspace = hubspace;
    this.json = json;
    this.clock = clock;
  }

  // --------------------------------------------------------------------------------- setup

  public synchronized ChristmasTreeStatusDto status(boolean canManage) {
    return status(canManage, null);
  }

  private ChristmasTreeStatusDto status(boolean canManage, String message) {
    ChristmasTreeLink link = links.findById(ChristmasTreeLink.SINGLETON_ID).orElse(null);
    boolean linked = link != null && link.getRefreshToken() != null;
    boolean codePending = pending != null && pending.expiresAt().isAfter(clock.instant());
    String deviceId = link == null ? null : link.getDeviceId();
    if (message == null) {
      message =
          !linked
              ? "No HubSpace account is linked yet."
              : deviceId == null ? "Choose which HubSpace device is the tree." : "The tree is ready.";
    }
    return new ChristmasTreeStatusDto(
        true,
        message,
        linked,
        canManage && link != null ? link.getHubspaceUsername() : null,
        canManage && codePending,
        deviceId,
        link == null ? null : link.getDeviceName(),
        canManage);
  }

  /**
   * Logs in to HubSpace. When HubSpace emails a code, the login waits for {@link #submitCode};
   * otherwise the account is linked right away.
   */
  public synchronized ChristmasTreeStatusDto login(String actor, String email, String password) {
    pending = null;
    HubspaceClient.LoginResult result;
    try {
      result = hubspace.login(email.trim(), password);
    } catch (HubspaceAuthException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    } catch (HubspaceException e) {
      throw badGateway(e);
    }
    if (result.pending() != null) {
      pending = new PendingCode(email.trim(), result.pending(), clock.instant().plus(CODE_TTL));
      log.info("{} started linking HubSpace; waiting for the emailed code", actor);
      return status(true, "HubSpace emailed a code. Enter it to finish linking.");
    }
    saveLink(actor, email.trim(), result.tokens());
    return status(true, "HubSpace account linked.");
  }

  public synchronized ChristmasTreeStatusDto submitCode(String actor, String code) {
    if (pending == null || !pending.expiresAt().isAfter(clock.instant())) {
      pending = null;
      throw new ResponseStatusException(
          HttpStatus.PRECONDITION_FAILED, "No login is waiting for a code. Log in again.");
    }
    HubspaceClient.Tokens tokens;
    try {
      tokens = hubspace.submitCode(pending.login(), code.trim());
    } catch (HubspaceCodeException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    } catch (HubspaceAuthException e) {
      pending = null;
      throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, e.getMessage());
    } catch (HubspaceException e) {
      throw badGateway(e);
    }
    String email = pending.email();
    pending = null;
    saveLink(actor, email, tokens);
    return status(true, "HubSpace account linked.");
  }

  private void saveLink(String actor, String email, HubspaceClient.Tokens tokens) {
    String accountId;
    try {
      accountId = hubspace.accountId(tokens.bearer());
    } catch (HubspaceException e) {
      throw badGateway(e);
    }
    Instant now = clock.instant();
    ChristmasTreeLink link =
        links
            .findById(ChristmasTreeLink.SINGLETON_ID)
            .orElseGet(() -> ChristmasTreeLink.builder().id(ChristmasTreeLink.SINGLETON_ID).build());
    if (link.getAccountId() != null && !link.getAccountId().equals(accountId)) {
      // A different HubSpace account: the old tree is not on it.
      link.setDeviceId(null);
      link.setDeviceName(null);
    }
    link.setHubspaceUsername(email);
    link.setRefreshToken(tokens.refreshToken());
    link.setBearerToken(tokens.bearer());
    link.setBearerExpiresAt(tokens.expiresAt());
    link.setAccountId(accountId);
    link.setLinkedAt(now);
    link.setUpdatedAt(now);
    links.save(link);
    log.info("{} linked a HubSpace account to the Christmas tree", actor);
  }

  public synchronized ChristmasTreeStatusDto unlink(String actor) {
    pending = null;
    links.deleteById(ChristmasTreeLink.SINGLETON_ID);
    log.info("{} unlinked the Christmas tree's HubSpace account", actor);
    return status(true, "HubSpace account unlinked.");
  }

  public HubspaceDeviceListDto devices() {
    ChristmasTreeLink link = linkedOrThrow();
    JsonNode all = withBearer(link, bearer -> hubspace.metadevices(bearer, link.getAccountId()));
    List<HubspaceDeviceDto> out = new ArrayList<>();
    for (JsonNode dev : all) {
      out.add(summarize(dev));
    }
    return new HubspaceDeviceListDto(out);
  }

  public synchronized ChristmasTreeStatusDto selectDevice(String actor, String deviceId) {
    ChristmasTreeLink link = linkedOrThrow();
    JsonNode dev = findDevice(link, deviceId.trim());
    HubspaceDeviceDto summary = summarize(dev);
    link.setDeviceId(summary.id());
    link.setDeviceName(summary.name());
    link.setUpdatedAt(clock.instant());
    links.save(link);
    log.info("{} chose HubSpace device {} as the Christmas tree", actor, summary.id());
    return status(true, "“" + summary.name() + "” is now the tree.");
  }

  // --------------------------------------------------------------------------------- control

  public ChristmasTreeDto tree() {
    ChristmasTreeLink link = treeOrThrow();
    JsonNode dev = findDevice(link, link.getDeviceId());
    List<JsonNode> functions = new ArrayList<>();
    dev.path("description").path("functions").forEach(functions::add);
    return new ChristmasTreeDto(
        summarize(dev), functions, states(dev.path("state").path("values")));
  }

  public TreeStateListDto state() {
    ChristmasTreeLink link = treeOrThrow();
    return new TreeStateListDto(
        states(
            withBearer(
                link,
                bearer -> hubspace.state(bearer, link.getAccountId(), link.getDeviceId()))));
  }

  public TreeStateListDto setState(String actor, ChristmasTreeStateRequestDto request) {
    ChristmasTreeLink link = treeOrThrow();
    List<JsonNode> values = new ArrayList<>();
    for (TreeStateValueDto v : request.getValues()) {
      ObjectNode node = json.createObjectNode();
      node.put("functionClass", v.getFunctionClass().trim());
      if (v.getFunctionInstance() == null || v.getFunctionInstance().isBlank()) {
        node.putNull("functionInstance");
      } else {
        node.put("functionInstance", v.getFunctionInstance().trim());
      }
      node.set("value", v.getValue() == null ? NullNode.getInstance() : v.getValue());
      values.add(node);
    }
    JsonNode echoed =
        withBearer(
            link,
            bearer -> hubspace.putState(bearer, link.getAccountId(), link.getDeviceId(), values));
    log.info(
        "{} sent {} to the Christmas tree",
        actor,
        values.stream().map(v -> v.path("functionClass").asString("")).toList());
    return new TreeStateListDto(states(echoed));
  }

  // --------------------------------------------------------------------------------- helpers

  private ChristmasTreeLink linkedOrThrow() {
    ChristmasTreeLink link = links.findById(ChristmasTreeLink.SINGLETON_ID).orElse(null);
    if (link == null || link.getRefreshToken() == null) {
      throw new ResponseStatusException(
          HttpStatus.PRECONDITION_FAILED, "No HubSpace account is linked yet.");
    }
    return link;
  }

  private ChristmasTreeLink treeOrThrow() {
    ChristmasTreeLink link = linkedOrThrow();
    if (link.getDeviceId() == null) {
      throw new ResponseStatusException(
          HttpStatus.PRECONDITION_FAILED, "The tree hasn't been chosen yet.");
    }
    return link;
  }

  private JsonNode findDevice(ChristmasTreeLink link, String id) {
    JsonNode all = withBearer(link, bearer -> hubspace.metadevices(bearer, link.getAccountId()));
    for (JsonNode dev : all) {
      if (id.equals(dev.path("id").asString(""))) {
        return dev;
      }
    }
    throw new ResponseStatusException(
        HttpStatus.NOT_FOUND, "That device isn't on the linked HubSpace account.");
  }

  /**
   * Runs {@code call} with a fresh bearer. A 401 from HubSpace forces one refresh and one retry; a
   * refused refresh ends the link (the admin must link again).
   */
  private <T> T withBearer(ChristmasTreeLink link, Function<String, T> call) {
    try {
      try {
        return call.apply(bearer(link, false));
      } catch (HubspaceAuthException expired) {
        return call.apply(bearer(link, true));
      }
    } catch (HubspaceAuthException e) {
      throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, e.getMessage());
    } catch (HubspaceException e) {
      throw badGateway(e);
    }
  }

  private synchronized String bearer(ChristmasTreeLink cached, boolean force) {
    ChristmasTreeLink link = links.findById(ChristmasTreeLink.SINGLETON_ID).orElse(cached);
    if (link.getRefreshToken() == null) {
      throw new HubspaceAuthException("HubSpace session ended. An admin needs to link it again.");
    }
    boolean fresh =
        link.getBearerToken() != null
            && link.getBearerExpiresAt() != null
            && link.getBearerExpiresAt().isAfter(clock.instant());
    if (fresh && !force) {
      return link.getBearerToken();
    }
    HubspaceClient.Tokens tokens;
    try {
      tokens = hubspace.refresh(link.getRefreshToken());
    } catch (HubspaceAuthException e) {
      link.setRefreshToken(null);
      link.setBearerToken(null);
      link.setBearerExpiresAt(null);
      link.setUpdatedAt(clock.instant());
      links.save(link);
      log.warn("HubSpace refused the Christmas tree's refresh token; the link needs redoing");
      throw new HubspaceAuthException("HubSpace session ended. An admin needs to link it again.");
    }
    link.setRefreshToken(tokens.refreshToken());
    link.setBearerToken(tokens.bearer());
    link.setBearerExpiresAt(tokens.expiresAt());
    link.setUpdatedAt(clock.instant());
    links.save(link);
    return tokens.bearer();
  }

  static HubspaceDeviceDto summarize(JsonNode dev) {
    JsonNode desc = dev.path("description");
    JsonNode info = desc.path("device");
    String name =
        firstNonBlank(
            text(dev, "friendlyName"), text(info, "defaultName"), "Unnamed device");
    List<String> children = new ArrayList<>();
    dev.path("children").forEach(c -> children.add(c.asString("")));
    return new HubspaceDeviceDto(
        text(dev, "id"),
        text(dev, "deviceId"),
        name,
        firstNonBlank(text(info, "deviceClass"), text(dev, "typeId")),
        text(info, "model"),
        text(info, "manufacturerName"),
        text(desc, "defaultImage"),
        children);
  }

  private static List<TreeStateDto> states(JsonNode values) {
    List<TreeStateDto> out = new ArrayList<>();
    for (JsonNode s : values) {
      String fc = text(s, "functionClass");
      if (fc == null) {
        continue;
      }
      JsonNode updated = s.path("lastUpdateTime");
      out.add(
          new TreeStateDto(
              fc,
              text(s, "functionInstance"),
              s.has("value") ? s.get("value") : NullNode.getInstance(),
              updated.isNumber() ? updated.asLong() : null));
    }
    return out;
  }

  private static String text(JsonNode node, String field) {
    JsonNode v = node.path(field);
    return v.isMissingNode() || v.isNull() ? null : v.asString("");
  }

  private static String firstNonBlank(String... values) {
    for (String v : values) {
      if (v != null && !v.isBlank()) {
        return v;
      }
    }
    return null;
  }

  private static ResponseStatusException badGateway(HubspaceException e) {
    return new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage());
  }
}
