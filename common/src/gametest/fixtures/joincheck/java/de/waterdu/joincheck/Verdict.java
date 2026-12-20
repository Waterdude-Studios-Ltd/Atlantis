package de.waterdu.joincheck;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import de.waterdu.atlantis.trident.TridentLogger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * The verdict of one side of a join check, written to {@code <game folder>/joincheck/<side>.json} after each change:
 * <pre>{@code
 * {"cell": "...", "side": "server" | "client", "state": "running" | "pass" | "fail", "waiting": "<step>" | null,
 *  "steps": [{"name": "...", "pass": true | false, "millis": <long>, "detail": "..."}]}
 * }</pre>
 * Each write goes to a temporary file first, which then replaces the verdict file. The writes run on a thread of the
 * addon, in the order of the changes. The {@code millis} of a step is the time from the start of this side to the
 * result of the step. The first failed step makes the state {@code fail} at once, and the state then never changes.
 */
public final class Verdict {

    private static final Gson GSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
    private static final String FOLDER = "joincheck";

    private final Path file;
    private final String cell;
    private final Side side;
    private final List<String> expected;
    private final JoinCheckProperties properties;
    private final Executor writer;
    private final long started = System.nanoTime();
    private final List<Step> steps = new ArrayList<>();
    private final Object writeLock = new Object();
    private State state = State.RUNNING;
    private @Nullable String waiting;
    private long changes;
    private long written;

    /**
     * Creates the verdict of a side and writes it as {@code running}, waiting for the first expected step.
     *
     * @param gameFolder the game folder of the process
     * @param properties the properties of the check
     * @param side the side
     * @param expected the steps that must pass, in their usual order
     * @param writer the executor that writes the file
     */
    public Verdict(Path gameFolder, JoinCheckProperties properties, Side side, List<String> expected, Executor writer) {
        this.file = gameFolder.resolve(FOLDER).resolve(side.id() + ".json");
        this.cell = properties.cell();
        this.side = side;
        this.expected = List.copyOf(expected);
        this.properties = properties;
        this.writer = writer;
        this.waiting = this.expected.isEmpty() ? null : this.expected.getFirst();
        this.write();
    }

    /**
     * Records the result of a step and writes the verdict. A step that {@code atlantis.joincheck.break} names fails.
     * A failed step ends the check with {@code fail}. Otherwise the verdict waits for the first expected step that has
     * no result yet. After the end, the method does nothing.
     *
     * @param name the name of the step
     * @param pass {@code true} if the step passed
     * @param detail what the step found
     * @return {@code true} if the step passed and the check still runs
     */
    public synchronized boolean record(String name, boolean pass, String detail) {
        if (this.state != State.RUNNING) {
            return false;
        }

        var broken = pass && this.properties.breaks(name);
        var passed = pass && !broken;
        var text = broken ? "Broken on purpose by " + JoinCheckProperties.BREAK_PROPERTY + ". " + detail : detail;
        this.steps.add(new Step(name, passed, this.millis(), text));

        if (passed) {
            this.waiting = this.firstWithoutResult();
        } else {
            this.state = State.FAIL;
            this.waiting = null;
            TridentLogger.error("The join check step {} failed: {}", name, text);
        }

        this.write();
        return passed;
    }

    /**
     * Records that the step that the verdict waits for failed, such as when the peer left. It does nothing after the
     * end.
     *
     * @param detail why the step failed
     */
    public synchronized void failWaiting(String detail) {
        if (this.state != State.RUNNING) {
            return;
        }
        this.record(this.waiting == null ? Steps.CELL : this.waiting, false, detail);
    }

    /**
     * Sets the step that the verdict waits for, when it is not the first expected step without a result. It does
     * nothing after the end.
     *
     * @param step the name of the step
     */
    public synchronized void waitFor(String step) {
        if (this.state != State.RUNNING || step.equals(this.waiting)) {
            return;
        }

        this.waiting = step;
        this.write();
    }

    /**
     * Ends the check: {@code pass} if each expected step passed, {@code fail} otherwise. It does nothing after the end.
     */
    public synchronized void finish() {
        if (this.state != State.RUNNING) {
            return;
        }

        this.state = this.allPassed() ? State.PASS : State.FAIL;
        this.waiting = null;
        TridentLogger.info("The join check of cell {} ended on the {} side: {}", this.cell, this.side.id(), this.state.id());
        this.write();
    }

