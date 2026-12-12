package com.ontime.global.idempotency;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * 요청 본문을 미리 다 읽어 두고 몇 번이든 다시 읽게 하는 요청. 컨트롤러가 본문을 읽기 전에 본문 해시를 구하려고 쓴다. ({@code
 * ContentCachingRequestWrapper} 는 컨트롤러가 읽은 뒤에야 내용을 가지므로 쓸 수 없다)
 */
class CachedBodyRequest extends HttpServletRequestWrapper {

  private final byte[] body;

  /**
   * 본문을 {@code maxBytes} 까지만 읽는다. 넘으면 {@link BodyTooLargeException}. 헤더 하나로 서버가 큰 본문을 메모리에 올리지
   * 않게 한다.
   */
  CachedBodyRequest(HttpServletRequest request, int maxBytes) throws IOException {
    super(request);
    if (request.getContentLengthLong() > maxBytes) {
      throw new BodyTooLargeException();
    }
    byte[] read = request.getInputStream().readNBytes(maxBytes + 1);
    if (read.length > maxBytes) {
      throw new BodyTooLargeException();
    }
    this.body = read;
  }

  /** 본문이 상한을 넘었다. */
  static class BodyTooLargeException extends RuntimeException {
    BodyTooLargeException() {
      super(null, null, false, false);
    }
  }

  byte[] getBody() {
    return body.clone();
  }

  @Override
  public ServletInputStream getInputStream() {
    ByteArrayInputStream in = new ByteArrayInputStream(body);
    return new ServletInputStream() {
      @Override
      public int read() {
        return in.read();
      }

      @Override
      public int read(byte[] b, int off, int len) {
        return in.read(b, off, len);
      }

      @Override
      public boolean isFinished() {
        return in.available() == 0;
      }

      @Override
      public boolean isReady() {
        return true;
      }

      @Override
      public void setReadListener(ReadListener listener) {
        throw new UnsupportedOperationException("비동기 읽기는 지원하지 않습니다.");
      }
    };
  }

  @Override
  public BufferedReader getReader() {
    String encoding = getCharacterEncoding();
    Charset charset = encoding != null ? Charset.forName(encoding) : StandardCharsets.UTF_8;
    return new BufferedReader(new InputStreamReader(getInputStream(), charset));
  }
}
