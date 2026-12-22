package de.waterdu.atlantis.gametest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Records the messages of the Atlantis logger while it is open. Other tests log at the same time, so look for a text that
 * only the running test can cause.
 */
public final class GameTestLog implements AutoCloseable {

    private final List<String> messages = new CopyOnWriteArrayList<>();
    private final Logger logger = (Logger) LogManager.getLogger("Atlantis");
    private final AbstractAppender appender = new AbstractAppender("GameTestLog-" + UUID.randomUUID(), null, null, true, Property.EMPTY_ARRAY) {

        /**
         * Records the message of the event.
         *
         * @param event the event
         */
        @Override
        public void append(LogEvent event) {
            GameTestLog.this.messages.add(event.getMessage().getFormattedMessage());
        }
    };

    /**
     * Starts to record.
     */
    public GameTestLog() {
        this.appender.start();
        this.logger.addAppender(this.appender);
    }

    /**
     * Counts the recorded messages with a text.
     *
     * @param text the text
     * @return the number of messages that contain the text
     */
    public long count(String text) {
        return this.messages.stream().filter(message -> message.contains(text)).count();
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
