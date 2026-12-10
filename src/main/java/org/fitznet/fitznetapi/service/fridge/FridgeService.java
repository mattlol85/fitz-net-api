package org.fitznet.fitznetapi.service.fridge;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import org.fitznet.fitznetapi.dto.requests.FridgeItemRequestDto;
import org.fitznet.fitznetapi.dto.responses.DeleteFridgeItemResponseDto;
import org.fitznet.fitznetapi.dto.responses.FridgeItemDto;
import org.fitznet.fitznetapi.dto.responses.FridgeListDto;
import org.fitznet.fitznetapi.model.FridgeItem;
import org.fitznet.fitznetapi.repository.FridgeItemRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lori-Net's fridge expiration tracker: each user's own items. Someone else's item is a 404, the
 * same as a missing one.
 */
@Service
public class FridgeService {

  private static final Logger logger = LoggerFactory.getLogger(FridgeService.class);

  /** Most items one fridge holds; {@code GET /fridge} returns all of them. */
  public static final int MAX_ITEMS = 500;

  private static final Sort SOONEST_FIRST =
      Sort.by(Sort.Order.asc("expiresOn"), Sort.Order.asc("createdAt"));

  private final FridgeItemRepository items;

  public FridgeService(FridgeItemRepository items) {
    this.items = items;
  }

  public FridgeListDto list(String username) {
    var page = items.findByOwnerUsername(username, PageRequest.of(0, MAX_ITEMS, SOONEST_FIRST));
    return new FridgeListDto(
        page.stream().map(FridgeItemDto::from).toList(), items.countByOwnerUsername(username));
  }

  public FridgeItemDto create(String username, FridgeItemRequestDto request) {
    String expiresOn = parseDate(request.getExpiresOn());
    if (items.countByOwnerUsername(username) >= MAX_ITEMS) {
      throw badRequest("The fridge is full: at most " + MAX_ITEMS + " items");
    }
    Instant now = now();
    FridgeItem saved =
        items.save(
            FridgeItem.builder()
                .ownerUsername(username)
                .name(request.getName().trim())
                .quantity(blankToNull(request.getQuantity()))
                .expiresOn(expiresOn)
                .createdAt(now)
                .updatedAt(now)
                .build());
    logger.info("Fridge item {} added for {}", saved.getId(), username);
    return FridgeItemDto.from(saved);
  }

  public FridgeItemDto update(String username, String id, FridgeItemRequestDto request) {
    String expiresOn = parseDate(request.getExpiresOn());
    FridgeItem item = find(username, id);
    item.setName(request.getName().trim());
    item.setQuantity(blankToNull(request.getQuantity()));
    item.setExpiresOn(expiresOn);
    item.setUpdatedAt(now());
    return FridgeItemDto.from(items.save(item));
  }

  public DeleteFridgeItemResponseDto delete(String username, String id) {
    items.delete(find(username, id));
    logger.info("Fridge item {} removed for {}", id, username);
    return new DeleteFridgeItemResponseDto(id, true);
  }

  private FridgeItem find(String username, String id) {
    return items
        .findByIdAndOwnerUsername(id, username)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Fridge item not found"));
  }

  /** A real calendar date in {@code yyyy-MM-dd}, normalized; 2026-02-30 is a 400. */
  static String parseDate(String value) {
    try {
      return LocalDate.parse(value).toString();
    } catch (DateTimeParseException | NullPointerException e) {
      throw badRequest("expiresOn must be a real date like 2026-12-31");
    }
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private static ResponseStatusException badRequest(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }

  private static Instant now() {
    return Instant.now().truncatedTo(ChronoUnit.MILLIS);
  }
}
