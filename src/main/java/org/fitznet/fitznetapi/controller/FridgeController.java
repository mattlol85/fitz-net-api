package org.fitznet.fitznetapi.controller;

import jakarta.validation.Valid;
import org.fitznet.fitznetapi.dto.requests.FridgeItemRequestDto;
import org.fitznet.fitznetapi.dto.responses.DeleteFridgeItemResponseDto;
import org.fitznet.fitznetapi.dto.responses.FridgeItemDto;
import org.fitznet.fitznetapi.dto.responses.FridgeListDto;
import org.fitznet.fitznetapi.service.fridge.FridgeService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The caller's own fridge: items with an expiration date (Lori-Net). Needs {@code LORINET_ACCESS}
 * or {@code ADMIN}; someone else's item is a 404. The gRPC {@code FridgeService} calls the same
 * methods.
 */
@RestController
@RequestMapping("/fridge")
@PreAuthorize("hasAnyAuthority('PERM_LORINET_ACCESS','PERM_ADMIN')")
public class FridgeController {

  private final FridgeService fridgeService;

  public FridgeController(FridgeService fridgeService) {
    this.fridgeService = fridgeService;
  }

  /** Every item, soonest expiry first (expired ones at the top), at most 500. */
  @GetMapping
  public FridgeListDto listFridgeItems() {
    return fridgeService.list(currentUsername());
  }

  @PostMapping
  public FridgeItemDto createFridgeItem(@RequestBody @Valid FridgeItemRequestDto request) {
    return fridgeService.create(currentUsername(), request);
  }

  @PutMapping("/{id}")
  public FridgeItemDto updateFridgeItem(
      @PathVariable String id, @RequestBody @Valid FridgeItemRequestDto request) {
    return fridgeService.update(currentUsername(), id, request);
  }

  /** Eaten or thrown out: the item is gone for good. */
  @DeleteMapping("/{id}")
  public DeleteFridgeItemResponseDto deleteFridgeItem(@PathVariable String id) {
    return fridgeService.delete(currentUsername(), id);
  }

  private static String currentUsername() {
    return SecurityContextHolder.getContext().getAuthentication().getName();
  }
}
