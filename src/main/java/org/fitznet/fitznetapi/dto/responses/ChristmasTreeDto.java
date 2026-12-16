package org.fitznet.fitznetapi.dto.responses;

import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * The tree: its device info, every function it describes (HubSpace's raw function objects:
 * {@code functionClass}, {@code functionInstance}, {@code type}, {@code values} with names and
 * ranges) and its current states.
 */
public record ChristmasTreeDto(
    HubspaceDeviceDto device, List<JsonNode> functions, List<TreeStateDto> states) {}
