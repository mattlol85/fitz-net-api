package org.fitznet.fitznetapi.dto.responses;

import java.util.List;

/** {@code GET /fridge}: soonest expiry first, at most 500; {@code total} counts every item. */
public record FridgeListDto(List<FridgeItemDto> items, long total) {}
