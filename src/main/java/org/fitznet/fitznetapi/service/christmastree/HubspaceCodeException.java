package org.fitznet.fitznetapi.service.christmastree;

/** The emailed one-time code was wrong; the pending login can take another try. */
public class HubspaceCodeException extends HubspaceException {

  public HubspaceCodeException(String message) {
    super(message);
  }
}
