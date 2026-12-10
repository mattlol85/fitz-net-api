package org.fitznet.fitznetapi.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.repository.FridgeItemRepository;
import org.fitznet.fitznetapi.repository.UserRepository;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Lori-Net's fridge API over MockMvc and embedded Mongo: permissions, isolation, CRUD, order. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(EmbeddedMongoTestConfiguration.class)
class FridgeIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtUtil jwtUtil;
  @Autowired private UserRepository userRepository;
  @Autowired private FridgeItemRepository fridge;

  private String alice;
  private String bob;
  private String admin;
  private String plain;

  @BeforeEach
  void setUp() {
    clean();
    alice = TestUsers.saveUser(userRepository, jwtUtil, "alice", "USER", "LORINET_ACCESS");
    bob = TestUsers.saveUser(userRepository, jwtUtil, "bob", "USER", "LORINET_ACCESS");
    admin = TestUsers.saveUser(userRepository, jwtUtil, "admin", "USER", "ADMIN");
    plain = TestUsers.saveUser(userRepository, jwtUtil, "plain", "USER", "AI_USER");
  }

  @AfterEach
  void tearDown() {
    clean();
  }

  private void clean() {
    userRepository.deleteAll();
    fridge.deleteAll();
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
    return MAPPER.readTree(
        call(builder, token, body).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private static String item(String name, String quantity, String expiresOn) {
    return "{\"name\":\"" + name + "\","
        + (quantity == null ? "" : "\"quantity\":\"" + quantity + "\",")
        + "\"expiresOn\":\"" + expiresOn + "\"}";
  }

  @Test
  void shouldRequireATokenOnEveryFridgeEndpoint() throws Exception {
    call(get("/fridge"), null, null).andExpect(status().isUnauthorized());
    call(post("/fridge"), null, item("Milk", null, "2026-12-10")).andExpect(status().isUnauthorized());
  }

  @Test
  void shouldForbidUsersWithoutLorinetAccess() throws Exception {
    String body = item("Milk", null, "2026-12-10");
    call(get("/fridge"), plain, null).andExpect(status().isForbidden());
    call(post("/fridge"), plain, body).andExpect(status().isForbidden());
    call(put("/fridge/x"), plain, body).andExpect(status().isForbidden());
    call(delete("/fridge/x"), plain, null).andExpect(status().isForbidden());
    assertEquals(0, fridge.count());
  }

  @Test
  void shouldRoundTripCreateListUpdateAndDeleteKeepingTheDateAdded() throws Exception {
    JsonNode created = ok(post("/fridge"), alice, item("Milk", "1 carton", "2026-12-10"));
    String id = created.get("id").asText();
    assertEquals("Milk", created.get("name").asText());
    assertEquals("1 carton", created.get("quantity").asText());
    assertEquals("2026-12-10", created.get("expiresOn").asText());
    String added = created.get("createdAt").asText();

    JsonNode updated = ok(put("/fridge/" + id), alice, item("Oat milk", null, "2026-12-14"));
    assertEquals("Oat milk", updated.get("name").asText());
    assertTrue(updated.get("quantity") == null || updated.get("quantity").isNull());
    assertEquals("2026-12-14", updated.get("expiresOn").asText());
    assertEquals(added, updated.get("createdAt").asText());

    JsonNode list = ok(get("/fridge"), alice, null);
    assertEquals(1, list.get("total").asLong());
    assertEquals(id, list.get("items").get(0).get("id").asText());

    JsonNode deleted = ok(delete("/fridge/" + id), alice, null);
    assertTrue(deleted.get("deleted").asBoolean());
    call(delete("/fridge/" + id), alice, null).andExpect(status().isNotFound());
    assertEquals(0, ok(get("/fridge"), alice, null).get("total").asLong());
  }

  @Test
  void shouldListSoonestExpiryFirstAcrossMonthsAndYears() throws Exception {
    ok(post("/fridge"), alice, item("Jam", null, "2027-01-02"));
    ok(post("/fridge"), alice, item("Yogurt", null, "2026-12-09"));
    ok(post("/fridge"), alice, item("Old cheese", null, "2026-11-30"));
    ok(post("/fridge"), alice, item("Butter", null, "2026-12-20"));

    JsonNode items = ok(get("/fridge"), alice, null).get("items");
    assertEquals("Old cheese", items.get(0).get("name").asText());
    assertEquals("Yogurt", items.get(1).get("name").asText());
    assertEquals("Butter", items.get(2).get("name").asText());
    assertEquals("Jam", items.get(3).get("name").asText());
  }

  @Test
  void shouldIsolateEachUsersFridgeIncludingAdmins() throws Exception {
    String id = ok(post("/fridge"), alice, item("Milk", null, "2026-12-10")).get("id").asText();

    assertEquals(0, ok(get("/fridge"), bob, null).get("total").asLong());
    assertEquals(0, ok(get("/fridge"), admin, null).get("total").asLong());
    call(put("/fridge/" + id), bob, item("Mine now", null, "2026-12-10")).andExpect(status().isNotFound());
    call(delete("/fridge/" + id), admin, null).andExpect(status().isNotFound());
    assertEquals(1, fridge.count());
  }

  @Test
  void shouldRejectInvalidItems() throws Exception {
    call(post("/fridge"), alice, item(" ", null, "2026-12-10")).andExpect(status().isBadRequest());
    call(post("/fridge"), alice, item("x".repeat(81), null, "2026-12-10")).andExpect(status().isBadRequest());
    call(post("/fridge"), alice, item("Milk", "q".repeat(41), "2026-12-10")).andExpect(status().isBadRequest());
    call(post("/fridge"), alice, "{\"name\":\"Milk\"}").andExpect(status().isBadRequest());
    call(post("/fridge"), alice, item("Milk", null, "12/10/2026")).andExpect(status().isBadRequest());
    call(post("/fridge"), alice, item("Milk", null, "2026-02-30")).andExpect(status().isBadRequest());
    assertEquals(0, fridge.count());
  }

  @Test
  void shouldEchoTheCorrelationIdOnFridgeEndpoints() throws Exception {
    mockMvc
        .perform(
            get("/fridge")
                .header("Authorization", "Bearer " + alice)
                .header("X-Correlation-ID", "web-fridge01"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Correlation-ID", "web-fridge01"));
    mockMvc
        .perform(delete("/fridge/missing").header("Authorization", "Bearer " + alice))
        .andExpect(status().isNotFound())
        .andExpect(header().exists("X-Correlation-ID"));
  }
}
