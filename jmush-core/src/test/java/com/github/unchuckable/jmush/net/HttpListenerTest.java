package com.github.unchuckable.jmush.net;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpListenerTest {

  private final HttpClient client = HttpClient.newHttpClient();
  private GameServer server;
  private HttpListener http;
  private Thread thread;

  @BeforeEach
  void setUp() throws IOException {
    MushConfig config = MushConfig.defaults();
    Database db = new Database(config);
    Players.makeMinimal(db);
    server =
        new GameServer(
            new CommandProcessor(
                CommandTable.of(BuiltinCommands.all(), config),
                new MushcodeParser(TestParsers.BUILTINS.forConfig(config), config),
                db),
            TextFiles.none());
    server.bind(new InetSocketAddress("127.0.0.1", 0));
    http = HttpListener.start(new InetSocketAddress("127.0.0.1", 0), server);
  }

  private void run() {
    thread =
        new Thread(
            () -> {
              try {
                server.run();
              } catch (IOException e) {
                throw new RuntimeException(e);
              }
            });
    thread.start();
  }

  @AfterEach
  void tearDown() throws Exception {
    http.stop();
    if (thread != null) {
      server.shutdown();
      thread.join(5000);
    }
  }

  private HttpResponse<String> send(String method, String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.port() + path))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void healthyWhileTheGameLoopRuns() throws Exception {
    run();
    HttpResponse<String> answer = send("GET", "/health");
    assertEquals(200, answer.statusCode());
    assertEquals("ok\n", answer.body());
    assertEquals(200, send("HEAD", "/health").statusCode());
  }

  @Test
  void notHealthyBeforeTheLoopRuns() throws Exception {
    assertEquals(503, send("GET", "/health").statusCode());
  }

  @Test
  void notHealthyWhileTheLoopIsStuck() throws Exception {
    run();
    CountDownLatch release = new CountDownLatch(1);
    server.execute(
        () -> {
          try {
            release.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    try {
      assertEquals(503, send("GET", "/health").statusCode());
    } finally {
      release.countDown();
    }
    assertEquals(200, send("GET", "/health").statusCode());
  }

  @Test
  void onlyHealthIsAnswered() throws Exception {
    run();
    assertEquals(404, send("GET", "/").statusCode());
    assertEquals(404, send("GET", "/health/more").statusCode());
    HttpResponse<String> post = send("POST", "/health");
    assertEquals(405, post.statusCode());
    assertEquals("GET, HEAD", post.headers().firstValue("Allow").orElse(""));
  }
}
