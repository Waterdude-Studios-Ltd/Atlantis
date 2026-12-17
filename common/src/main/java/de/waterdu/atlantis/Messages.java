package de.waterdu.atlantis;

import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.datatypes.Configuration;

/**
 * The texts that Atlantis shows to players, in {@code config/atlantis/lang.json}. An owner changes or translates them
 * there. The texts of the commands of Atlantis for admins, and the editor pages, stay in the code.
 * <p>
 * Atlantis reads a text when it sends it, so a read of the file, such as {@code /atlantis reload}, applies at once.
 * Until the file is read, for example while the server starts or in a unit test, each text is its default. Get the
 * texts with {@link Atlantis#messages()}. The placeholders are the constants of {@link Placeholders}.
 */
@FileBackedObject(mod = Atlantis.ID, path = "lang.json", i18n = true)
public final class Messages implements Configuration {

    public String prefix = "<black>[<gradient:#3079ff:#1abedc>Atlantis</gradient>]<gray> ";
    public String error = "<red>An error occurred in Atlantis!";

    public String poweredBy = "<#73dcff>Powered by Atlantis. <bold>Click for more information!";
    public String poweredByWithMods = "<#73dcff>By Water, powered by Atlantis: %mods%. <bold>Click for more information!";
    public String poweredByHover = "<#73dcff>Click to visit Atlantis Development!";
    public String waterJoined = "<#73dcff>Water has joined!";
    public String waterJoinedWithMods = "<#73dcff>Water, the developer of %mods%, has joined!";
    public String modName = "<gradient:#55ffff:#00aaaa>%mod%</gradient>";
    public String listSeparator = ", ";
    public String listLastSeparator = " and ";

    public String notAPlayer = "<red>Only players can use this command!";
    public String commandFailed = "<red>The command failed. See the log!";
    public String playerDataUnreadable = "<red>The data of %player% cannot be read. See the log!";
    public String helpHeader = "<gray>Commands of <white>%command%<gray>:";
    public String helpLine = "<white>%command% %usage%";
    public String helpLineWithDescription = "<white>%command% %usage% <gray>- %description%";
    public String aboutVersion = "<white>%mod% <gray>version <white>%version%<gray>.";
    public String aboutAuthors = "<gray>By <white>%authors%<gray>.";
    public String unknownVersion = "unknown";

    public String promptAsk = "<gray>Type your answer in chat, or <white>%cancel_word%<gray>:";
    public String promptCancelled = "<gray>Cancelled.";
    public String promptTimedOut = "<red>The time to answer ran out!";
    public String promptEmpty = "<red>The answer cannot be empty!";
    public String promptReloaded = "<gray>The configs were read again, so the prompt ended.";
    public String promptNotWaiting = "<red>No prompt waits for your answer!";
    public String promptPartAdded = "<gray>Added the part. Type the next part, or the last part in chat.";

    public String clickTwiceToConfirm = "<dark_gray>Click twice to confirm";
    public String clickAgainToConfirm = "<red>Click again to confirm";
    public String shiftClickToConfirm = "<dark_gray>Shift click to confirm";
    public String previousPage = "<blue>Previous Page";
    public String nextPage = "<blue>Next Page";
    public String goBack = "<blue>Go Back";
    public String noPermissionToChange = "<red>You do not have permission to change this!";

    public String waitToEnterLevel = "<red>Please wait a moment before you enter this level!";
    public String levelRemoved = "The level you were in was removed. Join again to continue at the spawn.";
}
