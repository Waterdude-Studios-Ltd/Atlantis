package de.waterdu.atlantis.util.java;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link CsvLog}.
 */
class CsvLogTest {

    /**
     * Checks that values with commas, quotes and line breaks are quoted, and that other values stay as they are.
     */
    @Test
    void valuesAreEscaped() {
        assertThat(CsvLog.escape("plain")).isEqualTo("plain");
        assertThat(CsvLog.escape("a,b")).isEqualTo("\"a,b\"");
        assertThat(CsvLog.escape("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(CsvLog.escape("two\nlines")).isEqualTo("\"two\nlines\"");
        assertThat(CsvLog.line("a", 1, null, "b,c")).isEqualTo("a,1,null,\"b,c\"");
    }

    /**
     * Checks that the lines are written in order after the header, and that the header is written only once.
     *
     * @param dir a temporary directory
     * @throws Exception if the file cannot be read or the write takes too long
     */
    @Test
    void linesAreWrittenInOrderAfterOneHeader(@TempDir Path dir) throws Exception {
        var file = dir.resolve("logs").resolve("battles.csv");
        var log = CsvLog.of(file, "leader", "result");
        for (var i = 0; i < 50; i++) {
            log.append("leader " + i, i % 2 == 0 ? "win" : "loss");
        }

        assertThat(log.flush().get(60, TimeUnit.SECONDS)).isTrue();
        CsvLog.of(file, "leader", "result").append("last", "draw");
        assertThat(CsvLogTest.lines(file, 52)).startsWith("leader,result", "leader 0,win", "leader 1,loss").endsWith("last,draw");
    }

    /**
     * Waits until the file has the number of lines, and reads them.
     *
     * @param file the file
     * @param count the number of lines
     * @return the lines
     * @throws IOException if the file cannot be read
     * @throws InterruptedException if the wait is interrupted
     */
    private static List<String> lines(Path file, int count) throws IOException, InterruptedException {
        for (var i = 0; i < 1200 && (!Files.exists(file) || Files.readAllLines(file).size() < count); i++) {
            Thread.sleep(50);
        }
        return Files.readAllLines(file);
    }
}
