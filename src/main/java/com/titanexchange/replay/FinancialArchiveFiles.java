package com.titanexchange.replay;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.LongFunction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 부분 파일은 .pending으로 남깁니다. 완성·fsync·원자적 이름 변경 후에만 DB에 등록합니다. */
@Component
public class FinancialArchiveFiles {
  private static final int MAGIC = 0x54495435;
  private static final int VERSION = 1;
  private final Path directory;

  public FinancialArchiveFiles(
      @Value("${titan.replay.archive-directory:dev/runtime/financial-archives}") String directory) {
    this.directory = Path.of(directory).toAbsolutePath().normalize();
  }

  public record Stored(UUID id, String checksum) {}

  public record Recovered(UUID dataset, long from, long through, String checkpoint) {}

  public Stored write(
      UUID dataset,
      FinancialReplayMapper.Snapshot snapshot,
      long through,
      String checkpoint,
      LongFunction<FinancialReplayMapper.Snapshot> journal) {
    UUID id = UUID.randomUUID();
    Path pending = directory.resolve(id + ".pending"), target = path(id);
    try {
      Files.createDirectories(
          directory,
          java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
              java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
      if (Files.isSymbolicLink(directory)) throw new IOException("archive directory is a symlink");
      MessageDigest digest = sha256();
      try (var file =
              FileChannel.open(
                  pending,
                  Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                  java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                      java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
          var output =
              new DataOutputStream(
                  new BufferedOutputStream(
                      new DigestOutputStream(
                          java.nio.channels.Channels.newOutputStream(file), digest)))) {
        output.writeInt(MAGIC);
        output.writeInt(VERSION);
        output.writeUTF(dataset.toString());
        output.writeLong(snapshot.sequence());
        output.writeLong(through);
        ReplayHash.verify(snapshot.body(), snapshot.checksum());
        frame(output, 'S', snapshot.sequence(), snapshot.body());
        for (long offset = 1; offset <= through - snapshot.sequence(); offset++) {
          long sequence = snapshot.sequence() + offset;
          var row = journal.apply(sequence);
          if (row == null || row.sequence() != sequence)
            throw new IllegalStateException("FINANCIAL_JOURNAL_GAP");
          ReplayHash.verify(row.body(), row.checksum());
          frame(output, 'J', sequence, row.body());
        }
        frame(output, 'C', through, checkpoint);
        output.flush();
        file.force(true);
      }
      Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE);
      try (var parent = FileChannel.open(directory, StandardOpenOption.READ)) {
        parent.force(true);
      }
      return new Stored(id, HexFormat.of().formatHex(digest.digest()));
    } catch (IOException error) {
      throw new IllegalStateException("FINANCIAL_ARCHIVE_WRITE_FAILED", error);
    }
  }

  public record Frame(char kind, long sequence, String body) {}

  public Recovered read(UUID id, String checksum) {
    return read(id, checksum, frame -> {});
  }

  public Recovered read(UUID id, String checksum, java.util.function.Consumer<Frame> visitor) {
    Path file = path(id);
    if (Files.isSymbolicLink(file)) throw new IllegalStateException("FINANCIAL_ARCHIVE_INVALID");
    try {
      if (Files.size(file) > 512_000_000) throw new IOException("archive too large");
      MessageDigest digest = sha256();
      try (var input =
          new DataInputStream(
              new BufferedInputStream(new DigestInputStream(Files.newInputStream(file), digest)))) {
        if (input.readInt() != MAGIC || input.readInt() != VERSION)
          throw new IOException("unknown archive version");
        UUID dataset = UUID.fromString(input.readUTF());
        long from = input.readLong(), through = input.readLong();
        if (from < 0 || through < from || through - from > 100_000)
          throw new IOException("sequence range invalid");
        visitor.accept(new Frame('S', from, frame(input, 'S', from)));
        for (long offset = 1; offset <= through - from; offset++)
          visitor.accept(new Frame('J', from + offset, frame(input, 'J', from + offset)));
        String checkpoint = frame(input, 'C', through);
        visitor.accept(new Frame('C', through, checkpoint));
        if (input.read() != -1) throw new IOException("unexpected trailing bytes");
        if (!HexFormat.of().formatHex(digest.digest()).equals(checksum))
          throw new IOException("file checksum mismatch");
        return new Recovered(dataset, from, through, checkpoint);
      }
    } catch (IOException | IllegalArgumentException error) {
      throw new IllegalStateException("FINANCIAL_ARCHIVE_INVALID", error);
    }
  }

  private static void frame(DataOutputStream out, char kind, long sequence, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    int limit = kind == 'J' ? 2_000_000 : FinancialStateReader.MAX_BYTES;
    if (bytes.length > limit) throw new IOException("frame too large");
    out.writeByte(kind);
    out.writeLong(sequence);
    out.writeInt(bytes.length);
    out.writeUTF(ReplayHash.of(body));
    out.write(bytes);
  }

  private static String frame(DataInputStream input, char kind, long sequence) throws IOException {
    if (input.readUnsignedByte() != kind || input.readLong() != sequence)
      throw new IOException("frame sequence mismatch");
    int length = input.readInt();
    if (length < 0 || length > (kind == 'J' ? 2_000_000 : FinancialStateReader.MAX_BYTES))
      throw new IOException("frame length invalid");
    String checksum = input.readUTF();
    byte[] bytes = input.readNBytes(length);
    if (bytes.length != length) throw new EOFException("incomplete frame");
    String body = new String(bytes, StandardCharsets.UTF_8);
    if (!ReplayHash.of(body).equals(checksum)) throw new IOException("frame checksum mismatch");
    return body;
  }

  private Path path(UUID id) {
    return directory.resolve(id + ".titan");
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
