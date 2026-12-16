package org.fitznet.fitznetapi.service.christmastree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The HubSpace login handshake and device calls against a local fake of HubSpace's Keycloak and
 * Afero servers, which checks what the real ones check: session cookies, PKCE and the form codes.
 */
class HubspaceClientTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  private HttpServer server;
  private HubspaceClient client;
  private String base;
  /** Whether the fake asks for an emailed code after the password. */
  private boolean requireCode;
  private final AtomicReference<String> challenge = new AtomicReference<>();
  private final List<String> requests = new ArrayList<>();
  private final AtomicReference<String> lastPut = new AtomicReference<>();

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    base = "http://127.0.0.1:" + server.getAddress().getPort();
    server.createContext("/auth/protocol/openid-connect/auth", this::authPage);
    server.createContext("/auth/login-actions/authenticate", this::authenticate);
    server.createContext("/auth/protocol/openid-connect/token", this::token);
    server.createContext("/api/v1/users/me", this::me);
    server.createContext("/data/v1/accounts/acct-1/metadevices", this::devices);
    server.start();
    client =
        new HubspaceClient(JSON, base + "/auth", base + "/api", base + "/data", Duration.ofSeconds(5));
  }

  @AfterEach
  void tearDown() {
    server.stop(0);
  }

  // ------------------------------------------------------------------------------ fake server

  private void authPage(HttpExchange ex) throws IOException {
    Map<String, String> q = HubspaceClient.query(ex.getRequestURI().toString());
    requests.add("auth " + q.get("client_id") + " " + q.get("code_challenge_method"));
    challenge.set(q.get("code_challenge"));
    ex.getResponseHeaders().add("Set-Cookie", "AUTH_SESSION_ID=sess-1; Path=/auth");
    send(ex, 200, loginForm("kc-form-login", "S1"));
  }

  private void authenticate(HttpExchange ex) throws IOException {
    Map<String, String> q = HubspaceClient.query(ex.getRequestURI().toString());
    Map<String, String> form = HubspaceClient.query("?" + body(ex));
    String cookie = ex.getRequestHeaders().getFirst("Cookie");
    if (cookie == null || !cookie.contains("AUTH_SESSION_ID=sess-1")) {
      send(ex, 400, "<p>Cookie not found</p>");
      return;
    }
    if (form.containsKey("password")) {
      requests.add("password " + q.get("session_code") + " " + q.get("tab_id"));
      if (!"right-pass".equals(form.get("password"))) {
        send(ex, 200, loginForm("kc-form-login", "S1") + feedbackSpan("Invalid username or password."));
        return;
      }
      if (requireCode) {
        send(ex, 200, loginForm("kc-otp-login-form", "S2"));
        return;
      }
      redirectWithCode(ex);
      return;
    }
    requests.add("code " + q.get("session_code") + " " + form.get("emailCode"));
    if (!"123456".equals(form.get("emailCode"))) {
      send(ex, 200, loginForm("kc-otp-login-form", "S3") + feedbackSpan("Invalid code &amp; try again."));
      return;
    }
    redirectWithCode(ex);
  }

  private void redirectWithCode(HttpExchange ex) throws IOException {
    ex.getResponseHeaders().add("Location", "hubspace-app://loginredirect?state=x&code=auth-code-1");
    ex.sendResponseHeaders(302, -1);
    ex.close();
  }

  private void token(HttpExchange ex) throws IOException {
    Map<String, String> form = HubspaceClient.query("?" + body(ex));
    requests.add("token " + form.get("grant_type"));
    if ("authorization_code".equals(form.get("grant_type"))) {
      boolean pkceOk =
          "auth-code-1".equals(form.get("code"))
              && HubspaceClient.challengeFor(form.get("code_verifier")).equals(challenge.get());
      if (!pkceOk) {
        send(ex, 400, "{\"error\":\"invalid_grant\"}");
        return;
      }
      send(ex, 200, tokens("bearer-1", "refresh-1"));
      return;
    }
    if ("refresh-1".equals(form.get("refresh_token"))) {
      send(ex, 200, tokens("bearer-2", "refresh-2"));
      return;
    }
    send(ex, 400, "{\"error\":\"invalid_grant\",\"error_description\":\"Token is not active\"}");
  }

  private void me(HttpExchange ex) throws IOException {
    if (!"Bearer bearer-1".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
      send(ex, 401, "{}");
      return;
    }
    send(ex, 200, "{\"accountAccess\":[{\"account\":{\"accountId\":\"acct-1\"}}]}");
  }

  private void devices(HttpExchange ex) throws IOException {
    String path = ex.getRequestURI().getPath();
    requests.add(ex.getRequestMethod() + " " + ex.getRequestURI());
    if (path.endsWith("/metadevices")) {
      send(ex, 200, "[{\"id\":\"tree-1\",\"deviceId\":\"abc123\",\"friendlyName\":\"Tree\"}]");
    } else if ("PUT".equals(ex.getRequestMethod())) {
      String sent = body(ex);
      lastPut.set(sent);
      send(ex, 200, "{\"metadeviceId\":\"tree-1\",\"values\":" + JSON.readTree(sent).get("values") + "}");
    } else {
      send(ex, 200, "{\"metadeviceId\":\"tree-1\",\"values\":[{\"functionClass\":\"power\",\"value\":\"on\"}]}");
    }
  }

  private String loginForm(String id, String sessionCode) {
    return "<html><body><form id=\""
        + id
        + "\" class=\"form\" action=\""
        + base
        + "/auth/login-actions/authenticate?session_code="
        + sessionCode
        + "&amp;execution=E1&amp;client_id=hubspace_android&amp;tab_id=T1\" method=\"post\">"
        + "<input name=\"username\"></form></body></html>";
  }

  private static String feedbackSpan(String text) {
    return "<span class=\"pf-c-form kc-feedback-text\">" + text + "</span>";
  }

  private static String tokens(String bearer, String refresh) {
    return "{\"id_token\":\""
        + bearer
        + "\",\"access_token\":\"a\",\"refresh_token\":\""
        + refresh
        + "\",\"expires_in\":120}";
  }

  private static String body(HttpExchange ex) throws IOException {
    return new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
  }

  private static void send(HttpExchange ex, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    ex.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = ex.getResponseBody()) {
      out.write(bytes);
    }
  }

  // ------------------------------------------------------------------------------ tests

  @Test
  void shouldLogInWithPkceAndTheSessionCookieWhenNoCodeIsNeeded() {
    HubspaceClient.LoginResult result = client.login("me@example.com", "right-pass");

    assertNull(result.pending());
    assertEquals("bearer-1", result.tokens().bearer());
    assertEquals("refresh-1", result.tokens().refreshToken());
    assertTrue(result.tokens().expiresAt().isAfter(Instant.now()));
    assertEquals(
        List.of("auth hubspace_android S256", "password S1 T1", "token authorization_code"),
        requests);
  }

  @Test
  void shouldWaitForTheEmailedCodeAndAcceptARetryAfterAWrongOne() {
    requireCode = true;
    HubspaceClient.LoginResult result = client.login("me@example.com", "right-pass");
    assertNull(result.tokens());
    assertNotNull(result.pending());

    HubspaceCodeException wrong =
        assertThrows(HubspaceCodeException.class, () -> client.submitCode(result.pending(), "000000"));
    assertEquals("Invalid code & try again.", wrong.getMessage());

    HubspaceClient.Tokens tokens = client.submitCode(result.pending(), "123456");
    assertEquals("bearer-1", tokens.bearer());
    // The retry used the session code from the error page's fresh form.
    assertTrue(requests.contains("code S2 000000"));
    assertTrue(requests.contains("code S3 123456"));
  }

  @Test
  void shouldRejectAWrongPassword() {
    assertThrows(HubspaceAuthException.class, () -> client.login("me@example.com", "nope"));
  }

  @Test
  void shouldRefreshTokensAndReportAnEndedSession() {
    assertEquals("bearer-2", client.refresh("refresh-1").bearer());
    assertThrows(HubspaceAuthException.class, () -> client.refresh("refresh-old"));
  }

  @Test
  void shouldReadTheAccountDevicesAndStateAndWriteState() {
    assertEquals("acct-1", client.accountId("bearer-1"));
    assertThrows(HubspaceAuthException.class, () -> client.accountId("stale"));

    JsonNode devices = client.metadevices("bearer-1", "acct-1");
    assertEquals("tree-1", devices.get(0).get("id").asString());
    assertTrue(requests.contains("GET /data/v1/accounts/acct-1/metadevices?expansions=state,capabilities,semantics"));

    assertEquals("on", client.state("bearer-1", "acct-1", "tree-1").get(0).get("value").asString());

    JsonNode value =
        JSON.readTree("{\"functionClass\":\"brightness\",\"functionInstance\":null,\"value\":40}");
    JsonNode echoed = client.putState("bearer-1", "acct-1", "tree-1", List.of(value));
    assertEquals(40, echoed.get(0).get("value").asInt());
    JsonNode sent = JSON.readTree(lastPut.get());
    assertEquals("tree-1", sent.get("metadeviceId").asString());
    assertEquals("brightness", sent.get("values").get(0).get("functionClass").asString());
  }

  @Test
  void shouldParseKeycloakFormsAndFeedback() {
    String html =
        "<form id='other' action='x?session_code=no'></form>"
            + "<FORM method=post ID=\"kc-form-login\" action=\"https://h/a?session_code=a%2Bb&amp;execution=e&amp;tab_id=t\">";
    Map<String, String> codes = HubspaceClient.formCodes(html, "kc-form-login");
    assertEquals("a+b", codes.get("session_code"));
    assertEquals("e", codes.get("execution"));
    assertEquals("t", codes.get("tab_id"));
    assertThrows(HubspaceException.class, () -> HubspaceClient.formCodes("<p>nothing</p>", "kc-form-login"));
    assertNull(HubspaceClient.feedback("<p>fine</p>"));
  }

  @Test
  void shouldBuildAnS256ChallengeFromAnAlphanumericVerifier() {
    String verifier = HubspaceClient.randomVerifier();
    assertTrue(verifier.matches("[a-zA-Z0-9]{40,}"));
    // RFC 7636 appendix B example.
    assertEquals(
        "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
        HubspaceClient.challengeFor("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
  }
}
