package org.fitznet.fitznetapi.controller;

import jakarta.validation.Valid;
import org.fitznet.fitznetapi.dto.requests.ChristmasTreeDeviceRequestDto;
import org.fitznet.fitznetapi.dto.requests.ChristmasTreeStateRequestDto;
import org.fitznet.fitznetapi.dto.requests.HubspaceCodeRequestDto;
import org.fitznet.fitznetapi.dto.requests.HubspaceLoginRequestDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeStatusDto;
import org.fitznet.fitznetapi.dto.responses.HubspaceDeviceListDto;
import org.fitznet.fitznetapi.dto.responses.TreeStateListDto;
import org.fitznet.fitznetapi.model.Permissions;
import org.fitznet.fitznetapi.service.christmastree.ChristmasTreeService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The HubSpace Christmas tree. Controlling it needs {@code CHRISTMAS_TREE} or {@code ADMIN};
 * linking the HubSpace account and choosing which of its devices is the tree needs {@code ADMIN},
 * since a HubSpace account can hold locks and other devices. The gRPC {@code ChristmasTreeService}
 * calls the same methods.
 */
@RestController
@RequestMapping("/christmas-tree")
@PreAuthorize("hasAnyAuthority('PERM_CHRISTMAS_TREE','PERM_ADMIN')")
public class ChristmasTreeController {

  private final ChristmasTreeService christmasTreeService;

  public ChristmasTreeController(ChristmasTreeService christmasTreeService) {
    this.christmasTreeService = christmasTreeService;
  }

  @GetMapping
  public ChristmasTreeStatusDto getChristmasTreeStatus() {
    return christmasTreeService.status(isAdmin());
  }

  /** Logs in to HubSpace; {@code codePending} in the reply means HubSpace emailed a code. */
  @PreAuthorize("hasAuthority('PERM_ADMIN')")
  @PostMapping("/hubspace/login")
  public ChristmasTreeStatusDto loginToHubspace(@RequestBody @Valid HubspaceLoginRequestDto request) {
    return christmasTreeService.login(currentUsername(), request.getEmail(), request.getPassword());
  }

  @PreAuthorize("hasAuthority('PERM_ADMIN')")
  @PostMapping("/hubspace/code")
  public ChristmasTreeStatusDto submitHubspaceCode(@RequestBody @Valid HubspaceCodeRequestDto request) {
    return christmasTreeService.submitCode(currentUsername(), request.getCode());
  }

  @PreAuthorize("hasAuthority('PERM_ADMIN')")
  @DeleteMapping("/hubspace")
  public ChristmasTreeStatusDto unlinkHubspace() {
    return christmasTreeService.unlink(currentUsername());
  }

  @PreAuthorize("hasAuthority('PERM_ADMIN')")
  @GetMapping("/hubspace/devices")
  public HubspaceDeviceListDto listHubspaceDevices() {
    return christmasTreeService.devices();
  }

  @PreAuthorize("hasAuthority('PERM_ADMIN')")
  @PutMapping("/device")
  public ChristmasTreeStatusDto selectChristmasTreeDevice(
      @RequestBody @Valid ChristmasTreeDeviceRequestDto request) {
    return christmasTreeService.selectDevice(currentUsername(), request.getDeviceId());
  }

  /** The tree's device info, every function it describes and its current states. */
  @GetMapping("/tree")
  public ChristmasTreeDto getChristmasTree() {
    return christmasTreeService.tree();
  }

  @GetMapping("/tree/state")
  public TreeStateListDto getChristmasTreeState() {
    return christmasTreeService.state();
  }

  @PutMapping("/tree/state")
  public TreeStateListDto setChristmasTreeState(
      @RequestBody @Valid ChristmasTreeStateRequestDto request) {
    return christmasTreeService.setState(currentUsername(), request);
  }

  private static String currentUsername() {
    return SecurityContextHolder.getContext().getAuthentication().getName();
  }

  private static boolean isAdmin() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    String admin = Permissions.authority(Permissions.ADMIN);
    return auth != null
        && auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).anyMatch(admin::equals);
  }
}
