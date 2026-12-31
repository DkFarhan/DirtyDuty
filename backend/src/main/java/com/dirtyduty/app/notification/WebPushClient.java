package com.dirtyduty.app.notification;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutionException;
import org.jose4j.lang.JoseException;

public interface WebPushClient {
  int send(
      String publicKey,
      String privateKey,
      String subject,
      String endpoint,
      String subscriptionPublicKey,
      String authSecret,
      byte[] payload)
      throws IOException,
          GeneralSecurityException,
          JoseException,
          ExecutionException,
          InterruptedException;

  /** As above, for a push the service must not deliver later than this many seconds from now. */
  default int sendWithin(
      int seconds,
      String publicKey,
      String privateKey,
      String subject,
      String endpoint,
      String subscriptionPublicKey,
      String authSecret,
      byte[] payload)
      throws IOException,
          GeneralSecurityException,
          JoseException,
          ExecutionException,
          InterruptedException {
    return send(
        publicKey, privateKey, subject, endpoint, subscriptionPublicKey, authSecret, payload);
  }
}
