package com.titanexchange.trading;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** 테스트 전용 PostgreSQL 중계기. COMMIT 완료 응답 한 개만 전달하지 않고 연결을 닫습니다. */
final class CommitReplyProxy implements AutoCloseable {
  private final ServerSocket listener = new ServerSocket();
  private final ExecutorService threads = Executors.newCachedThreadPool();
  private final List<Socket> sockets = new CopyOnWriteArrayList<>();
  private final AtomicBoolean armed = new AtomicBoolean();
  private final CountDownLatch dropped = new CountDownLatch(1);
  private final AtomicReference<Throwable> failure = new AtomicReference<>();
  private volatile boolean closing;

  CommitReplyProxy(String host, int port) throws IOException {
    listener.bind(new InetSocketAddress("127.0.0.1", 0));
    threads.submit(
        () -> {
          while (!closing) {
            try {
              Socket client = listener.accept();
              sockets.add(client);
              Socket database = new Socket();
              sockets.add(database);
              database.connect(new InetSocketAddress(host, port), 3000);
              var loseReply = new AtomicBoolean();
              threads.submit(() -> forwardRequests(client, database, loseReply));
              threads.submit(() -> forwardReplies(database, client, loseReply));
            } catch (IOException error) {
              if (!closing) failure.compareAndSet(null, error);
            }
          }
        });
  }

  int port() {
    return listener.getLocalPort();
  }

  void arm() {
    armed.set(true);
  }

  boolean awaitDrop() throws InterruptedException {
    return dropped.await(30, TimeUnit.SECONDS);
  }

  Throwable failure() {
    return failure.get();
  }

  private void forwardRequests(Socket client, Socket database, AtomicBoolean loseReply) {
    try {
      var input = new DataInputStream(client.getInputStream());
      var output = new DataOutputStream(database.getOutputStream());
      // SSL/GSS를 끈 테스트 연결의 첫 StartupMessage에는 타입 바이트가 없습니다.
      int startupLength = input.readInt();
      byte[] startup = payload(input, startupLength);
      output.writeInt(startupLength);
      output.write(startup);
      output.flush();
      while (true) {
        int type = input.readUnsignedByte();
        int length = input.readInt();
        byte[] body = payload(input, length);
        if (type == 'Q') {
          String query = new String(body, 0, body.length - 1, StandardCharsets.UTF_8).trim();
          if ((query.equalsIgnoreCase("COMMIT") || query.equalsIgnoreCase("COMMIT;"))
              && armed.compareAndSet(true, false)) loseReply.set(true);
        }
        output.writeByte(type);
        output.writeInt(length);
        output.write(body);
        output.flush();
      }
    } catch (IOException error) {
      // JDBC가 정상 종료하거나 의도한 연결 차단이 발생할 수 있습니다.
      if (!(error instanceof EOFException) && !client.isClosed() && !closing)
        failure.compareAndSet(null, error);
    } finally {
      closeSocket(client);
      closeSocket(database);
    }
  }

  private void forwardReplies(Socket database, Socket client, AtomicBoolean loseReply) {
    try {
      var input = new DataInputStream(database.getInputStream());
      var output = new DataOutputStream(client.getOutputStream());
      while (true) {
        int type = input.readUnsignedByte();
        int length = input.readInt();
        byte[] body = payload(input, length);
        if (loseReply.get()
            && type == 'C'
            && new String(body, StandardCharsets.UTF_8).equals("COMMIT\0")) {
          // PostgreSQL이 성공을 보냈지만 JDBC에는 아직 한 바이트도 전달하지 않았습니다.
          closeSocket(client);
          closeSocket(database);
          dropped.countDown();
          return;
        }
        output.writeByte(type);
        output.writeInt(length);
        output.write(body);
        output.flush();
      }
    } catch (IOException error) {
      if (!(error instanceof EOFException) && !database.isClosed() && !closing)
        failure.compareAndSet(null, error);
    } finally {
      closeSocket(client);
      closeSocket(database);
    }
  }

  private static byte[] payload(DataInputStream input, int length) throws IOException {
    if (length < 4 || length > 16 * 1024 * 1024) throw new IOException("잘못된 PostgreSQL 패킷 길이");
    byte[] body = input.readNBytes(length - 4);
    if (body.length != length - 4) throw new EOFException();
    return body;
  }

  private static void closeSocket(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
    }
  }

  @Override
  public void close() throws Exception {
    closing = true;
    listener.close();
    for (Socket socket : sockets) closeSocket(socket);
    threads.shutdownNow();
    if (!threads.awaitTermination(5, TimeUnit.SECONDS))
      throw new IllegalStateException("테스트 중계기 종료 시간 초과");
  }
}
