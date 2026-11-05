package com.titanexchange.replay;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FinancialArchiveFilesTest {
  @TempDir Path directory;

  @Test
  void completeFileIsReadableButTruncationTrailingBytesAndDamageAreRejected() throws Exception {
    var files = new FinancialArchiveFiles(directory.toString());
    UUID dataset = UUID.randomUUID();
    String snapshot = "{\"balances\":[]}", journal = "{\"response\":{}}";
    var stored =
        files.write(
            dataset,
            new FinancialReplayMapper.Snapshot(0, snapshot, ReplayHash.of(snapshot)),
            1,
            snapshot,
            sequence ->
                new FinancialReplayMapper.Snapshot(sequence, journal, ReplayHash.of(journal)));
    assertThat(files.read(stored.id(), stored.checksum()).dataset()).isEqualTo(dataset);
    Path path = directory.resolve(stored.id() + ".titan");
    assertThat(Files.getPosixFilePermissions(path))
        .isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    byte[] bytes = Files.readAllBytes(path);
    Files.write(path, java.util.Arrays.copyOf(bytes, bytes.length - 1));
    assertThatThrownBy(() -> files.read(stored.id(), stored.checksum()))
        .hasMessage("FINANCIAL_ARCHIVE_INVALID");
    Files.write(path, bytes);
    Files.write(path, new byte[] {42}, StandardOpenOption.APPEND);
    assertThatThrownBy(() -> files.read(stored.id(), stored.checksum()))
        .hasMessage("FINANCIAL_ARCHIVE_INVALID");
    bytes[bytes.length - 1] ^= 1;
    Files.write(path, bytes);
    assertThatThrownBy(() -> files.read(stored.id(), stored.checksum()))
        .hasMessage("FINANCIAL_ARCHIVE_INVALID");
  }

  @Test
  void unfinishedWriteNeverPublishesACompleteFile() throws Exception {
    var files = new FinancialArchiveFiles(directory.toString());
    assertThatThrownBy(
            () ->
                files.write(
                    UUID.randomUUID(),
                    new FinancialReplayMapper.Snapshot(0, "{}", ReplayHash.of("{}")),
                    2,
                    "{}",
                    sequence -> {
                      throw new IllegalStateException("simulated interruption");
                    }))
        .hasMessage("simulated interruption");
    try (var paths = Files.list(directory)) {
      assertThat(paths.map(p -> p.getFileName().toString()).toList())
          .allMatch(name -> name.endsWith(".pending"));
    }
  }
}
