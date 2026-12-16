package org.fitznet.fitznetapi.dto.responses;

import java.util.List;

/** Every device on the linked HubSpace account. */
public record HubspaceDeviceListDto(List<HubspaceDeviceDto> devices) {}
