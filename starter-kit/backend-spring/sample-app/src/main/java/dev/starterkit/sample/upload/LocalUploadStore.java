package dev.starterkit.sample.upload;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LocalUploadStore {
    private final Path directory;

    public LocalUploadStore(@Value("${starter.uploads.directory}") Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    public <T> SavedUpload<T> store(ContentWriter<T> writer) throws IOException {
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".upload-", ".part");
        UUID id = UUID.randomUUID();
        try {
            T metadata;
            try (OutputStream output = Files.newOutputStream(temporary)) {
                metadata = writer.write(output);
            }
            long bytes = Files.size(temporary);
            Files.move(temporary, directory.resolve(id.toString()));
            return new SavedUpload<>(id, bytes, metadata);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @FunctionalInterface
    public interface ContentWriter<T> {
        T write(OutputStream output) throws IOException;
    }

    public record SavedUpload<T>(UUID id, long bytes, T metadata) {}
}
