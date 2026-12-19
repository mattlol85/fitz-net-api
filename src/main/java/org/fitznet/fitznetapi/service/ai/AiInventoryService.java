package org.fitznet.fitznetapi.service.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.fitznet.fitznetapi.model.AiNode;
import org.fitznet.fitznetapi.repository.AiNodeRepository;
import org.springframework.stereotype.Service;

/**
 * Builds the internal v1 worker inventory snapshot consumed by {@code fitz-net-ai}'s
 * {@code WorkerDiscovery} (GET /internal/ai/inventory). Combines enrolled node metadata (poolId,
 * host telemetry from PR #107, internal VPN address) with {@link ModelCatalogService}'s effective
 * status, active job count, and Ollama model details.
 */
@Service
public class AiInventoryService {

  private final AiNodeRepository nodes;
  private final ModelCatalogService catalog;

  public AiInventoryService(AiNodeRepository nodes, ModelCatalogService catalog) {
    this.nodes = nodes;
    this.catalog = catalog;
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record InventoryNode(
      int version,
      String workerId,
      String poolId,
      String address,
      Instant lastHeartbeatAt,
      String status,
      int activeJobs,
      Long freeRamMiB,
      Long freeVramMiB,
      Long freeUnifiedMiB,
      String cpu,
      String gpu,
      List<InventoryModel> models) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record InventoryModel(
      String name,
      String digest,
      Long sizeBytes,
      Boolean loaded,
      Integer contextLength,
      boolean tools,
      boolean images,
      Long vramMiB) {}

  public List<InventoryNode> snapshot() {
    Map<String, AiNode> byId =
        nodes.findAll().stream().collect(Collectors.toMap(AiNode::getId, Function.identity()));
    return catalog.catalog(false).nodes().stream()
        .map(node -> toInventory(node, byId.get(node.id())))
        .toList();
  }

  private static InventoryNode toInventory(CatalogNode node, AiNode stored) {
    String poolId =
        stored != null && stored.getPoolId() != null && !stored.getPoolId().isBlank()
            ? stored.getPoolId()
            : "private";
    Integer freeVram = node.freeVramMb();
    Long freeVramMiB = freeVram == null ? null : Math.max(0L, freeVram.longValue());
    String cpu = stored == null || stored.getCpu() == null || stored.getCpu().isBlank()
        ? null
        : stored.getCpu();
    String gpu = stored == null || stored.getGpu() == null || stored.getGpu().isBlank()
        ? null
        : stored.getGpu();
    Long freeRamMiB = stored == null ? null : stored.getFreeRamMiB();
    List<InventoryModel> models =
        node.models().stream()
            .map(
                m ->
                    new InventoryModel(
                        m.name(),
                        m.digest(),
                        m.sizeBytes(),
                        m.loaded(),
                        m.contextLength(),
                        m.hasCapability("tools"),
                        m.hasCapability("vision"),
                        m.vramMb()))
            .toList();
    return new InventoryNode(
        1,
        node.id(),
        poolId,
        node.address(),
        node.lastHeartbeatAt(),
        node.status().name(),
        node.activeGenerations(),
        freeRamMiB,
        freeVramMiB,
        null,
        cpu,
        gpu,
        models);
  }
}
