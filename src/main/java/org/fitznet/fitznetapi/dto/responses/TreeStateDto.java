package org.fitznet.fitznetapi.dto.responses;

import tools.jackson.databind.JsonNode;

/** One reported state. {@code lastUpdateTime} is epoch milliseconds, or null. */
public record TreeStateDto(
    String functionClass, String functionInstance, JsonNode value, Long lastUpdateTime) {}
