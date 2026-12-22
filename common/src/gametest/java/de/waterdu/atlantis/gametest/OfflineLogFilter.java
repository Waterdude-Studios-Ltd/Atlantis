package de.waterdu.atlantis.gametest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.filter.AbstractFilter;

/**
 * Keeps the warnings about skin lookups without a connection out of the log of a GameTest run. The runs are offline, and
 * each test player starts a lookup at its login, so about 2000 of these lines would hide the other warnings. A lookup that
 * fails for another reason still shows, and {@link GameTestLog} still records each message.
 */
final class OfflineLogFilter extends AbstractFilter {

    private static final String NO_CONNECTION = "Skin query failed: java.net.ConnectException";
    private static boolean installed;

    /**
     * Creates the filter. Use {@link #installOnce}.
     */
    private OfflineLogFilter() {}

    /**
     * Adds the filter to the root of the log configuration, which gets the messages of each logger. Calls after the first do
     * nothing.
     */
    static synchronized void installOnce() {
        if (installed) {
            return;
        }

        ((Logger) LogManager.getLogger("Atlantis")).getContext().getConfiguration().getRootLogger().addFilter(new OfflineLogFilter());
        installed = true;
    }

    /**
     * Refuses the warning about a lookup without a connection.
     *
     * @param event the event
     * @return {@link Result#DENY} for the warning, else {@link Result#NEUTRAL}
     */
    @Override
    public Result filter(LogEvent event) {
        return event.getMessage().getFormattedMessage().startsWith(NO_CONNECTION) ? Result.DENY : Result.NEUTRAL;
    }
}