    /**
     * @return {@code true} until the check passed or failed
     */
    public synchronized boolean isRunning() {
        return this.state == State.RUNNING;
    }

    /**
     * Checks if a step has a result.
     *
     * @param name the name of the step
     * @return {@code true} if the step passed or failed
     */
    public synchronized boolean recorded(String name) {
        return this.steps.stream().anyMatch(step -> step.name().equals(name));
    }

    /**
     * Checks if a step passed.
     *
     * @param name the name of the step
     * @return {@code true} if the step has a result and it passed
     */
    public synchronized boolean passed(String name) {
        return this.steps.stream().anyMatch(step -> step.name().equals(name) && step.pass());
    }

    /**
     * @return {@code true} if each expected step passed
     */
    public synchronized boolean allPassed() {
        return this.expected.stream().allMatch(this::passed);
    }

    /**
     * Checks if each expected step, except one, passed.
     *
     * @param step the name of the step that does not count
     * @return {@code true} if each other expected step passed
     */
    public synchronized boolean allPassedExcept(String step) {
        return this.expected.stream().filter(name -> !name.equals(step)).allMatch(this::passed);
    }

    /**
     * @return the time from the start of this side, in milliseconds
     */
    public long millis() {
        return (System.nanoTime() - this.started) / 1_000_000L;
    }

    /**
     * @return the first expected step without a result, or {@code null} if each has one
     */
    private @Nullable String firstWithoutResult() {
        return this.expected.stream().filter(step -> !this.recorded(step)).findFirst().orElse(null);
    }

    /**
     * Takes the current state as JSON and gives it to the writer. If the writer takes no more tasks, such as after the
     * teardown, the file is written at once.
     */
    private void write() {
        var number = ++this.changes;
        var json = GSON.toJson(this.toJson());
        try {
            this.writer.execute(() -> this.writeFile(number, json));
        } catch (RejectedExecutionException e) {
            this.writeFile(number, json);
        }
    }

    /**
     * @return the current state in the format of the verdict file
     */
    private JsonObject toJson() {
        var root = new JsonObject();
        root.addProperty("cell", this.cell);
        root.addProperty("side", this.side.id());
        root.addProperty("state", this.state.id());
        root.add("waiting", this.waiting == null ? JsonNull.INSTANCE : new JsonPrimitive(this.waiting));

        var steps = new JsonArray();
        for (var step : this.steps) {
            var entry = new JsonObject();
            entry.addProperty("name", step.name());
            entry.addProperty("pass", step.pass());
            entry.addProperty("millis", step.millis());
            entry.addProperty("detail", step.detail());
            steps.add(entry);
        }

        root.add("steps", steps);
        return root;
    }

    /**
     * Writes a state to the file, unless a later state is written already: to a temporary file, then moved over the
     * verdict file.
     *
     * @param number the number of the change, which grows with each change
     * @param json the state as JSON
     */
    private void writeFile(long number, String json) {
        synchronized (this.writeLock) {
            if (number <= this.written) {
                return;
            }

            try {
                Files.createDirectories(this.file.getParent());
                var temporary = this.file.resolveSibling(this.file.getFileName() + ".tmp");
                Files.writeString(temporary, json, StandardCharsets.UTF_8);
                Verdict.move(temporary, this.file);
                this.written = number;
            } catch (IOException e) {
                TridentLogger.error("Cannot write the join check verdict " + this.file, e);
            }
        }
    }

    /**
     * Moves a file over another as one step, or as a plain replace where the file system cannot.
     *
     * @param source the file to move
     * @param target the file to replace
     * @throws IOException if the move fails
     */
    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * The sides of a join check.
     */
    public enum Side {

        /**
         * The server, a dedicated server or the integrated server of single player.
         */
        SERVER,

        /**
         * The client.
         */
        CLIENT;

        /**
         * @return the name of the side in the verdict file and in its file name
         */
        public String id() {
            return this.name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * The states of a verdict.
     */
    private enum State {

        /**
         * The check has steps left.
         */
        RUNNING,

        /**
         * Each expected step passed.
         */
        PASS,

        /**
         * A step failed.
         */
        FAIL;

        /**
         * @return the name of the state in the verdict file
         */
        String id() {
            return this.name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * The result of one step.
     *
     * @param name the name of the step
     * @param pass {@code true} if the step passed
     * @param millis the time from the start of the side to the result, in milliseconds
     * @param detail what the step found
     */
    private record Step(String name, boolean pass, long millis, String detail) {
    }
}
