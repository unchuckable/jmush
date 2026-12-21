package com.github.unchuckable.jmush.module;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.util.concurrent.Executor;

/**
 * A module's HTTP handler for the requests under its prefix ({@link ModuleContext#http}), served by
 * the server's {@code http_listen} listener. It runs on the listener's threads, never the game
 * thread: anything touching the game goes through {@code game}, which runs it on the game thread at
 * the start of the next loop round.
 */
@FunctionalInterface
public interface HttpRoute {
  void handle(HttpExchange exchange, Executor game) throws IOException;
}
