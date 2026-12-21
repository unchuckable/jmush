package com.github.unchuckable.jmush.relay;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@code GET /health}: 200 if a process's one working thread runs a task within a second, else 503
 * -- for Kubernetes' probes, so a stuck loop is noticed and a starting one isn't sent traffic. The
 * server's HTTP listener ({@code net.HttpListener}) and the relay's health port share it.
 */
public final class HealthCheck implements HttpHandler {

  /** How long the loop may take to answer. */
  public static final long ANSWER_MILLIS = 1000;

  private final Executor loop;

  /** Checks {@code loop}, which runs what it's given on the working thread. */
  public HealthCheck(Executor loop) {
    this.loop = loop;
  }

  /** An HTTP server with only {@code /health}, for {@code loop} (the relay's). */
  public static HttpServer serve(InetSocketAddress address, Executor loop) throws IOException {
    HttpServer server = HttpServer.create(address, 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/health", new HealthCheck(loop));
    server.start();
    return server;
  }

  @Override
  public void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      if (!exchange.getRequestURI().getPath().equals("/health")) {
        respond(exchange, 404, "not found\n");
      } else if (!exchange.getRequestMethod().equals("GET")
          && !exchange.getRequestMethod().equals("HEAD")) {
        exchange.getResponseHeaders().set("Allow", "GET, HEAD");
        respond(exchange, 405, "method not allowed\n");
      } else if (answers()) {
        respond(exchange, 200, "ok\n");
      } else {
        respond(exchange, 503, "not answering\n");
      }
    }
  }

  private boolean answers() {
    CompletableFuture<Void> answered = new CompletableFuture<>();
    try {
      loop.execute(() -> answered.complete(null));
      answered.get(ANSWER_MILLIS, TimeUnit.MILLISECONDS);
      return true;
    } catch (TimeoutException | ExecutionException | RuntimeException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** A plain-text answer; none for {@code HEAD}. */
  public static void respond(HttpExchange exchange, int status, String text) throws IOException {
    byte[] body = text.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
    boolean head = exchange.getRequestMethod().equals("HEAD");
    exchange.sendResponseHeaders(status, head ? -1 : body.length);
    if (!head) {
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(body);
      }
    }
  }
}
