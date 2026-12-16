package org.fitznet.fitznetapi.service.christmastree;

/** HubSpace could not be reached or answered with an error. The message is safe to show users. */
public class HubspaceException extends RuntimeException {

  public HubspaceException(String message) {
    super(message);
  }
}
