package org.fitznet.fitznetapi.service.christmastree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.fitznet.fitznetapi.dto.requests.ChristmasTreeStateRequestDto;
import org.fitznet.fitznetapi.dto.requests.TreeStateValueDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeStatusDto;
import org.fitznet.fitznetapi.dto.responses.TreeStateListDto;
import org.fitznet.fitznetapi.model.ChristmasTreeLink;
import org.fitznet.fitznetapi.repository.ChristmasTreeLinkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ChristmasTreeServiceTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");
  private static final String DEVICES =
      "[{\"id\":\"tree-1\",\"deviceId\":\"abc123\",\"friendlyName\":\"Living Room Tree\","
          + "\"description\":{\"device\":{\"deviceClass\":\"light\",\"model\":\"7.5 ft\"},"
          + "\"functions\":[{\"functionClass\":\"power\",\"functionInstance\":\"light-power\"}]},"
          + "\"state\":{\"values\":[{\"functionClass\":\"power\",\"functionInstance\":\"light-power\","
          + "\"value\":\"on\",\"lastUpdateTime\":1765880000000}]}},"
          + "{\"id\":\"lock-1\",\"friendlyName\":\"Front Door\"}]";

  private ChristmasTreeLinkRepository links;
  private HubspaceClient hubspace;
  private ChristmasTreeService service;
  private final AtomicReference<ChristmasTreeLink> stored = new AtomicReference<>();

  @BeforeEach
  void setUp() {
    links = mock(ChristmasTreeLinkRepository.class);
    hubspace = mock(HubspaceClient.class);
    lenient()
        .when(links.findById(ChristmasTreeLink.SINGLETON_ID))
        .thenAnswer(i -> Optional.ofNullable(stored.get()));
    lenient()
        .when(links.save(any(ChristmasTreeLink.class)))
        .thenAnswer(
            i -> {
              stored.set(i.getArgument(0));
              return i.getArgument(0);
            });
    service = new ChristmasTreeService(links, hubspace, JSON, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static HubspaceClient.Tokens tokens(String bearer, String refresh, Instant expiresAt) {
    return new HubspaceClient.Tokens(bearer, refresh, expiresAt);
  }

  private static HubspaceClient.PendingLogin pendingLogin() {
    return new HubspaceClient.PendingLogin(null, "verifier", Map.of());
  }

  private void linkedTree(Instant bearerExpiresAt) {
    stored.set(
        ChristmasTreeLink.builder()
            .id(ChristmasTreeLink.SINGLETON_ID)
            .hubspaceUsername("me@example.com")
            .refreshToken("refresh-1")
            .bearerToken("bearer-1")
            .bearerExpiresAt(bearerExpiresAt)
            .accountId("acct-1")
            .deviceId("tree-1")
            .deviceName("Living Room Tree")
            .build());
  }

  private static ResponseStatusException status(HttpStatus expected, Runnable call) {
    ResponseStatusException ex = assertThrows(ResponseStatusException.class, call::run);
    assertEquals(expected, ex.getStatusCode());
    return ex;
  }

  @Test
  void shouldWaitForTheEmailedCodeThenLinkTheAccount() {
    HubspaceClient.PendingLogin pending = pendingLogin();
    when(hubspace.login("me@example.com", "pw")).thenReturn(new HubspaceClient.LoginResult(null, pending));

    ChristmasTreeStatusDto waiting = service.login("matt", " me@example.com ", "pw");
    assertTrue(waiting.codePending());
    assertFalse(waiting.linked());
    verify(links, never()).save(any());

    when(hubspace.submitCode(pending, "123456"))
        .thenReturn(tokens("bearer-1", "refresh-1", NOW.plusSeconds(60)));
    when(hubspace.accountId("bearer-1")).thenReturn("acct-1");
    ChristmasTreeStatusDto linked = service.submitCode("matt", " 123456 ");

    assertTrue(linked.linked());
    assertFalse(linked.codePending());
    assertEquals("me@example.com", linked.hubspaceUsername());
    assertEquals("refresh-1", stored.get().getRefreshToken());
    assertEquals("acct-1", stored.get().getAccountId());
    // The code was used up.
    status(HttpStatus.PRECONDITION_FAILED, () -> service.submitCode("matt", "123456"));
  }

  @Test
  void shouldReportAWrongPasswordOrCodeAsABadRequest() {
    when(hubspace.login(anyString(), anyString())).thenThrow(new HubspaceAuthException("nope"));
    status(HttpStatus.BAD_REQUEST, () -> service.login("matt", "me@example.com", "bad"));

    HubspaceClient.PendingLogin pending = pendingLogin();
    reset(hubspace);
    when(hubspace.login(anyString(), anyString())).thenReturn(new HubspaceClient.LoginResult(null, pending));
    service.login("matt", "me@example.com", "pw");
    when(hubspace.submitCode(pending, "000000")).thenThrow(new HubspaceCodeException("Invalid code."));
    assertEquals(
        "Invalid code.",
        status(HttpStatus.BAD_REQUEST, () -> service.submitCode("matt", "000000")).getReason());
    // A wrong code keeps the login waiting.
    assertTrue(service.status(true).codePending());
  }

  @Test
  void shouldHideTheHubspaceEmailAndPendingCodeFromNonAdmins() {
    linkedTree(NOW.plusSeconds(60));
    ChristmasTreeStatusDto status = service.status(false);
    assertTrue(status.linked());
    assertNull(status.hubspaceUsername());
    assertEquals("tree-1", status.deviceId());
    assertFalse(status.canManage());
  }

  @Test
  void shouldRefreshAnExpiredBearerBeforeCallingHubspace() {
    linkedTree(NOW.minusSeconds(1));
    when(hubspace.refresh("refresh-1")).thenReturn(tokens("bearer-2", "refresh-2", NOW.plusSeconds(60)));
    when(hubspace.state("bearer-2", "acct-1", "tree-1"))
        .thenReturn(JSON.readTree("[{\"functionClass\":\"power\",\"value\":\"off\"}]"));

    TreeStateListDto state = service.state();

    assertEquals("off", state.states().get(0).value().asString());
    assertEquals("refresh-2", stored.get().getRefreshToken());
    assertEquals("bearer-2", stored.get().getBearerToken());
  }

  @Test
  void shouldRetryOnceWithAFreshBearerWhenHubspaceSaysTheBearerIsStale() {
    linkedTree(NOW.plusSeconds(60));
    when(hubspace.state("bearer-1", "acct-1", "tree-1")).thenThrow(new HubspaceAuthException("401"));
    when(hubspace.refresh("refresh-1")).thenReturn(tokens("bearer-2", "refresh-2", NOW.plusSeconds(60)));
    when(hubspace.state("bearer-2", "acct-1", "tree-1")).thenReturn(JSON.readTree("[]"));

    assertTrue(service.state().states().isEmpty());
  }

  @Test
  void shouldEndTheLinkWhenHubspaceRefusesTheRefreshToken() {
    linkedTree(NOW.minusSeconds(1));
    when(hubspace.refresh("refresh-1")).thenThrow(new HubspaceAuthException("invalid_grant"));

    status(HttpStatus.PRECONDITION_FAILED, () -> service.state());

    assertNull(stored.get().getRefreshToken());
    assertEquals("tree-1", stored.get().getDeviceId());
    assertFalse(service.status(true).linked());
  }

  @Test
  void shouldNeedALinkedAccountAndAChosenTreeBeforeControl() {
    status(HttpStatus.PRECONDITION_FAILED, () -> service.tree());
    linkedTree(NOW.plusSeconds(60));
    stored.get().setDeviceId(null);
    status(HttpStatus.PRECONDITION_FAILED, () -> service.state());
  }

  @Test
  void shouldChooseOnlyADeviceThatIsOnTheAccount() {
    linkedTree(NOW.plusSeconds(60));
    when(hubspace.metadevices("bearer-1", "acct-1")).thenReturn(JSON.readTree(DEVICES));

    status(HttpStatus.NOT_FOUND, () -> service.selectDevice("matt", "somebody-elses"));
    ChristmasTreeStatusDto chosen = service.selectDevice("matt", "lock-1");

    assertEquals("lock-1", chosen.deviceId());
    assertEquals("Front Door", stored.get().getDeviceName());
  }

  @Test
  void shouldDescribeTheTreeWithItsFunctionsAndStates() {
    linkedTree(NOW.plusSeconds(60));
    when(hubspace.metadevices("bearer-1", "acct-1")).thenReturn(JSON.readTree(DEVICES));

    ChristmasTreeDto tree = service.tree();

    assertEquals("Living Room Tree", tree.device().name());
    assertEquals("abc123", tree.device().deviceId());
    assertEquals("light", tree.device().deviceClass());
    assertEquals("power", tree.functions().get(0).get("functionClass").asString());
    assertEquals("on", tree.states().get(0).value().asString());
    assertEquals(1765880000000L, tree.states().get(0).lastUpdateTime());
  }

  @Test
  @SuppressWarnings("unchecked")
  void shouldSendStatesToTheChosenTreeOnly() {
    linkedTree(NOW.plusSeconds(60));
    JsonNode rgb = JSON.readTree("{\"color-rgb\":{\"r\":255,\"g\":0,\"b\":0}}");
    when(hubspace.putState(eq("bearer-1"), eq("acct-1"), eq("tree-1"), anyList()))
        .thenAnswer(i -> JSON.valueToTree(i.getArgument(3)));

    TreeStateListDto echoed =
        service.setState(
            "matt",
            new ChristmasTreeStateRequestDto(
                List.of(
                    new TreeStateValueDto("color-rgb", " ", rgb),
                    new TreeStateValueDto("power", "light-power", JSON.readTree("\"on\"")))));

    ArgumentCaptor<List<JsonNode>> sent = ArgumentCaptor.forClass(List.class);
    verify(hubspace).putState(eq("bearer-1"), eq("acct-1"), eq("tree-1"), sent.capture());
    assertTrue(sent.getValue().get(0).get("functionInstance").isNull());
    assertEquals(255, sent.getValue().get(0).get("value").get("color-rgb").get("r").asInt());
    assertEquals("light-power", echoed.states().get(1).functionInstance());
  }

  @Test
  void shouldForgetTheTreeWhenADifferentHubspaceAccountIsLinked() {
    linkedTree(NOW.plusSeconds(60));
    when(hubspace.login("other@example.com", "pw"))
        .thenReturn(new HubspaceClient.LoginResult(tokens("b", "r", NOW.plus(Duration.ofMinutes(1))), null));
    when(hubspace.accountId("b")).thenReturn("acct-2");

    ChristmasTreeStatusDto status = service.login("matt", "other@example.com", "pw");

    assertTrue(status.linked());
    assertNull(status.deviceId());
    assertEquals("acct-2", stored.get().getAccountId());
  }

  @Test
  void shouldTurnHubspaceFailuresIntoBadGateway() {
    linkedTree(NOW.plusSeconds(60));
    when(hubspace.metadevices("bearer-1", "acct-1")).thenThrow(new HubspaceException("down"));
    status(HttpStatus.BAD_GATEWAY, () -> service.devices());
  }
}
