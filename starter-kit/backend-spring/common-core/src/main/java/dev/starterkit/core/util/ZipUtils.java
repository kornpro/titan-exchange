package dev.starterkit.core.util;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Purpose: Extract regular ZIP files with path and resource limits.
 * Dependencies: JDK ZIP and NIO. Supply a trusted destination parent and a fresh directory name.
 * Example: ZipUtils.extract(archive, newDirectory, 100, 10_000_000).
 */
public final class ZipUtils {
    private ZipUtils() {}

    public static void extract(Path archive, Path destination, int maxEntries, long maxBytes) throws IOException {
        if (maxEntries < 1 || maxBytes < 0) {
            throw new IllegalArgumentException("Invalid ZIP limits");
        }
        Path target = destination.toAbsolutePath().normalize();
        Path staging = Files.createTempDirectory(target.getParent(), ".unzip-");
        try {
            unpack(archive, staging, maxEntries, maxBytes);
            Files.move(staging, target);
        } catch (IOException | RuntimeException exception) {
            try (var paths = Files.walk(staging)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            } catch (IOException | RuntimeException cleanupFailure) {
                exception.addSuppressed(cleanupFailure);
            }
            throw exception;
        }
    }

    private static void unpack(Path archive, Path staging, int maxEntries, long remainingBytes) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var entries = zip.entries();
            byte[] buffer = new byte[8192];
            int count = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++count > maxEntries) {
                    throw new IOException("ZIP entry limit exceeded");
                }
                Path output = destinationFor(staging, entry);
                if (entry.isDirectory()) {
                    Files.createDirectories(output);
                    continue;
                }
                Files.createDirectories(output.getParent());
                try (var input = zip.getInputStream(entry);
                     OutputStream file = Files.newOutputStream(output, java.nio.file.StandardOpenOption.CREATE_NEW,
                             java.nio.file.StandardOpenOption.WRITE)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (read > remainingBytes) {
                            throw new IOException("ZIP byte limit exceeded");
                        }
                        file.write(buffer, 0, read);
                        remainingBytes -= read;
                    }
                }
            }
        }
    }

    private static Path destinationFor(Path staging, ZipEntry entry) throws IOException {
        String name = entry.getName();
        Path output = staging.resolve(name).normalize();
        if (name.contains("\\") || name.contains(":") || output.equals(staging) || !output.startsWith(staging)) {
            throw new IOException("Invalid ZIP entry path");
        }
        return output;
    }
}
