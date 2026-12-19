package org.fitznet.fitznetapi.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import io.grpc.Context;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.grpc.proto.AiChatServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.ModelTarget;
import org.fitznet.fitznetapi.grpc.proto.NodeServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.HeartbeatRequest;
import org.fitznet.fitznetapi.grpc.proto.SendMessageRequest;
import org.fitznet.fitznetapi.grpc.proto.TurnEvent;
import org.fitznet.fitznetapi.model.AiConversation;
import org.fitznet.fitznetapi.model.AiMessage;
import org.fitznet.fitznetapi.model.AiNode;
import org.fitznet.fitznetapi.model.NodeStatus;
import org.fitznet.fitznetapi.model.User;
import org.fitznet.fitznetapi.repository.AiConversationRepository;
import org.fitznet.fitznetapi.repository.AiMessageRepository;
import org.fitznet.fitznetapi.repository.AiNodeRepository;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.service.ChatEventSink;
import org.fitznet.fitznetapi.service.ai.ConversationAccess;
import org.fitznet.fitznetapi.service.ai.FakeOllama;
import org.fitznet.fitznetapi.service.ai.GatewayTurnStreamer;
import org.fitznet.fitznetapi.service.ai.InferenceAccess;
import org.fitznet.fitznetapi.service.ai.TurnMessage;
import org.fitznet.fitznetapi.service.ai.TurnRequest;
import org.fitznet.fitznetapi.service.ai.TurnResult;
import org.fitznet.fitznetapi.service.ai.TurnService;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies fitz-net-api#93: internal inventory endpoint, PR #107 optional heartbeat telemetry,
 * delegated streaming with activity translation (REST + gRPC parity), quota/pool enforcement,
 * cancellation propagation, and rollback without losing history or duplicating prompts.
 */
@SpringBootTest(
    properties = {
      "FITZ_AI_SERVICE_TOKEN=gw-fixture",
      "FITZ_AI_DAILY_LIMIT=3",
      "FITZ_AI_GATEWAY_ENABLED=true",
      "ai.chat.cancel-poll-interval=100ms"
    })
@AutoConfigureMockMvc
@Import(EmbeddedMongoTestConfiguration.class)
class GatewayMigrationIntegrationTest {

  static final HttpServer GATEWAY;
  static final AtomicInteger GATEWAY_CALLS = new AtomicInteger();
  static final AtomicReference<String> LAST_BODY = new AtomicReference<>("");
  static final AtomicReference<String> LAST_TOKEN = new AtomicReference<>("");
  static final AtomicReference<String> MODE = new AtomicReference<>("normal");
  static final CountDownLatch UPSTREAM_CANCELLED = new CountDownLatch(1);
  static volatile String WORKER_ID = "worker-a";

