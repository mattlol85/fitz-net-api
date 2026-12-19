package org.fitznet.fitznetapi.controller;

import java.util.List;
import org.fitznet.fitznetapi.service.ai.AiInventoryService;
import org.fitznet.fitznetapi.service.ai.AiInventoryService.InventoryNode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Service-authenticated internal endpoints consumed exclusively by {@code fitz-net-ai}. */
@RestController
public class InternalAiController {

  private final InferenceController inferenceController;
  private final AiInventoryService inventoryService;

  public InternalAiController(
      InferenceController inferenceController, AiInventoryService inventoryService) {
    this.inferenceController = inferenceController;
    this.inventoryService = inventoryService;
  }

  @GetMapping("/internal/ai/inventory")
  public List<InventoryNode> inventory(
      @RequestHeader(value = "X-Fitz-Service-Token", required = false) String serviceToken) {
    inferenceController.requireGateway(serviceToken);
    return inventoryService.snapshot();
  }
}
