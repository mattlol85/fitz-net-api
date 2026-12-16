package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Body of {@code PUT /christmas-tree/device}: which HubSpace device is the tree. {@code deviceId}
 * is the metadevice {@code id} from {@code GET /christmas-tree/hubspace/devices}.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChristmasTreeDeviceRequestDto {

  @NotBlank(message = "deviceId must not be blank")
  @Size(max = 100, message = "deviceId must be at most 100 characters")
  String deviceId;
}
