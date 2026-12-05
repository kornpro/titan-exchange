package dev.starterkit.integration;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

import org.apache.sshd.sftp.client.SftpClient;
import org.springframework.integration.file.remote.session.SessionFactory;

/** Transfer files under application-selected remote paths. Each call closes its remote session. */
public class SftpFiles {
    private final SessionFactory<SftpClient.DirEntry> sessions;

    public SftpFiles(SessionFactory<SftpClient.DirEntry> sessions) {
        this.sessions = sessions;
    }

    public void download(String remotePath, OutputStream destination) throws IOException {
        try (var session = sessions.getSession()) {
            session.read(remotePath, destination);
        }
    }

    public void upload(InputStream source, String remotePath) throws IOException {
        String temporary = remotePath + ".upload-" + UUID.randomUUID();
        try (var session = sessions.getSession()) {
            try {
                session.write(source, temporary);
                session.rename(temporary, remotePath);
            } catch (IOException failure) {
                try {
                    session.remove(temporary);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }
}
