package com.ontime.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 테스트용 가짜 Nominatim. JDK 내장 {@link HttpServer} 로 빈 포트에 뜨고, 테스트가 정한 응답(상태, 본문, 지연)을 돌려주며 받은 요청을
 * 기록한다. 공용 Nominatim 을 테스트에서 부르지 않기 위해 쓴다.
 */
public final class FakeNominatimServer implements AutoCloseable {

  /** 받은 요청 하나. 쿼리 파라미터는 디코딩한 값이다. */
  public record Request(String path, Map<String, String> params, String userAgent) {}

  private record Response(int status, String body, Duration delay) {}

  private final HttpServer server;
  private final ExecutorService executor = Executors.newCachedThreadPool();
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private volatile Response response = new Response(200, "[]", Duration.ZERO);

  public FakeNominatimServer() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/", this::handle);
    server.setExecutor(executor);
    server.start();
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** 다음 요청부터 이 상태와 JSON 본문으로 응답한다. 본문이 빈 문자열이면 본문 없이(Content-Length 0) 응답한다. */
  public void respond(int status, String body) {
    response = new Response(status, body, Duration.ZERO);
  }

  /** 다음 요청부터 {@code delay} 만큼 늦게 200 과 이 본문으로 응답한다. */
  public void respondAfter(Duration delay, String body) {
    response = new Response(200, body, delay);
  }

  public List<Request> requests() {
    return List.copyOf(requests);
  }

  /** 기록한 요청을 지우고 응답을 기본값(200, 빈 배열)으로 되돌린다. */
  public void reset() {
    requests.clear();
    response = new Response(200, "[]", Duration.ZERO);
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    Response current = response;
    requests.add(
        new Request(
            exchange.getRequestURI().getPath(),
            params(exchange.getRequestURI().getRawQuery()),
            exchange.getRequestHeaders().getFirst("User-Agent")));
    try {
      if (!current.delay().isZero()) {
        Thread.sleep(current.delay().toMillis());
      }
      byte[] body = current.body().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
      if (body.length == 0) {
        exchange.sendResponseHeaders(current.status(), -1);
      } else {
        exchange.sendResponseHeaders(current.status(), body.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(body);
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (IOException e) {
      // 클라이언트가 시간 초과로 먼저 끊은 경우
    } finally {
      exchange.close();
    }
  }

  private static Map<String, String> params(String rawQuery) {
    Map<String, String> params = new LinkedHashMap<>();
    if (rawQuery == null) {
      return params;
    }
    for (String pair : rawQuery.split("&")) {
      String[] kv = pair.split("=", 2);
      params.put(decode(kv[0]), kv.length > 1 ? decode(kv[1]) : "");
    }
    return params;
  }

  private static String decode(String value) {
    return URLDecoder.decode(value, StandardCharsets.UTF_8);
  }
}
