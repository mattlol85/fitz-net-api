package org.fitznet.fitznetapi.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.repository.ChristmasTreeLinkRepository;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.service.christmastree.HubspaceClient;
import org.fitznet.fitznetapi.support.TestUsers;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The Christmas tree API over MockMvc and embedded Mongo, with HubSpace itself mocked. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(EmbeddedMongoTestConfiguration.class)
class ChristmasTreeIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  static final String DEVICES =
      "[{\"id\":\"tree-1\",\"deviceId\":\"abc123\",\"friendlyName\":\"Living Room Tree\","
          + "\"description\":{\"device\":{\"deviceClass\":\"light\"},"
          + "\"functions\":[{\"functionClass\":\"brightness\",\"type\":\"numeric\","
          + "\"values\":[{\"name\":\"brightness\",\"range\":{\"min\":1,\"max\":100,\"step\":1}}]}]},"
          + "\"state\":{\"values\":[{\"functionClass\":\"brightness\",\"value\":80}]}}]";

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtUtil jwtUtil;
  @Autowired private UserRepository userRepository;
  @Autowired private ChristmasTreeLinkRepository links;
  @MockitoBean private HubspaceClient hubspace;

  private String admin;
  private String elf;
  private String plain;

  @BeforeEach
  void setUp() {
    clean();
    admin = TestUsers.saveUser(userRepository, jwtUtil, "admin", "USER", "ADMIN");
    elf = TestUsers.saveUser(userRepository, jwtUtil, "elf", "USER", "CHRISTMAS_TREE");
    plain = TestUsers.saveUser(userRepository, jwtUtil, "plain", "USER", "AI_USER");
  }

  @AfterEach
  void tearDown() {
    clean();
  }

  private void clean() {
    userRepository.deleteAll();
    links.deleteAll();
  }

  private ResultActions call(MockHttpServletRequestBuilder builder, String token, String body)
      throws Exception {
    MockHttpServletRequestBuilder request = builder.contentType(MediaType.APPLICATION_JSON);
    if (token != null) {
      request = request.header("Authorization", "Bearer " + token);
    }
    return mockMvc.perform(body == null ? request : request.content(body));
  }

  private JsonNode ok(MockHttpServletRequestBuilder builder, String token, String body)
      throws Exception {
    String text =
        call(builder, token, body).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertFalse(text.contains("refresh-1"), "a token leaked: " + text);
    return MAPPER.readTree(text);
  }

  /** Links the account (no emailed code) and chooses tree-1, as an admin. */
  void linkTree() throws Exception {
    when(hubspace.login("me@example.com", "pw"))
        .thenReturn(
            new HubspaceClient.LoginResult(
                new HubspaceClient.Tokens("bearer-1", "refresh-1", Instant.now().plusSeconds(300)),
                null));
    when(hubspace.accountId("bearer-1")).thenReturn("acct-1");
    when(hubspace.metadevices("bearer-1", "acct-1")).thenReturn(MAPPER.readTree(DEVICES));
    ok(post("/christmas-tree/hubspace/login"), admin, "{\"email\":\"me@example.com\",\"password\":\"pw\"}");
    ok(put("/christmas-tree/device"), admin, "{\"deviceId\":\"tree-1\"}");
  }

  @Test
  void shouldRequireATokenAndTheChristmasTreePermission() throws Exception {
    call(get("/christmas-tree"), null, null).andExpect(status().isUnauthorized());
    call(get("/christmas-tree"), plain, null).andExpect(status().isForbidden());
    call(get("/christmas-tree/tree"), plain, null).andExpect(status().isForbidden());
    call(put("/christmas-tree/tree/state"), plain, "{\"values\":[{\"functionClass\":\"power\",\"value\":\"on\"}]}")
        .andExpect(status().isForbidden());
    ok(get("/christmas-tree"), elf, null);
  }

  @Test
  void shouldKeepAccountSetupToAdmins() throws Exception {
    call(post("/christmas-tree/hubspace/login"), elf, "{\"email\":\"a@b.c\",\"password\":\"pw\"}")
        .andExpect(status().isForbidden());
    call(post("/christmas-tree/hubspace/code"), elf, "{\"code\":\"123456\"}").andExpect(status().isForbidden());
    call(delete("/christmas-tree/hubspace"), elf, null).andExpect(status().isForbidden());
    call(get("/christmas-tree/hubspace/devices"), elf, null).andExpect(status().isForbidden());
    call(put("/christmas-tree/device"), elf, "{\"deviceId\":\"lock-1\"}").andExpect(status().isForbidden());
    verify(hubspace, never()).login(anyString(), anyString());
  }

  @Test
  void shouldReportTheTreeIsNotSetUpYet() throws Exception {
    JsonNode status = ok(get("/christmas-tree"), elf, null);
    assertFalse(status.get("linked").asBoolean());
    assertFalse(status.get("canManage").asBoolean());
    assertTrue(ok(get("/christmas-tree"), admin, null).get("canManage").asBoolean());
    call(get("/christmas-tree/tree"), elf, null).andExpect(status().isPreconditionFailed());
  }

  @Test
  void shouldValidateBodies() throws Exception {
    call(post("/christmas-tree/hubspace/login"), admin, "{\"email\":\"\",\"password\":\"pw\"}")
        .andExpect(status().isBadRequest());
    call(put("/christmas-tree/tree/state"), elf, "{\"values\":[]}").andExpect(status().isBadRequest());
    call(put("/christmas-tree/tree/state"), elf, "{\"values\":[{\"value\":1}]}").andExpect(status().isBadRequest());
  }

  @Test
  void shouldLinkChooseAndControlTheTreeWithoutLeakingTokens() throws Exception {
    linkTree();

    JsonNode status = ok(get("/christmas-tree"), elf, null);
    assertTrue(status.get("linked").asBoolean());
    assertEquals("tree-1", status.get("deviceId").asText());
    assertTrue(status.get("hubspaceUsername").isNull());

    JsonNode devices = ok(get("/christmas-tree/hubspace/devices"), admin, null);
    assertEquals("abc123", devices.get("devices").get(0).get("deviceId").asText());

    JsonNode tree = ok(get("/christmas-tree/tree"), elf, null);
    assertEquals("Living Room Tree", tree.get("device").get("name").asText());
    assertEquals(100, tree.get("functions").get(0).get("values").get(0).get("range").get("max").asInt());
    assertEquals(80, tree.get("states").get(0).get("value").asInt());

    when(hubspace.putState(eq("bearer-1"), eq("acct-1"), eq("tree-1"), anyList()))
        .thenAnswer(i -> MAPPER.valueToTree(i.getArgument(3)));
    JsonNode echoed =
        ok(
            put("/christmas-tree/tree/state"),
            elf,
            "{\"values\":[{\"functionClass\":\"color-rgb\",\"value\":{\"color-rgb\":{\"r\":255,\"g\":0,\"b\":0}}}]}");
    assertEquals(255, echoed.get("states").get(0).get("value").get("color-rgb").get("r").asInt());

    when(hubspace.state("bearer-1", "acct-1", "tree-1"))
        .thenReturn(MAPPER.readTree("[{\"functionClass\":\"power\",\"value\":\"on\"}]"));
    assertEquals("on", ok(get("/christmas-tree/tree/state"), elf, null).get("states").get(0).get("value").asText());

    assertFalse(ok(delete("/christmas-tree/hubspace"), admin, null).get("linked").asBoolean());
    call(get("/christmas-tree/tree/state"), elf, null).andExpect(status().isPreconditionFailed());
  }

  @Test
  void shouldNotExposeTheLinkThroughSpringDataRest() throws Exception {
    linkTree();
    var response = call(get("/christmasTreeLinks"), admin, null).andReturn().getResponse();
    assertTrue(response.getStatus() >= 400, "status " + response.getStatus());
    assertFalse(response.getContentAsString().contains("refresh-1"));
  }
}
