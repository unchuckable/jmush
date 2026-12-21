package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.RequestContext;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** An API request's context: its method and arguments, and the answer the listener waits for. */
final class ApiRequest extends RequestContext {

  final String method;

  /** By lowercased name. */
  final Map<String, String> args;

  private final HttpApi.Key key;

  /** What the player was told, once the request is complete. */
  final CompletableFuture<String> answer = new CompletableFuture<>();

  ApiRequest(
      DbRef player, int outputLimit, String method, Map<String, String> args, HttpApi.Key key) {
    super(player, outputLimit);
    this.method = method;
    this.args = args;
    this.key = key;
  }

  @Override
  protected void completed(String output) {
    key.open--;
    answer.complete(output);
  }

  /** On the game thread, when the client was told it timed out. */
  void timedOut() {
    if (isOpen()) {
      close();
      key.open--;
    }
  }
}
