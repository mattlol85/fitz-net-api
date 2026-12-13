package org.fitznet.fitznetapi.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.model.AiConversation;
import org.fitznet.fitznetapi.model.AiUserPrefs;
import org.fitznet.fitznetapi.model.FridgeItem;
import org.fitznet.fitznetapi.model.Recipe;
import org.fitznet.fitznetapi.model.RecipeBook;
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
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Renaming an account keeps everything it owns (recipes, fridge, Matt-GPT data). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(EmbeddedMongoTestConfiguration.class)
class UsernameRenameIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtUtil jwtUtil;
  @Autowired private UserRepository userRepository;
  @Autowired private MongoTemplate mongo;

  @BeforeEach
  void setUp() {
    clean();
  }

  @AfterEach
  void tearDown() {
    clean();
  }

  private void clean() {
    userRepository.deleteAll();
    for (Class<?> type :
        new Class<?>[] {
          RecipeBook.class, Recipe.class, FridgeItem.class, AiConversation.class, AiUserPrefs.class
        }) {
      mongo.remove(new Query(), type);
    }
  }

  @Test
  void shouldKeepRecipeBookAndRecipesAfterRename() throws Exception {
    String oldToken = TestUsers.saveUser(userRepository, jwtUtil, "laucards", "USER", "LORINET_ACCESS");
    JsonNode book = ok(get("/recipe-book"), oldToken, null);
    String drinks = categoryId(book, "Drinks");
    ok(post("/recipes"), oldToken, recipeJson("Coquito", drinks));

    ok(put("/user/update"), oldToken, "{\"username\":\"Lauren\",\"email\":\"laurencards@example.com\"}");

    String newToken = jwtUtil.generateToken("lauren");
    JsonNode bookAfter = ok(get("/recipe-book"), newToken, null);
    assertEquals(book.path("id").asText(), bookAfter.path("id").asText(), "same book, not a new one");
    JsonNode recipes = ok(get("/recipes"), newToken, null);
    assertEquals(1, recipes.path("total").asInt());
    assertEquals("Coquito", recipes.path("items").get(0).path("title").asText());
    assertEquals(drinks, recipes.path("items").get(0).path("categoryIds").get(0).asText());
    assertEquals(0, countOwnedBy("laucards", Recipe.class) + countOwnedBy("laucards", RecipeBook.class));
  }

  @Test
  void shouldMoveFridgeAndAiDataAfterRename() throws Exception {
    String token = TestUsers.saveUser(userRepository, jwtUtil, "laucards", "USER", "LORINET_ACCESS");
    mongo.save(FridgeItem.builder().ownerUsername("laucards").name("milk").build());
    mongo.save(AiConversation.builder().ownerUsername("laucards").title("hi").build());
    mongo.save(AiUserPrefs.builder().username("laucards").lastPresetId("p1").updatedAt(Instant.now()).build());

    ok(put("/user/update"), token, "{\"username\":\"lauren\",\"email\":\"l@example.com\"}");

    assertEquals(1, countOwnedBy("lauren", FridgeItem.class));
    assertEquals(1, countOwnedBy("lauren", AiConversation.class));
    assertNull(mongo.findById("laucards", AiUserPrefs.class));
    AiUserPrefs prefs = mongo.findById("lauren", AiUserPrefs.class);
    assertNotNull(prefs);
    assertEquals("p1", prefs.getLastPresetId());
  }

  @Test
  void shouldRefuseRenameOntoNameWithOrphanedData() throws Exception {
    String token = TestUsers.saveUser(userRepository, jwtUtil, "lauren", "USER", "LORINET_ACCESS");
    ok(get("/recipe-book"), token, null);
    // A deleted account's book is still owned by "ghost".
    mongo.save(RecipeBook.builder().ownerUsername("ghost").title("old").build());

    call(put("/user/update"), token, "{\"username\":\"ghost\",\"email\":\"l@example.com\"}")
        .andExpect(status().isConflict());

    assertNotNull(userRepository.findByUsername("lauren"));
    assertEquals(1, countOwnedBy("lauren", RecipeBook.class));
  }

  // ---- helpers -----------------------------------------------------------------------------

  private long countOwnedBy(String owner, Class<?> type) {
    return mongo.count(new Query(Criteria.where("ownerUsername").is(owner)), type);
  }

  private static String categoryId(JsonNode book, String name) {
    for (JsonNode category : book.path("categories")) {
      if (name.equals(category.path("name").asText())) {
        return category.path("id").asText();
      }
    }
    throw new AssertionError("no category " + name);
  }

  private static String recipeJson(String title, String categoryId) {
    return "{\"title\":\""
        + title
        + "\",\"categoryIds\":[\""
        + categoryId
        + "\"],\"ingredients\":[{\"name\":\"rum\"}],\"instructions\":[\"mix\"]}";
  }

  private ResultActions call(MockHttpServletRequestBuilder builder, String token, String body)
      throws Exception {
    MockHttpServletRequestBuilder request =
        builder.contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer " + token);
    return mockMvc.perform(body == null ? request : request.content(body));
  }

  private JsonNode ok(MockHttpServletRequestBuilder builder, String token, String body)
      throws Exception {
    return MAPPER.readTree(
        call(builder, token, body)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString());
  }

}
