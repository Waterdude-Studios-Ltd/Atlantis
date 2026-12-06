package de.waterdu.atlantis.test;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Records the log events of the Atlantis logger while it is open. Close it after the test.
 */
public final class LogCapture implements AutoCloseable {

    private final List<LogEvent> events = new CopyOnWriteArrayList<>();
    private final Logger logger;
    private final AbstractAppender appender;

    /**
     * Starts to record the events of the Atlantis logger.
     */
    private LogCapture() {
        this.logger = (Logger) LogManager.getLogger("Atlantis");
        this.appender = new AbstractAppender("LogCapture-" + UUID.randomUUID(), null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                LogCapture.this.events.add(event.toImmutable());
            }
        };

        this.appender.start();
        this.logger.addAppender(this.appender);
    }

    /**
     * Starts to record the events of the Atlantis logger.
     *
     * @return the capture
     */
    public static LogCapture atlantis() {
        return new LogCapture();
    }

    /**
     * Gets the recorded events at the given level.
     *
     * @param level the level
     * @return the events, in the order that they were logged
     */
    public List<LogEvent> events(Level level) {
        return this.events.stream().filter(event -> event.getLevel() == level).toList();
    }

    /**
     * Stops recording.
     */
    @Override
    public void close() {
        this.logger.removeAppender(this.appender);
        this.appender.stop();
    }
}
