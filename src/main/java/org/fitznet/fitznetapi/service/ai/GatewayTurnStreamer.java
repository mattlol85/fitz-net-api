package org.fitznet.fitznetapi.service.ai;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import org.fitznet.fitznetapi.model.AiNode;
import org.fitznet.fitznetapi.repository.AiNodeRepository;
import org.fitznet.fitznetapi.service.ChatEventSink;
import org.fitznet.fitznetapi.service.ai.TurnResult.Ended;
import org.fitznet.fitznetapi.service.ai.TurnResult.TurnError;
import org.fitznet.fitznetapi.service.ai.TurnResult.TurnStats;
import org.fitznet.fitznetapi.tracing.MdcPropagation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Delegates a website chat turn to {@code fitz-net-ai}'s internal NDJSON endpoint
 * ({@code POST /internal/ai/chat}) using the service credential ({@code X-Fitz-Service-Token}).
 *
 * <p>Translates gateway v1 routing snapshots ({@code routing-event.schema.json}) into the
 * authorized website {@code activity} event format expected by {@code fitz-net-website} PR #114:
 * {@code {requestId, sequence, state, assignments: [{workerName, model}]}}. Never exposes
 * {@code workerId}, worker addresses, credentials, or prompt contents in events or logs.
 */
@Component
public class GatewayTurnStreamer {

  private static final Logger logger = LoggerFactory.getLogger(GatewayTurnStreamer.class);
  private static final Pattern ADDRESS_LIKE =
      Pattern.compile("(?i)(?:\\d{1,3}\\.){3}\\d{1,3}|::|(?:[\\da-f]{1,4}:){3}|://");

  public record GatewayResult(
      TurnResult turn, String workerId, String workerName, String model) {}

  private final ObjectMapper objectMapper;
  private final AiNodeRepository nodes;
  private final String gatewayUrl;
  private final String serviceToken;
  private final Duration connectTimeout;
  private final Duration readTimeout;
  private final Duration requestTimeout;
  private final Duration cancelPollInterval;
  private final HttpClient httpClient;

  public GatewayTurnStreamer(
      ObjectMapper objectMapper,
      AiNodeRepository nodes,
      @Value("${ai.gateway.url:http://fitz-net-ai:8080}") String gatewayUrl,
      @Value("${ai.gateway.service-token:}") String serviceToken,
      @Value("${ollama.connect-timeout:5s}") Duration connectTimeout,
      @Value("${ollama.read-timeout:180s}") Duration readTimeout,
      @Value("${ai.gateway.request-timeout:10m}") Duration requestTimeout,
      @Value("${ai.chat.cancel-poll-interval:1s}") Duration cancelPollInterval) {
    this.objectMapper = objectMapper;
    this.nodes = nodes;
    this.gatewayUrl = stripTrailingSlash(gatewayUrl);
    this.serviceToken = serviceToken == null ? "" : serviceToken;
    this.connectTimeout = connectTimeout;
    this.readTimeout = readTimeout;
    this.requestTimeout = requestTimeout;
    this.cancelPollInterval = cancelPollInterval;
    this.httpClient =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(connectTimeout)
            .build();
  }

  public GatewayResult stream(
      TurnRequest request, String assistantMessageId, List<String> poolIds, ChatEventSink sink) {
    if (serviceToken.isBlank() || gatewayUrl.isBlank()) {
      return new GatewayResult(
          errorResult(
              request.receivedAtNanos(),
              ChatErrorCodes.NO_NODE_AVAILABLE,
              "AI gateway is not configured"),
          null,
          null,
          null);
    }
    if (poolIds == null || poolIds.isEmpty()) {
      return new GatewayResult(
          errorResult(
              request.receivedAtNanos(),
              ChatErrorCodes.NO_NODE_AVAILABLE,
              "No authorized worker pools available"),
          null,
          null,
          null);
    }
    return new Run(request, assistantMessageId, poolIds, sink).execute();
  }

  private static String stripTrailingSlash(String url) {
    if (url == null) {
      return "";
    }
    String trimmed = url.strip();
    return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
  }

