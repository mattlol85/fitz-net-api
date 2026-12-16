package org.fitznet.fitznetapi.service.christmastree;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Talks to the HubSpace (Afero) cloud the way the HubSpace Android app does. Login is Keycloak's
 * OpenID code flow with PKCE: fetch the login form, post the credentials (HubSpace may answer with
 * an emailed one-time code form instead of a redirect), then trade the code for tokens. Device
 * state is a plain JSON REST API. Ported from the {@code aioafero} Python library; this is not an
 * official API. Tokens, codes and passwords never reach a log line.
 */
@Component
public class HubspaceClient {

  private static final Logger log = LoggerFactory.getLogger(HubspaceClient.class);

  static final String CLIENT_ID = "hubspace_android";
  static final String REDIRECT_URI = "hubspace-app://loginredirect";
  static final String API_HOST = "api2.afero.net";
  /** Device data lives here; the Python library reaches it through api2 with this Host header. */
  static final String DATA_HOST = "semantics2.afero.net";
  private static final String USER_AGENT =
      "Mozilla/5.0 (Linux; Android 15; fitznet Build/test; wv) AppleWebKit/537.36 (KHTML, like"
          + " Gecko) Version/4.0 Chrome/138.0.7204.63 Mobile Safari/537.36";
  /** Refresh the bearer this long before HubSpace says it expires. */
  private static final Duration EXPIRY_BUFFER = Duration.ofSeconds(60);

