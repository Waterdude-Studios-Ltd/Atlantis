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
 * Records the log events of a logger while it is open. Close it after the test.
 */
public final class LogCapture implements AutoCloseable {

    private final List<LogEvent> events = new CopyOnWriteArrayList<>();
    private final Logger logger;
    private final AbstractAppender appender;

    /**
     * Starts to record the events of a logger.
     *
     * @param name the name of the logger
     */
    private LogCapture(String name) {
        this.logger = (Logger) LogManager.getLogger(name);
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
        return new LogCapture("Atlantis");
    }

    /**
     * Starts to record the events of the logger of a class, such as a logger from {@code LogUtils.getLogger()}.
     *
     * @param type the class whose name is the name of the logger
     * @return the capture
     */
    public static LogCapture of(Class<?> type) {
        return new LogCapture(type.getName());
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
