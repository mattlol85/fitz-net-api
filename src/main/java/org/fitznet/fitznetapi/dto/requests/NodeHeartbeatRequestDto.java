package org.fitznet.fitznetapi.dto.requests;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class NodeHeartbeatRequestDto {
  String status;
  List<String> models;
  String address;

  /** Optional GPU memory total, MiB (nvidia-smi memory.total). Absent leaves the stored value alone. */
  @Min(0)
  @Max(MAX_VRAM_MB)
  Integer vramTotalMb;

  /** Optional GPU memory in use by everything on the node, MiB. Absent leaves the stored value alone. */
  @Min(0)
  @Max(MAX_VRAM_MB)
  Integer vramUsedMb;

  /** Optional CPU model string (PR #107). Absent or blank leaves the stored value alone. */
  @jakarta.validation.constraints.Size(max = 128)
  String cpu;

  /** Optional GPU model string (PR #107). Absent or blank leaves the stored value alone. */
  @jakarta.validation.constraints.Size(max = 128)
  String gpu;

  /** Optional available physical RAM in MiB (PR #107). Absent leaves the stored value alone. */
  @Min(0)
  @Max(MAX_RAM_MIB)
  Long freeRamMiB;

  static final int MAX_VRAM_MB = 4_194_304;
  static final long MAX_RAM_MIB = 16_777_216L;

  public NodeHeartbeatRequestDto(String status, List<String> models, String address) {
    this(status, models, address, null, null, null, null, null);
  }

  public NodeHeartbeatRequestDto(
      String status,
      List<String> models,
      String address,
      Integer vramTotalMb,
      Integer vramUsedMb) {
    this(status, models, address, vramTotalMb, vramUsedMb, null, null, null);
  }
}