  private static TurnResult errorResult(long receivedAtNanos, String code, String message) {
    long totalMs =
        receivedAtNanos == 0 ? 0L : Math.max(0L, System.nanoTime() - receivedAtNanos) / 1_000_000L;
    return new TurnResult(
        Ended.ERROR,
        "",
        null,
        null,
        null,
        new TurnStats(null, totalMs, 0L, null, null),
        "error",
        new TurnError(code, message),
        false);
  }

  private final class Run {
    private final TurnRequest request;
    private final String requestId;
    private final List<String> poolIds;
    private final ChatEventSink sink;
    private final ReentrantLock sinkLock = new ReentrantLock();
    private final CountDownLatch finished = new CountDownLatch(1);
    private final long startedAtNanos = System.nanoTime();
    private final long receivedAtNanos;
    private final Map<String, String> workerNames = new HashMap<>();

    private volatile CompletableFuture<HttpResponse<InputStream>> pending;
    private volatile InputStream responseBody;
    private volatile boolean silenceTimedOut;
    private volatile long lastUpstreamNanos = startedAtNanos;
    private volatile boolean cancelled;
    private volatile boolean deadlineExceeded;
    private volatile long lastWriteNanos = startedAtNanos;

    private final StringBuilder content = new StringBuilder();
    private final StringBuilder thinking = new StringBuilder();
    private int chunks;
    private long firstOutputNanos;
    private long firstThinkingNanos;
    private long firstTokenNanos;

    private int activitySequence;
    private boolean activityStarted;
    private boolean activityTerminated;
    private boolean generatingActivitySent;
    private List<Map<String, String>> activeAssignments = List.of();
    private String assignedWorkerId;
    private String assignedWorkerName;
    private String assignedModel;

    private Ended ended;
    private TurnError error;
    private String finishReason;
    private Integer promptTokens;
    private Integer completionTokens;

    Run(TurnRequest request, String requestId, List<String> poolIds, ChatEventSink sink) {
      this.request = request;
      this.requestId = requestId;
      this.poolIds = List.copyOf(poolIds);
      this.sink = sink;
      this.receivedAtNanos =
          request.receivedAtNanos() != 0 ? request.receivedAtNanos() : startedAtNanos;
    }

    GatewayResult execute() {
      Thread ticker = new Thread(MdcPropagation.wrap(this::tick), "ai-gateway-keepalive");
      ticker.setDaemon(true);
      ticker.start();
      try {
        run();
      } catch (UncheckedIOException clientGone) {
        cancelled = true;
      } catch (IOException ex) {
        classify(ex);
      } catch (JacksonException ex) {
        fail(ChatErrorCodes.NODE_ERROR, "AI gateway sent an unreadable response");
      } catch (RuntimeException ex) {
        logger.error("Gateway turn {} failed unexpectedly", requestId, ex);
        fail(ChatErrorCodes.INTERNAL, "Unexpected error while generating");
      } finally {
        terminateActivityQuietly();
        finished.countDown();
        disconnect();
        joinQuietly(ticker);
      }
      return new GatewayResult(result(), assignedWorkerId, assignedWorkerName, assignedModel);
    }

    private void run() throws IOException {
      HttpResponse<InputStream> response = open();
      int status = response.statusCode();
      if (status / 100 != 2) {
        byte[] body = response.body().readNBytes(4096);
        handleErrorResponse(status, body);
        return;
      }
      try (BufferedReader reader =
          new BufferedReader(
              new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          lastUpstreamNanos = System.nanoTime();
          if (System.nanoTime() - startedAtNanos > requestTimeout.toNanos()) {
            deadlineExceeded = true;
            fail(
                ChatErrorCodes.TIMEOUT,
                "Generation exceeded the " + requestTimeout.toSeconds() + "s limit");
            return;
          }
          if (line.isBlank()) {
            continue;
          }
          JsonNode event = objectMapper.readTree(line);
          if (event.hasNonNull("activity")) {
            onActivity(event.get("activity"));
            continue;
          }
          if (event.hasNonNull("error")) {
            onErrorNode(event.get("error"));
            return;
          }
          if (event.path("done").asBoolean(false)) {
            JsonNode msg = event.path("message");
            if (!msg.path("thinking").asText("").isEmpty()
                || !msg.path("content").asText("").isEmpty()) {
              onChunk(event);
            }
            complete(event);
            return;
          }
          onChunk(event);
        }
        fail(ChatErrorCodes.NODE_UNREACHABLE, "AI gateway closed the stream before finishing");
      }
    }

