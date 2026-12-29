package com.feastandfamine.common.link;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.util.regex.Pattern;

/** The file {@code link-token}: this server's secret, readable by the server's user only where the file system supports it. */
public final class LinkToken {

    public static final String FILE = "link-token";
    /** Catches a copied line with something missing, and the token of another mod. */
    private static final Pattern TOKEN = Pattern.compile("hnff_[A-Za-z0-9_-]{20,200}");

    private final Path file;

    public LinkToken(Path configDir) {
        this.file = configDir.resolve(FILE);
    }

    public static boolean isToken(String value) {
        return value != null && TOKEN.matcher(value).matches();
    }

    /** The saved token, or null when the server is not linked. */
    public String read() throws IOException {
        if (Files.notExists(file)) return null;
        String value = Files.readString(file).trim();
        if (!isToken(value)) throw new IOException(FILE + " does not contain a token; run: faf link setup <token>");
        return value;
    }

    public void save(String token) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), FILE, ".tmp");
        try {
            try {
                Files.setPosixFilePermissions(temporary, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch (UnsupportedOperationException ignored) {
                // Windows: the file inherits the folder's access rules.
            }
            Files.writeString(temporary, token + "\n");
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** False when there was none. */
    public boolean delete() throws IOException {
        return Files.deleteIfExists(file);
    }
}
