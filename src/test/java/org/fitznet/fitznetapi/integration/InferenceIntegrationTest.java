package org.fitznet.fitznetapi.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.google.protobuf.Empty;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import java.util.Set;
import java.util.stream.IntStream;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.dto.InferenceDto;
import org.fitznet.fitznetapi.grpc.proto.InferenceServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.InferenceValidation;
import org.fitznet.fitznetapi.grpc.proto.IssueKeyRequest;
import org.fitznet.fitznetapi.grpc.proto.PrivacyRequest;
import org.fitznet.fitznetapi.grpc.proto.RevokeKeyRequest;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.service.ai.InferenceAccess;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"FITZ_AI_SERVICE_TOKEN=fixture", "FITZ_AI_DAILY_LIMIT=2"})
@AutoConfigureMockMvc
@Import(EmbeddedMongoTestConfiguration.class)
class InferenceIntegrationTest {
  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @Autowired JwtUtil jwt;
  @Autowired MongoTemplate mongo;
  @Autowired ObjectMapper mapper;
  @Autowired InferenceAccess access;
  @LocalGrpcServerPort int port;
  private String auth;
  private final String check = """
      {"version":1,"requestId":"r1","scope":"chat:write"}
      """;

  @BeforeEach
  void before() {
    users.deleteAll();
    for (String name : Set.of("alice", "bob", "restricted")) {
      users.save(User.builder().username(name).email(name + "@example.com").password("x")
          .permissions(name.equals("restricted") ? Set.of() : Set.of("AI_USER")).build());
    }
    auth = "Bearer " + jwt.generateToken("alice");
  }

  @Test
  void shouldRevealOnceAndRevokeOnlyAsOwner() throws Exception {
    var body = mvc.perform(post("/ai/inference/keys").header("Authorization", auth)
            .contentType("application/json").content("{\"name\":\"editor\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    var issued = mapper.readValue(body, InferenceDto.Issued.class);
    String path = "/ai/inference/keys/" + issued.key().id();
    var record = mongo.getCollection("ai_inference_keys")
        .find(new org.bson.Document("_id", issued.key().id())).first();
    assertThat(record.toJson()).contains("hash").doesNotContain(issued.secret());
    mvc.perform(get("/ai/inference").header("Authorization", auth))
        .andExpect(jsonPath("$.keys[0].name").value("editor"))
        .andExpect(jsonPath("$.keys[0].hash").doesNotExist())
        .andExpect(jsonPath("$.keys[0].secret").doesNotExist())
        .andExpect(jsonPath("$.poolIds.length()").value(1));
    String bob = "Bearer " + jwt.generateToken("bob");
    mvc.perform(get("/ai/inference").header("Authorization", bob))
        .andExpect(jsonPath("$.keys").isEmpty());
    mvc.perform(delete(path).header("Authorization", bob)).andExpect(status().isNotFound());
    mvc.perform(put("/ai/inference/privacy").header("Authorization", auth)
            .contentType("application/json").content("{\"communityOptIn\":true}"))
        .andExpect(jsonPath("$.poolIds[1]").value("community"));
    mvc.perform(validate(issued.secret())).andExpect(jsonPath("$.allowed").value(true))
        .andExpect(jsonPath("$.poolIds[1]").value("community"))
        .andExpect(jsonPath("$.remainingRequests").value(1));
    mvc.perform(delete(path).header("Authorization", auth)).andExpect(status().isOk());
    mvc.perform(validate(issued.secret())).andExpect(jsonPath("$.reason").value("invalid"));
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder validate(String key) {
    return post("/internal/ai/validate").header("X-Fitz-Service-Token", "fixture")
        .header("X-Fitz-Inference-Key", key).contentType("application/json").content(check);
  }

  @Test
  void shouldSeparateCredentialsAndRequireCurrentPermission() throws Exception {
    mvc.perform(get("/ai/inference")).andExpect(status().isUnauthorized());
    mvc.perform(get("/ai/inference").header("Authorization", "Bearer " + jwt.generateToken("restricted")))
        .andExpect(status().isForbidden());
    mvc.perform(post("/internal/ai/validate").header("Authorization", auth)
        .header("X-Node-Key", "fixture").contentType("application/json").content(check))
        .andExpect(status().isUnauthorized());
    mvc.perform(validate("fixture")).andExpect(jsonPath("$.reason").value("invalid"));
    var key = access.issue("alice", new InferenceDto.Issue("editor", null));
    var owner = users.findByUsername("alice");
    owner.setPermissions(Set.of());
    users.save(owner);
    mvc.perform(validate(key.secret())).andExpect(jsonPath("$.reason").value("forbidden"));
  }

  @Test
  void shouldLimitConcurrentRequestsAcrossKeys() {
    var key = access.issue("alice", new InferenceDto.Issue("editor", null));
    var other = access.issue("alice", new InferenceDto.Issue("editor2", null));
    long count = IntStream.range(0, 12).parallel()
        .filter(i -> access.validate(i % 2 == 0 ? key.secret() : other.secret(),
            new InferenceDto.Validation(1, "r" + i, "chat:write")).allowed()).count();
    assertThat(count).isEqualTo(2);
    assertThat(access.dashboard("alice").usedRequests()).isEqualTo(2);
    assertThat(access.admitWebsite("alice").reason()).isEqualTo("quota");
  }

  @Test
  void shouldUseEquivalentGrpcCredentialsAndScopes() {
    var channel = ManagedChannelBuilder.forAddress("localhost", port).usePlaintext().build();
    try {
      var headers = new Metadata();
      headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), auth);
      var client = InferenceServiceGrpc.newBlockingStub(channel)
          .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
      var issued = client.issueKey(IssueKeyRequest.newBuilder().setName("reader")
          .addScopes("models:read").build());
      assertThat(client.dashboard(Empty.getDefaultInstance()).getKeysCount()).isOne();
      client.setPrivacy(PrivacyRequest.newBuilder().setCommunityOptIn(true).build());
      var service = new Metadata();
      service.put(Metadata.Key.of("x-fitz-service-token", Metadata.ASCII_STRING_MARSHALLER), "fixture");
      service.put(Metadata.Key.of("x-fitz-inference-key", Metadata.ASCII_STRING_MARSHALLER), issued.getSecret());
      var gateway = InferenceServiceGrpc.newBlockingStub(channel)
          .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(service));
      var request = InferenceValidation.newBuilder().setVersion(1).setRequestId("id").setScope("models:read");
      assertThat(gateway.validate(request.build()).getPoolIdsList()).contains("community");
      assertThat(gateway.validate(request.setScope("chat:write").build()).getReason()).isEqualTo("forbidden");
      client.revokeKey(RevokeKeyRequest.newBuilder().setId(issued.getKey().getId()).build());
      assertThat(gateway.validate(request.build()).getReason()).isEqualTo("invalid");
    } finally {
      channel.shutdownNow();
    }
  }
}