    private HttpResponse<InputStream> open() throws IOException {
      List<Map<String, Object>> messages = new ArrayList<>();
      if (request.systemPrompt() != null && !request.systemPrompt().isBlank()) {
        messages.add(Map.of("role", "system", "content", request.systemPrompt()));
      }
      for (TurnMessage message : request.messages()) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("role", message.role());
        entry.put("content", message.content());
        if (!message.imagesBase64().isEmpty()) {
          entry.put("images", message.imagesBase64());
        }
        messages.add(entry);
      }

      Map<String, Object> body = new LinkedHashMap<>();
      body.put("version", 1);
      body.put("requestId", requestId);
      body.put("alias", "fitz-auto");
      body.put("stream", true);
      body.put("deadline", Instant.now().plus(requestTimeout).toString());
      body.put("poolIds", poolIds);
      body.put("contextLength", request.numCtx());
      if (request.temperature() != null) {
        body.put("temperature", request.temperature());
      }
      if (request.think()) {
        body.put("think", true);
      }
      RoutedTarget target = request.target();
      if (target != null) {
        if (!target.auto() && target.nodeId() != null && !target.nodeId().isBlank()) {
          body.put("workerId", target.nodeId());
        }
        if (target.model() != null && !target.model().isBlank()) {
          body.put("model", target.model());
        }
      }
      body.put("messages", messages);

      byte[] payload = objectMapper.writeValueAsBytes(body);
      HttpRequest httpRequest =
          HttpRequest.newBuilder(URI.create(gatewayUrl + "/internal/ai/chat"))
              .header("Content-Type", "application/json")
              .header("X-Fitz-Service-Token", serviceToken)
              .header("X-Correlation-ID", requestId)
              .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
              .build();
      CompletableFuture<HttpResponse<InputStream>> future =
          httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
      pending = future;
      if (cancelled || deadlineExceeded || silenceTimedOut) {
        disconnect();
      }
      HttpResponse<InputStream> response;
      try {
        response = future.get();
      } catch (ExecutionException ex) {
        Throwable cause = ex.getCause();
        throw cause instanceof IOException io ? io : new IOException(cause);
      } catch (CancellationException ex) {
        throw new IOException("Request cancelled", ex);
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted", ex);
      }
      responseBody = response.body();
      lastUpstreamNanos = System.nanoTime();
      if (cancelled || deadlineExceeded || silenceTimedOut) {
        disconnect();
      }
      return response;
    }

    private void onActivity(JsonNode activity) {
      String type = activity.path("type").asText("");
      if ("terminated".equals(type)) {
        activeAssignments = List.of();
        emitActivity("terminated", List.of(), true);
        return;
      }
      List<Map<String, String>> translated = new ArrayList<>();
      for (JsonNode item : activity.path("assignments")) {
        String workerId = item.path("workerId").asText("");
        String model = sanitizeLabel(item.path("model").asText(""), "Private model");
        String workerName = resolveWorkerName(workerId);
        if (assignedWorkerId == null || "reassigned".equals(type)) {
          assignedWorkerId = workerId.isBlank() ? null : workerId;
          assignedWorkerName = workerName;
          assignedModel = item.path("model").asText(null);
        }
        translated.add(Map.of("workerName", workerName, "model", model));
      }
      if (translated.isEmpty()) {
        return;
      }
      activeAssignments = List.copyOf(translated);
      generatingActivitySent = false;
      String state = chunks > 0 ? "generating" : "loading";
      if ("generating".equals(state)) {
        generatingActivitySent = true;
      }
      emitActivity(state, activeAssignments, true);
    }

    private String resolveWorkerName(String workerId) {
      if (workerId == null || workerId.isBlank()) {
        return "Worker";
      }
      return workerNames.computeIfAbsent(
          workerId,
          id ->
              nodes
                  .findById(id)
                  .map(AiNode::getName)
                  .map(name -> sanitizeLabel(name, "Worker"))
                  .orElse("Worker"));
    }

    private static String sanitizeLabel(String raw, String fallback) {
      if (raw == null || raw.isBlank() || ADDRESS_LIKE.matcher(raw).find()) {
        return fallback;
      }
      return raw.strip();
    }

