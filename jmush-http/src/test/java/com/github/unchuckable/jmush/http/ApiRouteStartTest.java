package com.github.unchuckable.jmush.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.unchuckable.jmush.model.DbRef;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** {@link ApiRoute.Start}: a client that gave up and the game thread agree on what happened. */
class ApiRouteStartTest {

  @Test
  void aStartTheClientHasGivenUpOnNeverRuns() {
    AtomicInteger runs = new AtomicInteger();
    ApiRoute.Start start =
        new ApiRoute.Start(
            () -> {
              runs.incrementAndGet();
              return HttpApi.Started.error(404, "");
            });
    assertThrows(TimeoutException.class, () -> start.await(1, 10_000));
    start.run(); // the game thread gets to it at last
    assertEquals(0, runs.get());
  }

  @Test
  void aStartThatHasBegunIsWaitedFor() throws Exception {
    CountDownLatch begun = new CountDownLatch(1);
    CountDownLatch end = new CountDownLatch(1);
    HttpApi.Started answer = HttpApi.Started.error(404, "");
    ApiRoute.Start start =
        new ApiRoute.Start(
            () -> {
              begun.countDown();
              awaitQuietly(end);
              return answer;
            });
    Thread game = new Thread(start);
    game.start();
    begun.await();
    Thread later =
        new Thread(
            () -> {
              try {
                Thread.sleep(50);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              end.countDown();
            });
    later.start();
    assertSame(answer, start.await(1, 10_000));
    game.join();
  }

  @Test
  void aStartThatTakesTooLongGivesItsSlotBack() throws Exception {
    HttpApi.Key key = new HttpApi.Key(DbRef.of(1), "", null);
    ApiRequest request = new ApiRequest(DbRef.of(1), 100, "GET", Map.of(), key);
    CountDownLatch begun = new CountDownLatch(1);
    CountDownLatch end = new CountDownLatch(1);
    ApiRoute.Start start =
        new ApiRoute.Start(
            () -> {
              key.open++;
              begun.countDown();
              awaitQuietly(end);
              return new HttpApi.Started(200, "", request, 1000);
            });
    Thread game = new Thread(start);
    game.start();
    begun.await();
    assertThrows(TimeoutException.class, () -> start.await(1, 1));
    end.countDown();
    game.join();
    assertEquals(0, key.open);
    assertFalse(request.isOpen());
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
