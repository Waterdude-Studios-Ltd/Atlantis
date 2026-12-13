package de.waterdu.atlantis.ui.editor;

/**
 * Holds the state of a button that needs two clicks: the first click arms it for a time, and a second click in that
 * time confirms it.
 */
final class Confirmation {

    /**
     * The time that an armed button waits for the second click, in milliseconds.
     */
    static final long WINDOW = 3000;

    private final long window;
    private long armedUntil;

    /**
     * Creates the state of a button that is not armed.
     *
     * @param window the time that the button stays armed, in milliseconds
     */
    Confirmation(long window) {
        this.window = window;
    }

    /**
     * Handles a click: arms the button, or confirms it if it is armed. A confirmation disarms the button.
     *
     * @param now the time of the click, in milliseconds
     * @return {@code true} if the click confirms
     */
    synchronized boolean press(long now) {
        if (now < this.armedUntil) {
            this.armedUntil = 0;
            return true;
        }

        this.armedUntil = now + this.window;
        return false;
    }

    /**
     * Checks if the button waits for the second click.
     *
     * @param now the current time, in milliseconds
     * @return {@code true} if the button is armed
     */
    synchronized boolean isArmed(long now) {
        return now < this.armedUntil;
    }

    /**
     * Disarms the button if its time ran out.
     *
     * @param now the current time, in milliseconds
     * @return {@code true} if the button was armed and its time ran out now
     */
    synchronized boolean expire(long now) {
        if (this.armedUntil == 0 || now < this.armedUntil) {
            return false;
        }

        this.armedUntil = 0;
        return true;
    }
}