  static {
    try {
      GATEWAY = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      GATEWAY.createContext(
          "/internal/ai/chat",
          exchange -> {
            GATEWAY_CALLS.incrementAndGet();
            LAST_TOKEN.set(exchange.getRequestHeaders().getFirst("X-Fitz-Service-Token"));
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            LAST_BODY.set(reqBody);
            String reqId = "req";
            int idx = reqBody.indexOf("\"requestId\":\"");
            if (idx >= 0) {
              int end = reqBody.indexOf('"', idx + 13);
              if (end > idx) {
                reqId = reqBody.substring(idx + 13, end);
              }
            }
            if ("slow_cancel".equals(MODE.get())) {
              exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
              exchange.sendResponseHeaders(200, 0);
              try (OutputStream out = exchange.getResponseBody()) {
                writeLine(
                    out,
                    "{\"activity\":{\"version\":1,\"requestId\":\""
                        + reqId
                        + "\",\"sequence\":1,\"at\":\"2026-12-19T00:00:00Z\",\"type\":\"assigned\",\"assignments\":[{\"workerId\":\""
                        + WORKER_ID
                        + "\",\"model\":\"qwen2.5:7b\"}],\"reason\":\"eligible\"}}");
                for (int i = 0; i < 60; i++) {
                  Thread.sleep(100);
                  writeLine(out, "{\"done\":false,\"message\":{\"role\":\"assistant\",\"content\":\"tick \"}}");
                }
              } catch (IOException | InterruptedException gone) {
                UPSTREAM_CANCELLED.countDown();
              }
              return;
            }
            if ("no_capacity".equals(MODE.get())) {
              exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
              exchange.sendResponseHeaders(200, 0);
              try (OutputStream out = exchange.getResponseBody()) {
                writeLine(
                    out,
                    "{\"activity\":{\"version\":1,\"requestId\":\""
                        + reqId
                        + "\",\"sequence\":1,\"at\":\"2026-12-19T00:00:00Z\",\"type\":\"assigned\",\"assignments\":[{\"workerId\":\"192.168.1.50:11434\",\"model\":\"qwen2.5:7b\"}],\"reason\":\"eligible\"}}");
                writeLine(
                    out,
                    "{\"error\":{\"status\":503,\"type\":\"server_error\",\"code\":\"no_capacity\",\"message\":\"No eligible local worker\"}}");
              }
              return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
              writeLine(
                  out,
                  "{\"activity\":{\"version\":1,\"requestId\":\""
                      + reqId
                      + "\",\"sequence\":1,\"at\":\"2026-12-19T00:00:00Z\",\"type\":\"assigned\",\"assignments\":[{\"workerId\":\""
                      + WORKER_ID
                      + "\",\"model\":\"qwen2.5:7b\"}],\"reason\":\"eligible\"}}");
              writeLine(
                  out,
                  "{\"done\":false,\"message\":{\"role\":\"assistant\",\"thinking\":\"hmm\"}}");
              writeLine(
                  out,
                  "{\"done\":false,\"message\":{\"role\":\"assistant\",\"content\":\"hello \"}}");
              writeLine(
                  out,
                  "{\"done\":false,\"message\":{\"role\":\"assistant\",\"content\":\"world\"}}");
              writeLine(
                  out,
                  "{\"activity\":{\"version\":1,\"requestId\":\""
                      + reqId
                      + "\",\"sequence\":2,\"at\":\"2026-12-19T00:00:01Z\",\"type\":\"terminated\",\"assignments\":[],\"reason\":\"completed\"}}");
              writeLine(
                  out,
                  "{\"done\":true,\"done_reason\":\"stop\",\"prompt_eval_count\":11,\"eval_count\":5}");
            }
          });
      GATEWAY.start();
    } catch (IOException ex) {
      throw new RuntimeException(ex);
    }
  }

  private static void writeLine(OutputStream out, String json) throws IOException {
    out.write((json + "\n").getBytes(StandardCharsets.UTF_8));
    out.flush();
  }

  @DynamicPropertySource
  static void registerGatewayUrl(DynamicPropertyRegistry registry) {
    registry.add("FITZ_AI_GATEWAY_URL", () -> "http://127.0.0.1:" + GATEWAY.getAddress().getPort());
  }

  @AfterAll
  static void stopGateway() {
    GATEWAY.stop(0);
  }

  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @Autowired AiNodeRepository nodes;
  @Autowired AiConversationRepository conversations;
  @Autowired AiMessageRepository messages;
  @Autowired PasswordEncoder passwordEncoder;
  @Autowired JwtUtil jwt;
  @Autowired MongoTemplate mongo;
  @Autowired ObjectMapper mapper;
  @Autowired InferenceAccess inferenceAccess;
  @Autowired TurnService turnService;
  @Autowired org.fitznet.fitznetapi.service.ai.GenerationRegistry generations;
  @Autowired org.fitznet.fitznetapi.service.ai.ModelRouter router;
  @Autowired org.fitznet.fitznetapi.service.ai.OllamaTurnStreamer ollamaStreamer;
  @Autowired org.fitznet.fitznetapi.service.ai.ConversationSettingsResolver settingsResolver;
  @Autowired org.fitznet.fitznetapi.service.ai.AiPreferencesService preferences;
  @Autowired org.springframework.beans.factory.ObjectProvider<org.fitznet.fitznetapi.service.ai.MessageLifecycleHook> hooks;
  @Autowired org.fitznet.fitznetapi.service.ai.AttachmentService attachments;
  @Autowired org.fitznet.fitznetapi.service.ai.ConversationWrites writes;
  @Autowired ConversationAccess conversationAccess;
  @LocalGrpcServerPort int grpcPort;

  private String aliceToken;
  private AiNode node;
  private AiConversation convo;

