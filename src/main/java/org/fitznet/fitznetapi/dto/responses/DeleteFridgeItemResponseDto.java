package org.fitznet.fitznetapi.dto.responses;

/** {@code DELETE /fridge/{id}} returns the id and {@code deleted: true}, never a void body. */
public record DeleteFridgeItemResponseDto(String id, boolean deleted) {}
