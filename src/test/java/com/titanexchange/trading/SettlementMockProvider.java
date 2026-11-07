package com.titanexchange.trading;

import com.titanexchange.settlement.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Java 앱과 Python 모의 금융기관을 실제 TLS로 연결하는 검증 도구입니다. */
final class SettlementMockProvider implements AutoCloseable {
  private final Path directory;
  private Process process;
  private HttpClient client;
  SettlementHttpGateway gateway;

  SettlementMockProvider(Path directory) throws Exception {
    this.directory = directory;
    var certificate =
        new ProcessBuilder(
                "openssl",
                "req",
                "-x509",
                "-newkey",
                "rsa:2048",
                "-nodes",
                "-keyout",
                directory.resolve("key.pem").toString(),
                "-out",
                directory.resolve("cert.pem").toString(),
                "-days",
                "1",
                "-subj",
                "/CN=localhost",
                "-addext",
                "subjectAltName=DNS:localhost")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    if (!certificate.waitFor(20, TimeUnit.SECONDS) || certificate.exitValue() != 0)
      throw new IllegalStateException("시험 인증서 생성 실패");
    Files.writeString(
        directory.resolve("secret"), Base64.getEncoder().encodeToString(new byte[32]));
    mode("CONFIRMED");
    start();
  }

  void mode(String mode) throws Exception {
    Files.writeString(directory.resolve("mode"), mode);
  }

  void restart() throws Exception {
    closeProcess();
    client.close();
    start();
  }

  private void start() throws Exception {
    Path ready = directory.resolve("ready");
    Files.deleteIfExists(ready);
    process =
        new ProcessBuilder(
                "python3",
                "dev/settlement/provider.py",
                "--port",
                "0",
                "--cert",
                directory.resolve("cert.pem").toString(),
                "--key",
                directory.resolve("key.pem").toString(),
                "--key-id",
                "test",
                "--secret-file",
                directory.resolve("secret").toString(),
                "--database",
                directory.resolve("provider.sqlite").toString(),
                "--mode-file",
                directory.resolve("mode").toString(),
                "--ready-file",
                ready.toString())
            .redirectOutput(directory.resolve("output.log").toFile())
            .redirectErrorStream(true)
            .start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!Files.exists(ready) && process.isAlive() && System.nanoTime() < deadline)
      Thread.sleep(20);
    if (!Files.exists(ready))
      throw new IllegalStateException(
          "모의 금융기관 시작 실패: " + Files.readString(directory.resolve("output.log")));
    var store = KeyStore.getInstance(KeyStore.getDefaultType());
    store.load(null, null);
    try (var input = Files.newInputStream(directory.resolve("cert.pem"))) {
      store.setCertificateEntry(
          "local", CertificateFactory.getInstance("X.509").generateCertificate(input));
    }
    var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trust.init(store);
    var ssl = SSLContext.getInstance("TLS");
    ssl.init(null, trust.getTrustManagers(), null);
    client =
        HttpClient.newBuilder()
            .sslContext(ssl)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    var factory = new JdkClientHttpRequestFactory(client);
    factory.setReadTimeout(Duration.ofSeconds(5));
    gateway =
        new SettlementHttpGateway(
            "https://localhost:" + Files.readString(ready),
            "test",
            new byte[32],
            RestClient.builder().requestFactory(factory).build());
  }

  private void closeProcess() throws Exception {
    if (process != null) {
      process.destroy();
      if (!process.waitFor(5, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
      }
    }
  }

  public void close() throws Exception {
    closeProcess();
    if (client != null) client.close();
  }
}