  @BeforeEach
  void setup() {
    users.deleteAll();
    nodes.deleteAll();
    conversations.deleteAll();
    messages.deleteAll();
    mongo.dropCollection("ai_inference_usage");
    mongo.dropCollection("ai_inference_privacy");
    GATEWAY_CALLS.set(0);
    MODE.set("normal");

    users.save(
        User.builder()
            .username("alice")
            .email("alice@example.com")
            .password("x")
            .permissions(Set.of("AI_USER"))
            .build());
    aliceToken = "Bearer " + jwt.generateToken("alice");

    node =
        nodes.save(
            AiNode.builder()
                .name("Desktop GPU")
                .apiKeyHash(passwordEncoder.encode("node-secret"))
                .status(NodeStatus.ONLINE)
                .address("10.8.0.5:11434")
                .models(List.of("qwen2.5:7b"))
                .lastHeartbeatAt(Instant.now())
                .build());
    WORKER_ID = node.getId();

    convo =
        conversations.save(
            AiConversation.builder()
                .ownerUsername("alice")
                .title("Test")
                .titleSource(AiConversation.TITLE_USER)
                .target(new org.fitznet.fitznetapi.model.ModelTarget("qwen2.5:7b", null))
                .nextSeq(1)
                .schemaVersion(AiConversation.SCHEMA_VERSION)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
  }

  @Test
  void shouldPersistOptionalHeartbeatTelemetryAndServeAuthenticatedInventory() throws Exception {
    mvc.perform(get("/internal/ai/inventory")).andExpect(status().isUnauthorized());
    mvc.perform(get("/internal/ai/inventory").header("Authorization", aliceToken))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/internal/ai/inventory").header("X-Node-Key", "node-secret"))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/internal/ai/inventory").header("X-Admin-Key", "test-admin-api-key"))
        .andExpect(status().isUnauthorized());

    mvc.perform(
            post("/node/heartbeat")
                .header("X-Node-Id", node.getId())
                .header("X-Node-Key", "node-secret")
                .contentType("application/json")
                .content(
                    "{\"status\":\"ONLINE\",\"cpu\":\"Ryzen 9\",\"gpu\":\"RTX 4090\",\"freeRamMiB\":24576}"))
        .andExpect(status().isOk());
    // Subsequent heartbeat omitting PR #107 fields must keep stored telemetry intact.
    mvc.perform(
            post("/node/heartbeat")
                .header("X-Node-Id", node.getId())
                .header("X-Node-Key", "node-secret")
                .contentType("application/json")
                .content("{\"status\":\"ONLINE\"}"))
        .andExpect(status().isOk());

    mvc.perform(get("/internal/ai/inventory").header("X-Fitz-Service-Token", "gw-fixture"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].version").value(1))
        .andExpect(jsonPath("$[0].workerId").value(node.getId()))
        .andExpect(jsonPath("$[0].poolId").value("private"))
        .andExpect(jsonPath("$[0].cpu").value("Ryzen 9"))
        .andExpect(jsonPath("$[0].gpu").value("RTX 4090"))
        .andExpect(jsonPath("$[0].freeRamMiB").value(24576))
        .andExpect(jsonPath("$[0].models[0].name").value("qwen2.5:7b"));

    // gRPC parity for optional PR #107 heartbeat fields.
    var channel = ManagedChannelBuilder.forAddress("localhost", grpcPort).usePlaintext().build();
    try {
      NodeServiceGrpc.newBlockingStub(channel)
          .heartbeat(
              HeartbeatRequest.newBuilder()
                  .setNodeId(node.getId())
                  .setNodeKey("node-secret")
                  .setCpu("Core i9")
                  .setFreeRamMib(16384L)
                  .build());
    } finally {
      channel.shutdownNow();
    }
    AiNode updated = nodes.findById(node.getId()).orElseThrow();
    assertThat(updated.getCpu()).isEqualTo("Core i9");
    assertThat(updated.getGpu()).isEqualTo("RTX 4090");
    assertThat(updated.getFreeRamMiB()).isEqualTo(16384L);
  }