    private void emitActivity(
        String state, List<Map<String, String>> assignments, boolean throwOnGone) {
      if (activityTerminated) {
        return;
      }
      activityStarted = true;
      if ("terminated".equals(state)) {
        activityTerminated = true;
      }
      Map<String, Object> payload = new LinkedHashMap<>();
      payload.put("requestId", requestId);
      payload.put("sequence", ++activitySequence);
      payload.put("state", state);
      payload.put("assignments", assignments);
      if (throwOnGone) {
        emit("activity", payload);
      } else {
        emitQuietly("activity", payload);
      }
    }

    private void terminateActivityQuietly() {
      if (activityStarted && !activityTerminated) {
        emitActivity("terminated", List.of(), false);
      }
    }

    private void onChunk(JsonNode chunk) {
      if (++chunks == 1) {
        emit("status", Map.of("phase", "generating"));
        if (!activeAssignments.isEmpty() && !generatingActivitySent) {
          generatingActivitySent = true;
          emitActivity("generating", activeAssignments, true);
        }
      }
      JsonNode message = chunk.path("message");
      String thought = message.path("thinking").asText("");
      if (!thought.isEmpty()) {
        thinking.append(thought);
        emit("thinking", Map.of("content", thought));
        long now = System.nanoTime();
        if (firstThinkingNanos == 0) {
          firstThinkingNanos = now;
        }
        if (firstOutputNanos == 0) {
          firstOutputNanos = now;
        }
      }
      String text = message.path("content").asText("");
      if (!text.isEmpty()) {
        content.append(text);
        emit("token", Map.of("content", text));
        long now = System.nanoTime();
        if (firstTokenNanos == 0) {
          firstTokenNanos = now;
        }
        if (firstOutputNanos == 0) {
          firstOutputNanos = now;
        }
      }
    }

    private void complete(JsonNode last) {
      promptTokens =
          last.hasNonNull("prompt_eval_count") ? last.get("prompt_eval_count").asInt() : null;
      completionTokens = last.hasNonNull("eval_count") ? last.get("eval_count").asInt() : null;
      finishReason = "length".equals(last.path("done_reason").asText("")) ? "length" : "stop";
      ended = Ended.COMPLETED;
    }

    private void handleErrorResponse(int status, byte[] body) {
      logger.warn("AI gateway returned HTTP {} for request {}", status, requestId);
      try {
        JsonNode root = objectMapper.readTree(body);
        if (root.hasNonNull("error")) {
          onErrorNode(root.get("error"));
          return;
        }
      } catch (RuntimeException ignored) {
        // fall through to status mapping
      }
      fail(mapHttpStatus(status), "AI gateway returned HTTP " + status);
    }

    private void onErrorNode(JsonNode err) {
      String code = err.path("code").asText("");
      String message = err.path("message").asText("AI gateway error");
      fail(mapErrorCode(code), message);
    }

    private static String mapErrorCode(String gatewayCode) {
      return switch (gatewayCode) {
        case "no_capacity" -> ChatErrorCodes.NO_NODE_AVAILABLE;
        case "deadline_exceeded" -> ChatErrorCodes.TIMEOUT;
        case "quota_exceeded" -> ChatErrorCodes.QUOTA_EXCEEDED;
        default -> ChatErrorCodes.NODE_ERROR;
      };
    }

    private static String mapHttpStatus(int status) {
      return switch (status) {
        case 429 -> ChatErrorCodes.QUOTA_EXCEEDED;
        case 503 -> ChatErrorCodes.NO_NODE_AVAILABLE;
        case 504 -> ChatErrorCodes.TIMEOUT;
        default -> ChatErrorCodes.NODE_ERROR;
      };
    }

    private void fail(String code, String message) {
      ended = Ended.ERROR;
      error = new TurnError(code, message);
    }

    private void classify(IOException ex) {
      if (cancelled) {
        return;
      }
      if (deadlineExceeded) {
        fail(
            ChatErrorCodes.TIMEOUT,
            "Generation exceeded the " + requestTimeout.toSeconds() + "s limit");
      } else if (silenceTimedOut
          || (ex instanceof HttpTimeoutException && !(ex instanceof HttpConnectTimeoutException))) {
        logger.warn("AI gateway timed out for request {}", requestId);
        fail(
            ChatErrorCodes.TIMEOUT,
            "AI gateway stopped responding for " + readTimeout.toSeconds() + "s");
      } else {
        logger.warn("Failed to reach AI gateway for request {}: {}", requestId, ex.toString());
        fail(ChatErrorCodes.NODE_UNREACHABLE, "Could not reach AI gateway");
      }
    }

