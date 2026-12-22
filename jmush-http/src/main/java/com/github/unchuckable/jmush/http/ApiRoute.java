package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.module.HttpRoute;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.relay.HealthCheck;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * {@code /api/<path>}: GET or POST with {@code Authorization: Bearer <key>}; arguments from the
 * query string and a form or JSON body. Runs on the listener's threads: it parses the request,
 * starts it on the game thread ({@link HttpApi#start}) and waits for its answer -- {@code
 * text/plain}, ANSI stripped -- up to {@code http_timeout}, then answers 504 and closes the
 * request. CORS for the {@code http_cors_origins}, preflights included.
 */
final class ApiRoute implements HttpRoute {

  static final String PREFIX = "/api/";

  /** The most body bytes a POST may have. */
  static final int MAX_BODY = 8192;

  /** How long the game thread may take to start a request before the client gets 503. */
  static final long START_MILLIS = 5000;

  private final HttpApi api;
  private final Database db;

  ApiRoute(HttpApi api, Database db) {
    this.api = api;
    this.db = db;
  }

  @Override
  public void handle(HttpExchange exchange, Executor game) throws IOException {
    try (exchange) {
      answer(exchange, game);
    }
  }

  private void answer(HttpExchange exchange, Executor game) throws IOException {
    Headers headers = exchange.getResponseHeaders();
    String origin = exchange.getRequestHeaders().getFirst("Origin");
    boolean cors = origin != null && api.allowsOrigin(origin);
    if (cors) {
      headers.set("Access-Control-Allow-Origin", origin);
      headers.add("Vary", "Origin");
    }
    String method = exchange.getRequestMethod();
    if (method.equals("OPTIONS")) {
      if (!cors) {
        HealthCheck.respond(exchange, 403, "origin not allowed\n");
        return;
      }
      headers.set("Access-Control-Allow-Methods", "GET, POST");
      headers.set("Access-Control-Allow-Headers", "Authorization, Content-Type");
      headers.set("Access-Control-Max-Age", "600");
      exchange.sendResponseHeaders(204, -1);
      return;
    }
    if (!method.equals("GET") && !method.equals("POST")) {
      headers.set("Allow", "GET, POST, OPTIONS");
      HealthCheck.respond(exchange, 405, "GET or POST\n");
      return;
    }
    String path = exchange.getRequestURI().getRawPath().substring(PREFIX.length() - 1);
    Map<String, String> args = new LinkedHashMap<>();
    try {
      form(exchange.getRequestURI().getRawQuery(), args);
      if (method.equals("POST")) {
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
          HealthCheck.respond(exchange, 413, "body too long\n");
          return;
        }
        String text = new String(body, StandardCharsets.UTF_8);
        String type = contentType(exchange.getRequestHeaders().getFirst("Content-Type"));
        if (type.equals("application/x-www-form-urlencoded")) {
          form(text, args);
        } else if (type.equals("application/json")) {
          Json.fields(text, args);
        } else if (body.length > 0) {
          HealthCheck.respond(exchange, 415, "a form or JSON body\n");
          return;
        }
      }
    } catch (IllegalArgumentException e) {
      HealthCheck.respond(exchange, 400, "bad request: " + e.getMessage() + "\n");
      return;
    }
    String secret = bearer(exchange.getRequestHeaders().getFirst("Authorization"));
    if (secret == null) {
      headers.set("WWW-Authenticate", "Bearer");
      HealthCheck.respond(exchange, 401, "no key\n");
      return;
    }
    Start start = new Start(() -> api.start(db, method, path, secret, args));
    game.execute(start);
    HttpApi.Started started;
    try {
      started = start.await(START_MILLIS, api.timeoutMillis);
    } catch (TimeoutException e) {
      HealthCheck.respond(exchange, 503, "the game is not answering\n");
      return;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      HealthCheck.respond(exchange, 503, "interrupted\n");
      return;
    } catch (ExecutionException e) {
      HealthCheck.respond(exchange, 500, "failed\n");
      return;
    }
    ApiRequest request = started.request();
    if (request == null) {
      if (started.status() == 401) {
        headers.set("WWW-Authenticate", "Bearer");
      }
      HealthCheck.respond(exchange, started.status(), started.message());
      return;
    }
    try {
      String output = request.answer.get(started.timeoutMillis(), TimeUnit.MILLISECONDS);
      HealthCheck.respond(exchange, 200, Ansi.strip(output));
    } catch (TimeoutException e) {
      game.execute(request::timedOut);
      HealthCheck.respond(exchange, 504, "timed out\n");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      game.execute(request::timedOut);
      HealthCheck.respond(exchange, 503, "interrupted\n");
    } catch (ExecutionException e) {
      HealthCheck.respond(exchange, 500, "failed\n");
    }
  }

  /**
   * A request's start on the game thread, which happens or doesn't: once the client has given up on
   * it (503), it won't run any more; once it runs, the client waits for it.
   */
  static final class Start implements Runnable {
    private final Supplier<HttpApi.Started> body;

    /** Taken by whoever comes first: the game thread to start, or the client to give up. */
    private final AtomicBoolean decided = new AtomicBoolean();

    private final CompletableFuture<HttpApi.Started> result = new CompletableFuture<>();

    Start(Supplier<HttpApi.Started> body) {
      this.body = body;
    }

    @Override
    public void run() {
      if (!decided.compareAndSet(false, true)) {
        return;
      }
      HttpApi.Started started = body.get();
      if (!result.complete(started) && started.request() != null) {
        started.request().timedOut(); // it took so long that the client has gone after all
      }
    }

    /**
     * Waits {@code startMillis} for the start to begin, then for one that has begun up to {@code
     * runMillis} more.
     *
     * @throws TimeoutException if it didn't begin, and now never will, or didn't end
     */
    HttpApi.Started await(long startMillis, long runMillis)
        throws InterruptedException, ExecutionException, TimeoutException {
      try {
        return result.get(startMillis, TimeUnit.MILLISECONDS);
      } catch (TimeoutException e) {
        if (decided.compareAndSet(false, true)) {
          throw e;
        }
      } catch (InterruptedException e) {
        decided.set(true);
        result.completeExceptionally(e);
        throw e;
      }
      try {
        return result.get(runMillis, TimeUnit.MILLISECONDS);
      } catch (TimeoutException e) {
        if (result.completeExceptionally(e)) {
          throw e;
        }
        return result.get(); // it ended in this very moment
      } catch (InterruptedException e) {
        result.completeExceptionally(e);
        throw e;
      }
    }
  }

  /** {@code Bearer <key>}'s key, or null. */
  static String bearer(String authorization) {
    if (authorization == null) {
      return null;
    }
    String value = authorization.strip();
    if (value.length() <= 7 || !CLocale.toLower(value.substring(0, 7)).equals("bearer ")) {
      return null;
    }
    String key = value.substring(7).strip();
    return key.isEmpty() ? null : key;
  }

  /** A Content-Type's media type, lowercased, without parameters. */
  static String contentType(String header) {
    if (header == null) {
      return "";
    }
    int semicolon = header.indexOf(';');
    return CLocale.toLower((semicolon < 0 ? header : header.substring(0, semicolon)).strip());
  }

  /** {@code a=1&b=2} into {@code args} (names lowercased; the first of a name wins). */
  static void form(String text, Map<String, String> args) {
    if (text == null || text.isEmpty()) {
      return;
    }
    for (String pair : text.split("&")) {
      if (pair.isEmpty()) {
        continue;
      }
      int equals = pair.indexOf('=');
      String name = equals < 0 ? pair : pair.substring(0, equals);
      String value = equals < 0 ? "" : pair.substring(equals + 1);
      args.putIfAbsent(
          CLocale.toLower(URLDecoder.decode(name, StandardCharsets.UTF_8)),
          URLDecoder.decode(value, StandardCharsets.UTF_8));
    }
  }
}