  @Test
  void shouldDelegateTurnWithTranslatedActivityOverRestAndEnforcePoolAndQuota() throws Exception {
    String sse =
        mvc.perform(
                post("/ai/conversations/" + convo.getId() + "/messages")
                    .header("Authorization", aliceToken)
                    .contentType("application/json")
                    .content("{\"content\":\"Say hi\"}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(LAST_TOKEN.get()).isEqualTo("gw-fixture");
    JsonNode sent = mapper.readTree(LAST_BODY.get());
    assertThat(sent.path("alias").asString()).isEqualTo("fitz-auto");
    assertThat(sent.path("poolIds").toString()).isEqualTo("[\"private\"]");

    List<AiConversationTestSupport.Sse> events = AiConversationTestSupport.parse(sse);
    assertThat(events.get(0).name()).isEqualTo("meta");
    String assistantId = events.get(0).data().path("assistantMessageId").asString();
    assertThat(sent.path("requestId").asString()).isEqualTo(assistantId);

    List<AiConversationTestSupport.Sse> activities =
        events.stream().filter(e -> "activity".equals(e.name())).toList();
    assertThat(activities).hasSize(3);
    assertThat(activities.get(0).data().path("requestId").asString()).isEqualTo(assistantId);
    assertThat(activities.get(0).data().path("sequence").asInt()).isEqualTo(1);
    assertThat(activities.get(0).data().path("state").asString()).isEqualTo("loading");
    assertThat(activities.get(0).data().path("assignments").get(0).path("workerName").asString())
        .isEqualTo("Desktop GPU");
    assertThat(activities.get(0).data().path("assignments").get(0).has("workerId")).isFalse();
    assertThat(activities.get(1).data().path("sequence").asInt()).isEqualTo(2);
    assertThat(activities.get(1).data().path("state").asString()).isEqualTo("generating");
    assertThat(activities.get(2).data().path("sequence").asInt()).isEqualTo(3);
    assertThat(activities.get(2).data().path("state").asString()).isEqualTo("terminated");
    assertThat(activities.get(2).data().path("assignments")).isEmpty();

    AiMessage saved = messages.findById(assistantId).orElseThrow();
    assertThat(saved.getStatus()).isEqualTo(AiMessage.STATUS_COMPLETE);
    assertThat(saved.getContent()).isEqualTo("hello world");
    assertThat(saved.getThinking()).isEqualTo("hmm");
    assertThat(saved.getGeneration().nodeId()).isEqualTo(node.getId());
    assertThat(saved.getGeneration().nodeName()).isEqualTo("Desktop GPU");

    // Opt in to community pool -> subsequent turn passes ["private","community"].
    inferenceAccess.privacy("alice", true);
    mvc.perform(
            post("/ai/conversations/" + convo.getId() + "/messages")
                .header("Authorization", aliceToken)
                .contentType("application/json")
                .content("{\"content\":\"Second\"}"))
        .andExpect(status().isOk());
    assertThat(mapper.readTree(LAST_BODY.get()).path("poolIds").toString())
        .isEqualTo("[\"private\",\"community\"]");

    // Third turn exhausts limit=3; fourth turn fails with QUOTA_EXCEEDED without calling gateway.
    mvc.perform(
            post("/ai/conversations/" + convo.getId() + "/messages")
                .header("Authorization", aliceToken)
                .contentType("application/json")
                .content("{\"content\":\"Third\"}"))
        .andExpect(status().isOk());
    int before = GATEWAY_CALLS.get();
    String fourth =
        mvc.perform(
                post("/ai/conversations/" + convo.getId() + "/messages")
                    .header("Authorization", aliceToken)
                    .contentType("application/json")
                    .content("{\"content\":\"Fourth\"}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(GATEWAY_CALLS.get()).isEqualTo(before);
    assertThat(fourth).contains("QUOTA_EXCEEDED");
  }

  @Test
  void shouldForwardActivityOverGrpcAndSanitizeAddressLikeWorkerIds() {
    MODE.set("no_capacity");
    var channel = ManagedChannelBuilder.forAddress("localhost", grpcPort).usePlaintext().build();
    try {
      var headers = new Metadata();
      headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), aliceToken);
      var client =
          AiChatServiceGrpc.newBlockingStub(channel)
              .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
      Iterator<TurnEvent> stream =
          client.sendMessage(
              SendMessageRequest.newBuilder()
                  .setConversationId(convo.getId())
                  .setContent("Hi via gRPC")
                  .setTarget(ModelTarget.newBuilder().setModel("qwen2.5:7b"))
                  .build());
      List<TurnEvent> events = new ArrayList<>();
      stream.forEachRemaining(events::add);

      assertThat(events.get(0).hasMeta()).isTrue();
      String assistantId = events.get(0).getMeta().getAssistantMessageId();
      List<TurnEvent> activities = events.stream().filter(TurnEvent::hasActivity).toList();
      assertThat(activities).hasSize(2);
      assertThat(activities.get(0).getActivity().getRequestId()).isEqualTo(assistantId);
      assertThat(activities.get(0).getActivity().getAssignments(0).getWorkerName())
          .isEqualTo("Worker");
      assertThat(activities.get(1).getActivity().getState()).isEqualTo("terminated");
      assertThat(activities.get(1).getActivity().getAssignmentsList()).isEmpty();
      assertThat(events.get(events.size() - 1).getError().getCode()).isEqualTo("NO_NODE_AVAILABLE");
    } finally {
      channel.shutdownNow();
    }
  }

  @Test
  void shouldPropagateCancellationAndTerminateActivityOnSlowStream() throws Exception {
    MODE.set("slow_cancel");
    var streamer =
        new GatewayTurnStreamer(
            mapper,
            nodes,
            "http://127.0.0.1:" + GATEWAY.getAddress().getPort(),
            "gw-fixture",
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            Duration.ofSeconds(30),
            Duration.ofMillis(50));
    var received = new AtomicInteger();
    ChatEventSink cancellingSink =
        new ChatEventSink() {
          @Override
          public void event(String name, java.util.Map<String, ?> data) {
            if ("token".equals(name) && received.incrementAndGet() >= 2) {
              throw new java.io.UncheckedIOException(new IOException("client gone"));
            }
          }

          @Override
          public void keepAlive() {}
        };
    var result =
        streamer.stream(
            new TurnRequest(
                new org.fitznet.fitznetapi.service.ai.RoutedTarget(
                    null, "Auto", null, "qwen2.5:7b", true, List.of("completion"), 8192, false),
                List.of(TurnMessage.of("user", "slow")),
                null,
                8192,
                null,
                false,
                System.nanoTime()),
            "msg-cancel-1",
            List.of("private"),
            cancellingSink);
    assertThat(result.turn().ended()).isEqualTo(TurnResult.Ended.CANCELLED);
    assertThat(UPSTREAM_CANCELLED.await(3, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void shouldRollBackToOllamaWithoutLosingHistoryOrDuplicatingPrompts() throws Exception {
    // Turn 1 through gateway.
    mvc.perform(
            post("/ai/conversations/" + convo.getId() + "/messages")
                .header("Authorization", aliceToken)
                .contentType("application/json")
                .content("{\"content\":\"First on gateway\"}"))
        .andExpect(status().isOk());
    assertThat(GATEWAY_CALLS.get()).isEqualTo(1);

    // Roll back: create TurnService with gatewayEnabled=false pointing at a FakeOllama node.
    try (FakeOllama ollama = new FakeOllama()) {
      ollama.tags(
          FakeOllama.tag("qwen2.5:7b", "sha256:rollback", 4_000_000_000L, "qwen2", "7B", "Q4_K_M"));
      ollama.show("qwen2.5:7b", 8192, "completion");
      ollama.chatLines(FakeOllama.chunk("rolled back reply"), FakeOllama.doneChunk(10, 4));
      nodes.deleteById(node.getId());
      nodes.save(
          AiNode.builder()
              .name("Desktop GPU Rollback")
              .apiKeyHash(passwordEncoder.encode("node-secret"))
              .status(NodeStatus.ONLINE)
              .address(ollama.address())
              .models(List.of("qwen2.5:7b"))
              .lastHeartbeatAt(Instant.now())
              .build());

      TurnService rolledBack =
          new TurnService(
              conversations,
              messages,
              conversationAccess,
              generations,
              router,
              ollamaStreamer,
              settingsResolver,
              preferences,
              hooks,
              attachments,
              nodes,
              writes,
              32000);
      var prepared =
          rolledBack.prepare(
              "alice",
              new TurnService.TurnCommand(
                  TurnService.Kind.SEND,
                  convo.getId(),
                  null,
                  "Second after rollback",
                  false,
                  null,
                  null,
                  System.nanoTime()));
      List<String> events = new ArrayList<>();
      rolledBack.run(
          prepared,
          new ChatEventSink() {
            @Override
            public void event(String name, java.util.Map<String, ?> data) {
              events.add(name);
            }

            @Override
            public void keepAlive() {}
          });

      assertThat(GATEWAY_CALLS.get()).isEqualTo(1); // gateway NOT called after rollback
      assertThat(events).contains("meta", "token", "done").doesNotContain("activity");

      List<AiMessage> history = messages.findByConversationIdOrderBySeqAsc(convo.getId());
      assertThat(history).hasSize(4);
      assertThat(history.stream().filter(m -> AiMessage.ROLE_USER.equals(m.getRole())).count())
          .isEqualTo(2);
      assertThat(history.get(0).getContent()).isEqualTo("First on gateway");
      assertThat(history.get(1).getContent()).isEqualTo("hello world");
      assertThat(history.get(2).getContent()).isEqualTo("Second after rollback");
      assertThat(history.get(3).getContent()).isEqualTo("rolled back reply");
    }
  }
}
