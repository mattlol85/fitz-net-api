package org.fitznet.fitznetapi.service.christmastree;

/** HubSpace rejected the credentials, or the stored session is no longer valid. */
public class HubspaceAuthException extends HubspaceException {

  public HubspaceAuthException(String message) {
    super(message);
  }
}
