package de.waterdu.atlantis.network.internal.decode;

import org.jspecify.annotations.Nullable;

/**
 * What a decode with a time limit reads, which gives the most lookups of profiles in it, and the texts for the log.
 */
enum DecodeKind {

    /**
     * A message to an addon. It decodes on the server thread, and Atlantis drops one that is above a limit.
     */
    MESSAGE("message", 30),

    /**
     * A packet of vanilla with item stacks that decodes on the server thread, because a NeoForge client sent it in parts. It
     * has the limits of a message.
     */
    PACKET_IN_PARTS("packet", 30),

    /**
     * A packet of vanilla with item stacks that decodes on a network thread. One that is above a limit disconnects the
     * player, so its longest time is much higher, and the limits of the long calls follow that time.
     */
    ITEM_PACKET("packet", 50);

    private static final String ITEM_PACKET_SETTING = "network_item_packet_millis_per_second";

    private final String noun;

    private final int maxLookups;

    /**
     * Creates a kind.
     *
     * @param noun the name of what the decode reads, for texts
     * @param maxLookups the most player heads without a complete profile in one decode, which is more than a full box
     */
    DecodeKind(String noun, int maxLookups) {
        this.noun = noun;
        this.maxLookups = maxLookups;
    }

    /**
     * @return the most player heads without a complete profile in one decode
     */
    int maxLookups() {
        return this.maxLookups;
    }

    /**
     * Makes the exception for a decode that takes longer than its longest time.
     *
     * @return the exception
     */
    OverworkException tooLong() {
        return this.overwork("The %s takes too long to decode.", true, this == ITEM_PACKET ? ITEM_PACKET_SETTING : "network_decode_message_millis", "");
    }

    /**
     * Makes the exception for a decode with a call that could take too long.
     *
     * @param problem the problem, with {@code %s} for the name of what the decode reads
     * @param sendLess {@code true} if less content helps the author of an addon
     * @param help what else helps the author of an addon, with a space before it, or an empty text
     * @return the exception
     */
    OverworkException longCall(String problem, boolean sendLess, String help) {
        return this.overwork(problem, sendLess, this == ITEM_PACKET ? ITEM_PACKET_SETTING : null, help);
    }

    /**
     * Makes the exception for a decode with too many effects that the time does not show.
     *
     * @return the exception
     */
    OverworkException tooManyEffects() {
        return this.overwork("The %s has too many invalid selectors or player heads without a complete profile.", false, null,
            " The addon must send valid selectors and complete profiles.");
    }

    /**
     * Makes the exception for a decode that does not start, because the player has too little time left.
     *
     * @param seconds the time until the next decode can start
     * @return the exception
     */
    OverworkException noTimeLeft(long seconds) {
        var settings = this == ITEM_PACKET ? ITEM_PACKET_SETTING : "network_decode_millis_per_second or network_decode_burst_millis";
        return new OverworkException("The " + this.noun + "s of this client took too long to decode. The server takes the next one in " + seconds
            + (seconds == 1 ? " second." : " seconds."), this.advice(settings, ""), true);
    }

    /**
     * Makes the exception for a decode that is above a limit.
     *
     * @param problem the problem, with {@code %s} for the name of what the decode reads
     * @param sendLess {@code true} if less content helps the author of an addon
     * @param setting the setting that raises the limit, or {@code null} if there is none
     * @param help what else helps the author of an addon if there is no setting
     * @return the exception
     */
    private OverworkException overwork(String problem, boolean sendLess, @Nullable String setting, String help) {
        var text = problem.formatted(this.noun);
        return new OverworkException(this == MESSAGE && sendLess ? text + " Send less in one message." : text, this.advice(setting, help), false);
    }

    /**
     * Gives what helps the owner of the server or the author of the addon.
     *
     * @param setting the setting that raises the limit, or {@code null} if there is none
     * @param help what else helps the author of an addon if there is no setting
     * @return the advice
     */
    private String advice(@Nullable String setting, String help) {
        if (setting == null) {
            return switch (this) {
                case MESSAGE -> "No setting changes this limit." + help;
                case PACKET_IN_PARTS -> "No setting changes this limit.";
                case ITEM_PACKET -> "A higher " + ITEM_PACKET_SETTING + " in atlantis.aon does not change this limit, but 0 turns it off.";
            };
        }
        return switch (this) {
            case MESSAGE -> "If the addon needs more, raise " + setting + " in atlantis.aon.";
            case PACKET_IN_PARTS -> "If this happens to honest players, raise " + setting + " in atlantis.aon.";
            case ITEM_PACKET -> "If this happens to honest players, raise " + setting + " in atlantis.aon, or turn the limit off with 0.";
        };
    }
}
