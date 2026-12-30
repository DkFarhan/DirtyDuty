package com.dirtyduty.app.notification;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.Security;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import nl.martijndwars.webpush.Encoding;
import nl.martijndwars.webpush.Notification;
import org.apache.http.Header;
import org.apache.http.HttpHeaders;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.util.EntityUtils;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.jose4j.lang.JoseException;
import org.springframework.stereotype.Component;

@Component
public class DefaultWebPushClient implements WebPushClient {
  /** The whole send, connecting included: a push service that hangs is a failed try, not a wait. */
  private static final Duration ANSWER_WITHIN = Duration.ofSeconds(15);

  /** How long the push service keeps a push for a phone that is off: just under an hour. */
  static final int KEEP_FOR_SECONDS = 3540;

  /**
   * One for all pushes, so those to the same service share connections. The library only writes the
   * request: its own sending starts a new client, with threads and a TLS handshake of its own, for
   * each push, and waits for an answer for ever.
   */
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .followRedirects(HttpClient.Redirect.NEVER)
          .connectTimeout(ANSWER_WITHIN)
          .build();

  public DefaultWebPushClient() {
    Security.addProvider(new BouncyCastleProvider());
  }

  @Override
  public int send(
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
    return sendWithin(
        KEEP_FOR_SECONDS,
        publicKey,
        privateKey,
        subject,
        endpoint,
        subscriptionPublicKey,
        authSecret,
        payload);
  }

  @Override
  public int sendWithin(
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
    // The URL rules again at send time (a row saved before they existed). No DNS lookup here: a
    // resolver hiccup must not look like a dead subscription, and the HTTP client resolves the
    // host itself anyway. 410 Gone makes the caller deactivate the subscription.
    if (!PushEndpointPolicy.isAllowedUrl(endpoint)) {
      return 410;
    }
    FcmCompatiblePushService pushService;
    try {
      pushService = new FcmCompatiblePushService(publicKey, privateKey, subject);
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("Web Push VAPID keys are invalid.", exception);
    }
    HttpPost post =
        pushService.preparePost(
            new Notification(endpoint, subscriptionPublicKey, authSecret, payload, seconds),
            Encoding.AES128GCM);
    CompletableFuture<HttpResponse<Void>> answer =
        http.sendAsync(requestOf(post), HttpResponse.BodyHandlers.discarding());
    try {
      return answer.get(ANSWER_WITHIN.toMillis(), TimeUnit.MILLISECONDS).statusCode();
    } catch (TimeoutException exception) {
      throw new IOException("The push service gave no answer in time.", exception);
    } finally {
      // Not answered (or interrupted): ends the request.
      answer.cancel(true);
    }
  }

  /** The library's request, header for header. */
  static HttpRequest requestOf(HttpPost post) throws IOException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(post.getURI().toString()))
            .POST(
                HttpRequest.BodyPublishers.ofByteArray(EntityUtils.toByteArray(post.getEntity())));
    for (Header header : post.getAllHeaders()) {
      // The client writes this one itself, from the body.
      if (!HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(header.getName())) {
        request.header(header.getName(), header.getValue());
      }
    }
    return request.build();
  }
}
