package de.waterdu.atlantis.util.java;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Adds lines to a CSV file, for example a log of results. {@link #append(Object...)} makes the line on the calling
 * thread and writes it on {@link Atlantis#THREAD_POOL}, so the server thread does not wait for the disk. Lines are
 * written in the order that they were added. If the file is new or empty, the header is written first.
 *
 * <pre>{@code
 * static final CsvLog BATTLES = CsvLog.of(Path.of("logs", "aquagyms.csv"), "time", "leader", "challenger", "result");
 *
 * BATTLES.append(Instant.now(), leaderName, challengerName, result);
 * }</pre>
 */
public final class CsvLog {

    private final Path file;
    private final List<String> header;
    private final Queue<String> lines = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean scheduled = new AtomicBoolean(false);

    /**
     * Creates a log. Use {@link #of(Path, String...)}.
     *
     * @param file the CSV file
     * @param header the names of the columns, or none for no header
     */
    private CsvLog(Path file, List<String> header) {
        this.file = file;
        this.header = header;
    }

    /**
     * Creates a log for the file. The file and its parent directories are created at the first write.
     *
     * @param file the CSV file
     * @param header the names of the columns, written as the first line of a new file. Give none for no header.
     * @return the log
     */
    public static CsvLog of(Path file, String... header) {
        return new CsvLog(file, List.of(header));
    }

    /**
     * Escapes a value for CSV: a value that holds a comma, a quote or a line break is put in quotes, and each quote in
     * it is doubled.
     *
     * @param value the value
     * @return the escaped value
     */
    public static String escape(String value) {
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    /**
     * Makes a CSV line from the values. Each value is converted with {@link String#valueOf(Object)} and escaped.
     *
     * @param values the values
     * @return the line, without a line break
     */
    public static String line(Object... values) {
        var escaped = new ArrayList<String>(values.length);
        for (var value : values) {
            escaped.add(CsvLog.escape(String.valueOf(value)));
        }
        return String.join(",", escaped);
    }

    /**
     * Adds a line with the values. The line is made now and written later on {@link Atlantis#THREAD_POOL}.
     *
     * @param values the values, converted with {@link String#valueOf(Object)}
     */
    public void append(Object... values) {
        this.lines.add(CsvLog.line(values));
        if (!this.scheduled.getAndSet(true)) {
            Atlantis.THREAD_POOL.submit(this::drain);
        }
    }

    /**
     * Writes the lines that wait, on {@link Atlantis#THREAD_POOL}.
     *
     * @return a future that completes when the lines that waited before the call are written, with {@code false} if
     *     the write failed
     */
    public CompletableFuture<Boolean> flush() {
        var result = new CompletableFuture<Boolean>();
        Atlantis.THREAD_POOL.submit(() -> result.complete(this.drain()));
        return result;
    }

    /**
     * @return the CSV file
     */
    public Path file() {
        return this.file;
    }

    /**
     * Writes each line that waits, in order. Only one thread writes at a time.
     *
     * @return {@code false} if the write failed. The lines of a failed write are lost, and the error is logged.
     */
    private synchronized boolean drain() {
        this.scheduled.set(false);
        var batch = new ArrayList<String>();
        for (var line = this.lines.poll(); line != null; line = this.lines.poll()) {
            batch.add(line);
        }

        if (batch.isEmpty()) {
            return true;
        }

        try {
            var parent = this.file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            if (!this.header.isEmpty() && (!Files.exists(this.file) || Files.size(this.file) == 0)) {
                batch.addFirst(CsvLog.line(this.header.toArray()));
            }

            Files.write(this.file, batch, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            return true;
        } catch (IOException e) {
            AtlantisLogger.error("Failed to write " + batch.size() + " lines to the CSV file " + this.file, e);
            return false;
        }
    }
}
