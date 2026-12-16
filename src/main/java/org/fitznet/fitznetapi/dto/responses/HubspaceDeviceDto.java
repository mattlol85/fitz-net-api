package org.fitznet.fitznetapi.dto.responses;

import java.util.List;

/**
 * A HubSpace device. {@code id} is the metadevice id used by every other call; {@code deviceId} is
 * the hardware id, which is what the QR code by the power cord usually carries.
 */
public record HubspaceDeviceDto(
    String id,
    String deviceId,
    String name,
    String deviceClass,
    String model,
    String manufacturer,
    String image,
    List<String> children) {}
