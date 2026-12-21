package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.relay.HealthCheck;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The server's HTTP listener ({@code http_listen}): the JDK's HTTP server on threads of its own,
 * which parse requests and hand all game work to the game thread through the {@link GameServer}'s
 * {@link Executor} -- the network stays single-threaded where it matters. It answers {@code GET
 * /health} ({@link HealthCheck}: the game loop runs a task within a second); further routes are
 * added with {@link #route}. TLS is left to whatever is in front (an ingress).
 */
public final class HttpListener {

  private final HttpServer server;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

  private HttpListener(HttpServer server) {
    this.server = server;
  }

  /** Listens on {@code address}, checking {@code game}'s loop for {@code /health}. */
  public static HttpListener start(InetSocketAddress address, Executor game) throws IOException {
    HttpListener listener = new HttpListener(HttpServer.create(address, 0));
    listener.server.setExecutor(listener.threads);
    listener.route("/health", new HealthCheck(game));
    listener.server.start();
    return listener;
  }

  /** Answers requests whose path starts with {@code prefix} with {@code handler}. */
  public void route(String prefix, HttpHandler handler) {
    server.createContext(prefix, handler);
  }

  public int port() {
    return server.getAddress().getPort();
  }

  /** Stops listening; requests being answered get no more time. */
  public void stop() {
    server.stop(0);
    threads.shutdownNow();
  }
}