  private static final Pattern FORM =
      Pattern.compile("<form\\b[^>]*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
  private static final Pattern ATTR =
      Pattern.compile("([a-zA-Z_:-]+)\\s*=\\s*(\"([^\"]*)\"|'([^']*)')", Pattern.DOTALL);
  private static final Pattern KC_ERROR =
      Pattern.compile(
          "<span[^>]*class=\"[^\"]*kc-feedback-text[^\"]*\"[^>]*>(.*?)</span>",
          Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
  private static final SecureRandom RANDOM = new SecureRandom();

  private final ObjectMapper json;
  private final String authBase;
  private final String apiBase;
  private final String dataBase;
  private final Duration timeout;

  public HubspaceClient(
      ObjectMapper json,
      @Value("${hubspace.auth-base:https://accounts.hubspaceconnect.com/auth/realms/thd}")
          String authBase,
      @Value("${hubspace.api-base:https://" + API_HOST + "}") String apiBase,
      @Value("${hubspace.data-base:https://" + DATA_HOST + "}") String dataBase,
      @Value("${hubspace.timeout:20s}") Duration timeout) {
    this.json = json;
    this.authBase = authBase;
    this.apiBase = apiBase;
    this.dataBase = dataBase;
    this.timeout = timeout;
  }

  /** Bearer + refresh tokens from the token endpoint. The bearer is the OpenID id token. */
  public record Tokens(String bearer, String refreshToken, Instant expiresAt) {}

  /**
   * A login paused at HubSpace's emailed-code form. Holds the session cookies, the form's codes and
   * the PKCE verifier, so it must stay in memory only and be dropped once used.
   */
  public static final class PendingLogin {
    private final HttpClient http;
    private final String verifier;
    private Map<String, String> formParams;
    private final Instant startedAt = Instant.now();

    PendingLogin(HttpClient http, String verifier, Map<String, String> formParams) {
      this.http = http;
      this.verifier = verifier;
      this.formParams = formParams;
    }

    public Instant startedAt() {
      return startedAt;
    }
  }

  /** The result of {@link #login}: tokens, or a pending login waiting for the emailed code. */
  public record LoginResult(Tokens tokens, PendingLogin pending) {}

  // --------------------------------------------------------------------------------- login

  public LoginResult login(String username, String password) {
    HttpClient http = newLoginClient();
    String verifier = randomVerifier();
    String challenge = challengeFor(verifier);

    Map<String, String> authParams = new LinkedHashMap<>();
    authParams.put("response_type", "code");
    authParams.put("client_id", CLIENT_ID);
    authParams.put("redirect_uri", REDIRECT_URI);
    authParams.put("code_challenge", challenge);
    authParams.put("code_challenge_method", "S256");
    authParams.put("scope", "openid offline_access");
    HttpResponse<String> page =
        send(http, get(authBase + "/protocol/openid-connect/auth?" + form(authParams)), "login page");
    if (page.statusCode() == 302 || page.statusCode() == 303) {
      return new LoginResult(exchangeCode(codeFrom(page), verifier), null);
    }
    if (page.statusCode() != 200) {
      throw new HubspaceException("HubSpace's login page answered " + page.statusCode());
    }

    Map<String, String> creds = new LinkedHashMap<>();
    creds.put("username", username);
    creds.put("password", password);
    creds.put("credentialId", "");
    HttpResponse<String> res =
        send(http, postForm(authenticateUrl(formCodes(page.body(), "kc-form-login")), creds), "login");
    if (res.body() != null && res.body().contains("kc-otp-login-form")) {
      return new LoginResult(null, new PendingLogin(http, verifier, formCodes(res.body(), "kc-otp-login-form")));
    }
    if (res.statusCode() != 302 && res.statusCode() != 303) {
      throw new HubspaceAuthException("HubSpace rejected that email or password.");
    }
    return new LoginResult(exchangeCode(codeFrom(res), verifier), null);
  }

  /** Finishes a login with the emailed code. A wrong code throws and leaves {@code pending} usable. */
  public Tokens submitCode(PendingLogin pending, String code) {
    Map<String, String> body = new LinkedHashMap<>();
    body.put("action", "submit");
    body.put("flowName", "doLogIn");
    body.put("emailCode", code);
    HttpResponse<String> res =
        send(pending.http, postForm(authenticateUrl(pending.formParams), body), "login code");
    if (res.statusCode() != 302 && res.statusCode() != 303) {
      String reason = feedback(res.body());
      try {
        pending.formParams = formCodes(res.body(), "kc-otp-login-form");
      } catch (HubspaceException e) {
        throw new HubspaceAuthException("The login expired. Start again.");
      }
      throw new HubspaceCodeException(reason == null ? "That code didn't work." : reason);
    }
    return exchangeCode(codeFrom(res), pending.verifier);
  }

  public Tokens refresh(String refreshToken) {
    Map<String, String> body = new LinkedHashMap<>();
    body.put("grant_type", "refresh_token");
    body.put("refresh_token", refreshToken);
    body.put("scope", "openid email offline_access profile");
    body.put("client_id", CLIENT_ID);
    return tokenRequest(body);
  }

  private Tokens exchangeCode(String code, String verifier) {
    Map<String, String> body = new LinkedHashMap<>();
    body.put("grant_type", "authorization_code");
    body.put("code", code);
    body.put("redirect_uri", REDIRECT_URI);
    body.put("code_verifier", verifier);
    body.put("client_id", CLIENT_ID);
    return tokenRequest(body);
  }

  private Tokens tokenRequest(Map<String, String> body) {
    HttpResponse<String> res =
        send(newApiClient(), postForm(authBase + "/protocol/openid-connect/token", body), "token");
    JsonNode node = parse(res.body(), "token");
    if (res.statusCode() != 200) {
      if ("invalid_grant".equals(node.path("error").asString(""))) {
        throw new HubspaceAuthException("HubSpace ended the session. Link the account again.");
      }
      throw new HubspaceException("HubSpace's token endpoint answered " + res.statusCode());
    }
    String bearer = node.path("id_token").asString("");
    String refresh = node.path("refresh_token").asString("");
    if (bearer.isEmpty() || refresh.isEmpty()) {
      throw new HubspaceException("HubSpace sent no tokens");
    }
    long expiresIn = node.path("expires_in").asLong(120);
    Instant expiresAt = Instant.now().plusSeconds(expiresIn).minus(EXPIRY_BUFFER);
    return new Tokens(bearer, refresh, expiresAt);
  }

  // --------------------------------------------------------------------------------- devices

  public String accountId(String bearer) {
    JsonNode me = api(bearer, "GET", apiBase + "/v1/users/me", null, "account");
    String id = me.path("accountAccess").path(0).path("account").path("accountId").asString("");
    if (id.isEmpty()) {
      throw new HubspaceException("No HubSpace account found for this login");
    }
    return id;
  }

  /** Every metadevice on the account, with state, capabilities and semantics expanded. */
  public JsonNode metadevices(String bearer, String accountId) {
    return api(
        bearer,
        "GET",
        dataBase
            + "/v1/accounts/"
            + seg(accountId)
            + "/metadevices?expansions=state,capabilities,semantics",
        null,
        "devices");
  }

  /** The device's state values. */
  public JsonNode state(String bearer, String accountId, String deviceId) {
    return api(
            bearer,
            "GET",
            dataBase + "/v1/accounts/" + seg(accountId) + "/metadevices/" + seg(deviceId) + "/state",
            null,
            "state")
        .path("values");
  }

  /** Writes state values and returns what HubSpace echoes back. */
  public JsonNode putState(String bearer, String accountId, String deviceId, List<JsonNode> values) {
    ObjectNode payload = json.createObjectNode();
    payload.put("metadeviceId", deviceId);
    payload.putArray("values").addAll(values);
    return api(
            bearer,
            "PUT",
            dataBase + "/v1/accounts/" + seg(accountId) + "/metadevices/" + seg(deviceId) + "/state",
            json.writeValueAsString(payload),
            "update")
        .path("values");
  }

  private JsonNode api(String bearer, String method, String url, String body, String what) {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(timeout)
            .header("User-Agent", USER_AGENT)
            .header("Authorization", "Bearer " + bearer);
    if (body == null) {
      b.method(method, HttpRequest.BodyPublishers.noBody());
    } else {
      b.header("Content-Type", "application/json; charset=utf-8")
          .method(method, HttpRequest.BodyPublishers.ofString(body));
    }
    HttpClient http = newApiClient();
    for (int attempt = 1; ; attempt++) {
      HttpResponse<String> res = send(http, b.build(), what);
      int status = res.statusCode();
      if ((status == 429 || status == 503 || status == 504) && attempt < 3) {
        sleep(Duration.ofMillis(400L * attempt));
        continue;
      }
      if (status == 401) {
        throw new HubspaceAuthException("HubSpace ended the session. Link the account again.");
      }
      if (status >= 400) {
        log.warn("HubSpace {} answered {}", what, status);
        throw new HubspaceException("HubSpace answered " + status + " to the " + what + " request");
      }
      return res.body() == null || res.body().isBlank()
          ? json.createObjectNode()
          : parse(res.body(), what);
    }
  }

  // --------------------------------------------------------------------------------- helpers

  private HttpClient newLoginClient() {
    return HttpClient.newBuilder()
        .connectTimeout(timeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
        .build();
  }

  private HttpClient newApiClient() {
    return HttpClient.newBuilder()
        .connectTimeout(timeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  private HttpRequest get(String url) {
    return HttpRequest.newBuilder(URI.create(url))
        .timeout(timeout)
        .header("User-Agent", USER_AGENT)
        .GET()
        .build();
  }

  private HttpRequest postForm(String url, Map<String, String> fields) {
    return HttpRequest.newBuilder(URI.create(url))
        .timeout(timeout)
        .header("User-Agent", USER_AGENT)
        .header("Content-Type", "application/x-www-form-urlencoded")
        .header("X-Requested-With", "io.afero.partner.hubspace")
        .POST(HttpRequest.BodyPublishers.ofString(form(fields)))
        .build();
  }

  private String authenticateUrl(Map<String, String> codes) {
    Map<String, String> params = new LinkedHashMap<>();
    params.put("session_code", codes.get("session_code"));
    params.put("execution", codes.get("execution"));
    params.put("client_id", CLIENT_ID);
    params.put("tab_id", codes.get("tab_id"));
    return authBase + "/login-actions/authenticate?" + form(params);
  }

  private HttpResponse<String> send(HttpClient http, HttpRequest request, String what) {
    try {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      log.warn("Could not reach HubSpace for the {} request: {}", what, e.getClass().getSimpleName());
      throw new HubspaceException("Could not reach HubSpace");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new HubspaceException("Interrupted while calling HubSpace");
    }
  }

  private JsonNode parse(String body, String what) {
    try {
      return json.readTree(body == null ? "" : body);
    } catch (JacksonException e) {
      throw new HubspaceException("HubSpace sent an unreadable " + what + " response");
    }
  }

  /** The {@code session_code}, {@code execution} and {@code tab_id} in a Keycloak form's action. */
  static Map<String, String> formCodes(String html, String formId) {
    Matcher forms = FORM.matcher(html == null ? "" : html);
    while (forms.find()) {
      Map<String, String> attrs = attributes(forms.group());
      if (!formId.equals(attrs.get("id"))) {
        continue;
      }
      String action = attrs.get("action");
      if (action == null) {
        break;
      }
      Map<String, String> query = query(unescape(action));
      if (query.containsKey("session_code") && query.containsKey("execution") && query.containsKey("tab_id")) {
        return query;
      }
      break;
    }
    throw new HubspaceException("HubSpace's login page changed; the app needs an update");
  }

  private static Map<String, String> attributes(String tag) {
    Map<String, String> attrs = new LinkedHashMap<>();
    Matcher m = ATTR.matcher(tag);
    while (m.find()) {
      attrs.put(m.group(1).toLowerCase(), m.group(3) != null ? m.group(3) : m.group(4));
    }
    return attrs;
  }

  static String feedback(String html) {
    Matcher m = KC_ERROR.matcher(html == null ? "" : html);
    return m.find() ? unescape(m.group(1).replaceAll("<[^>]+>", "")).strip() : null;
  }

  private static String codeFrom(HttpResponse<String> res) {
    String location = res.headers().firstValue("location").orElse("");
    String code = query(location).get("code");
    if (code == null || code.isBlank()) {
      throw new HubspaceException("HubSpace's login did not return a code");
    }
    return code;
  }

  static Map<String, String> query(String url) {
    Map<String, String> out = new LinkedHashMap<>();
    int q = url.indexOf('?');
    if (q < 0) {
      return out;
    }
    String query = url.substring(q + 1);
    int hash = query.indexOf('#');
    if (hash >= 0) {
      query = query.substring(0, hash);
    }
    for (String pair : query.split("&")) {
      if (pair.isEmpty()) {
        continue;
      }
      int eq = pair.indexOf('=');
      String k = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
      String v = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
      out.putIfAbsent(k, v);
    }
    return out;
  }

  private static String unescape(String s) {
    return s.replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">");
  }

  private static String form(Map<String, String> fields) {
    return fields.entrySet().stream()
        .map(e -> enc(e.getKey()) + "=" + enc(e.getValue() == null ? "" : e.getValue()))
        .collect(Collectors.joining("&"));
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  private static String seg(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
  }

  static String randomVerifier() {
    byte[] bytes = new byte[40];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().encodeToString(bytes).replaceAll("[^a-zA-Z0-9]", "");
  }

  static String challengeFor(String verifier) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void sleep(Duration d) {
    try {
      Thread.sleep(d);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new HubspaceException("Interrupted while calling HubSpace");
    }
  }
}