    private TurnResult result() {
      Ended outcome;
      String reason;
      if (ended == Ended.COMPLETED) {
        outcome = Ended.COMPLETED;
        reason = finishReason;
      } else if (cancelled) {
        outcome = Ended.CANCELLED;
        reason = "cancelled";
      } else {
        outcome = Ended.ERROR;
        reason = "error";
        if (error == null) {
          error = new TurnError(ChatErrorCodes.INTERNAL, "Unexpected error while generating");
        }
      }
      long now = System.nanoTime();
      TurnStats stats =
          new TurnStats(
              firstOutputNanos == 0 ? null : millis(firstOutputNanos - receivedAtNanos),
              millis(now - receivedAtNanos),
              0L,
              firstThinkingNanos != 0 && firstTokenNanos != 0
                  ? millis(firstTokenNanos - firstThinkingNanos)
                  : null,
              null);
      return new TurnResult(
          outcome,
          content.toString(),
          thinking.isEmpty() ? null : thinking.toString(),
          outcome == Ended.COMPLETED ? promptTokens : null,
          outcome == Ended.COMPLETED ? completionTokens : null,
          stats,
          reason,
          outcome == Ended.ERROR ? error : null,
          chunks > 0);
    }

    private void emit(String name, Map<String, ?> data) {
      sinkLock.lock();
      try {
        sink.event(name, data);
        lastWriteNanos = System.nanoTime();
      } catch (UncheckedIOException clientGone) {
        cancelled = true;
        throw clientGone;
      } finally {
        sinkLock.unlock();
      }
    }

    private void emitQuietly(String name, Map<String, ?> data) {
      sinkLock.lock();
      try {
        sink.event(name, data);
        lastWriteNanos = System.nanoTime();
      } catch (UncheckedIOException ignored) {
        // client already gone
      } finally {
        sinkLock.unlock();
      }
    }

    private void tick() {
      long pollNanos = Math.max(1, cancelPollInterval.toNanos());
      long maxNanos = requestTimeout.toNanos();
      long silenceNanos = readTimeout.toNanos();
      try {
        while (finished.getCount() > 0) {
          long now = System.nanoTime();
          long untilDeadline = maxNanos - (now - startedAtNanos);
          if (untilDeadline <= 0) {
            deadlineExceeded = true;
            logger.warn("Gateway turn {} exceeded max duration {}, cancelling", requestId, requestTimeout);
            disconnect();
            return;
          }
          long untilSilence = silenceNanos - (now - lastUpstreamNanos);
          if (untilSilence <= 0) {
            silenceTimedOut = true;
            disconnect();
            return;
          }
          long untilPoll = pollNanos - (now - lastWriteNanos);
          if (untilPoll > 0) {
            long wait = Math.min(untilPoll, Math.min(untilDeadline, untilSilence));
            if (finished.await(wait, TimeUnit.NANOSECONDS)) {
              return;
            }
            continue;
          }
          if (!keepAliveOrDisconnect()) {
            return;
          }
        }
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
      }
    }

    private boolean keepAliveOrDisconnect() {
      sinkLock.lock();
      try {
        if (finished.getCount() == 0) {
          return false;
        }
        sink.keepAlive();
        lastWriteNanos = System.nanoTime();
        return true;
      } catch (UncheckedIOException clientGone) {
        cancelled = true;
        logger.info("Client disconnected from gateway turn {}, cancelling", requestId);
        disconnect();
        return false;
      } finally {
        sinkLock.unlock();
      }
    }

    private void disconnect() {
      CompletableFuture<HttpResponse<InputStream>> future = pending;
      if (future != null) {
        future.cancel(true);
      }
      InputStream body = responseBody;
      if (body != null) {
        try {
          body.close();
        } catch (IOException ignored) {
          // already gone
        }
      }
    }

    private void joinQuietly(Thread ticker) {
      try {
        ticker.join(5_000);
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
      }
    }

    private long millis(long nanos) {
      return Math.max(0, nanos) / 1_000_000;
    }
  }
}
