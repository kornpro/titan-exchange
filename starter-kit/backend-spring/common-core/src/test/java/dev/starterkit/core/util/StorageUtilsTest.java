package dev.starterkit.core.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StorageUtilsTest {
    @TempDir Path directory;

    @Test
    void fileWritesAndReadsUtf8WithBoundedInput() throws IOException {
        Path file = directory.resolve("value.txt");
        FileUtils.writeUtf8Atomically(file, "한");
        assertEquals("한", FileUtils.readUtf8(file, 3));
        assertThrows(IOException.class, () -> FileUtils.readUtf8(file, 2));
        FileUtils.writeUtf8Atomically(file, "next");
        assertEquals("next", FileUtils.readUtf8(file, 4));
    }

    @Test
    void zipPublishesACompleteNewDirectory() throws IOException {
        Path zip = archive("folder/file.txt", "text");
        Path output = directory.resolve("output");
        ZipUtils.extract(zip, output, 1, 4);
        assertEquals("text", Files.readString(output.resolve("folder/file.txt")));
        assertThrows(IOException.class, () -> ZipUtils.extract(zip, output, 1, 4));
        assertEquals("text", Files.readString(output.resolve("folder/file.txt")));
    }

    @Test
    void unsuccessfulExtractionLeavesNoPublishedFiles() throws IOException {
        Path zip = archive("file.txt", "text");
        Path output = directory.resolve("output");
        assertThrows(IOException.class, () -> ZipUtils.extract(zip, output, 1, 3));
        assertFalse(Files.exists(output));
        try (var files = Files.list(directory)) {
            assertEquals(1, files.count());
        }
    }

    private Path archive(String path, String content) throws IOException {
        Path archive = directory.resolve("sample.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry(path));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return archive;
    }
}
