package org.fitznet.fitznetapi.dto.responses;

/**
 * Whether the tree is ready to control. {@code linked}: a HubSpace account is connected.
 * {@code codePending}: a login is waiting for the code HubSpace emailed. {@code deviceId}: the
 * chosen tree, or null. {@code canManage}: the caller may link the account and choose the tree
 * (ADMIN only).
 */
public record ChristmasTreeStatusDto(
    boolean success,
    String message,
    boolean linked,
    String hubspaceUsername,
    boolean codePending,
    String deviceId,
    String deviceName,
    boolean canManage) {}
