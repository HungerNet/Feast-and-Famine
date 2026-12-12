package com.feastandfamine.common.persistence;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
 * A JSON file written atomically with a backup: the new content goes to {@code <name>.tmp} and
 * is flushed to disk, the current file is copied to {@code <name>.bak}, and the temp file is
 * moved over the file. A reader sees the old or the new content, never a mix. If the file cannot
 * be read the backup is used; an unreadable file is kept aside as {@code <name>.corrupt-<ms>} so
 * the next save cannot destroy it.
 */
public final class AtomicJsonFile {

    /** Turns the stored JSON into a value; throws when the content is not acceptable. */
    @FunctionalInterface
    public interface Reader<T> {
        T read(JsonObject json) throws IOException;
    }

    public record LoadResult<T>(T value, Source source, String problem) {
        public enum Source { PRIMARY, BACKUP, NONE }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create();

    private final Path dir;
    private final Path file;
    private final Path backup;
    private final Path temp;

    public AtomicJsonFile(Path dir, String name) {
        this.dir = dir;
        this.file = dir.resolve(name);
        this.backup = dir.resolve(name + ".bak");
        this.temp = dir.resolve(name + ".tmp");
    }

    public Path file() { return file; }

    public <T> LoadResult<T> load(Reader<T> reader) {
        String problem = null;
        if (Files.exists(file)) {
            try {
                return new LoadResult<>(read(file, reader), LoadResult.Source.PRIMARY, null);
            } catch (IOException | RuntimeException e) {
                problem = file.getFileName() + " is unreadable (" + e.getMessage() + ")";
            }
        }
        if (Files.exists(backup)) {
            try {
                T fromBackup = read(backup, reader);
                return new LoadResult<>(fromBackup, LoadResult.Source.BACKUP, moveAside(problem));
            } catch (IOException | RuntimeException e) {
                problem = (problem == null ? "" : problem + "; ") + backup.getFileName() + " is unreadable (" + e.getMessage() + ")";
            }
        }
        return new LoadResult<>(null, LoadResult.Source.NONE, moveAside(problem));
    }

    /** Renames the unreadable primary file so a later save cannot copy it over a good backup. */
    private String moveAside(String problem) {
        if (problem == null || !Files.exists(file)) return problem;
        try {
            Path aside = dir.resolve(file.getFileName() + ".corrupt-" + Instant.now().toEpochMilli());
            Files.move(file, aside);
            return problem + "; kept as " + aside.getFileName();
        } catch (IOException e) {
            return problem + "; could not move it aside: " + e.getMessage();
        }
    }

    /** Moves the file aside under {@code suffix} (e.g. a file from an older format), keeping it for inspection. */
    public Path keepAside(String suffix) throws IOException {
        Path aside = dir.resolve(file.getFileName() + "." + suffix);
        Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
        Files.deleteIfExists(backup);
        return aside;
    }

    public synchronized void save(JsonObject json) throws IOException {
        Files.createDirectories(dir);
        byte[] bytes = (GSON.toJson(json) + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        if (Files.exists(file)) Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static <T> T read(Path path, Reader<T> reader) throws IOException {
        JsonElement parsed = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
        if (!parsed.isJsonObject()) throw new IOException("not a JSON object");
        return reader.read(parsed.getAsJsonObject());
    }

    /** The {@code format} number of a stored file, or -1 when it has none or cannot be read. */
    public long formatOf() {
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) return -1;
            JsonElement f = parsed.getAsJsonObject().get("format");
            return f != null && f.isJsonPrimitive() && f.getAsJsonPrimitive().isNumber() ? f.getAsLong() : -1;
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }
}
