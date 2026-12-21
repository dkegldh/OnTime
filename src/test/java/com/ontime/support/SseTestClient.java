package com.ontime.support;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * 실제 HTTP 로 SSE 스트림을 읽는 테스트 도우미. 받은 이벤트를 순서대로 큐에 넣고, 서버가 스트림을 닫으면 {@link #END} 를 넣는다.
 *
 * <p>MockMvc 는 비동기 응답을 끝까지 흘려보내지 않으므로, 연결 등록·하트비트·서버 종료를 보려면 실제 서버(랜덤 포트)가 필요하다.
 */
public final class SseTestClient implements AutoCloseable {

  /** 받은 이벤트. 하트비트(주석 줄)는 {@code name = ":"}, {@code data} 는 주석 내용이다. */
  public record Event(String name, String data) {}

  /** 서버가 스트림을 닫았음을 알리는 표시. */
  public static final Event END = new Event("<end>", "");

  private static final Duration WAIT = Duration.ofSeconds(5);

  private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
  private final CompletableFuture<HttpResponse<Stream<String>>> response;
  private volatile Stream<String> lines;

  private SseTestClient(HttpClient http, URI uri) {
    HttpRequest request =
        HttpRequest.newBuilder(uri).header("Accept", "text/event-stream").GET().build();
    response =
        http.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
            .thenApply(
                r -> {
                  if (r.statusCode() == 200) {
                    lines = r.body();
                    Thread reader = new Thread(() -> read(r.body()), "sse-test-reader");
                    reader.setDaemon(true);
                    reader.start();
                  }
                  return r;
                });
  }

  /** {@code uri} 로 연결한다. 응답 상태는 {@link #status()} 로 본다. */
  public static SseTestClient connect(HttpClient http, URI uri) {
    return new SseTestClient(http, uri);
  }

  /** 응답 상태 코드. 응답 헤더가 올 때까지 기다린다. */
  public int status() throws Exception {
    return response.get(WAIT.toSeconds(), TimeUnit.SECONDS).statusCode();
  }

  /** 다음 이벤트(하트비트 제외). 5초 안에 오지 않으면 실패한다. */
  public Event next() throws InterruptedException {
    while (true) {
      Event event = events.poll(WAIT.toMillis(), TimeUnit.MILLISECONDS);
      if (event == null) {
        throw new AssertionError("5초 안에 SSE 이벤트가 오지 않았습니다.");
      }
      if (!event.name().equals(":")) {
        return event;
      }
    }
  }

  /** 다음 하트비트. 5초 안에 오지 않으면 실패한다. */
  public Event nextHeartbeat() throws InterruptedException {
    while (true) {
      Event event = events.poll(WAIT.toMillis(), TimeUnit.MILLISECONDS);
      if (event == null) {
        throw new AssertionError("5초 안에 하트비트가 오지 않았습니다.");
      }
      if (event.name().equals(":")) {
        return event;
      }
    }
  }

  private void read(Stream<String> body) {
    String name = "message";
    StringBuilder data = new StringBuilder();
    try {
      for (String line : (Iterable<String>) body::iterator) {
        if (line.isEmpty()) {
          if (data.length() > 0) {
            events.add(new Event(name, data.toString()));
          }
          name = "message";
          data.setLength(0);
        } else if (line.startsWith(":")) {
          events.add(new Event(":", line.substring(1)));
        } else if (line.startsWith("event:")) {
          name = line.substring("event:".length()).strip();
        } else if (line.startsWith("data:")) {
          if (data.length() > 0) {
            data.append('\n');
          }
          data.append(line.substring("data:".length()).strip());
        }
      }
    } catch (RuntimeException e) {
      // 클라이언트가 먼저 닫은 경우. 끝 표시만 남긴다.
    }
    events.add(END);
  }

  @Override
  public void close() {
    Stream<String> current = lines;
    if (current != null) {
      current.close();
    }
    response.cancel(true);
  }
}
