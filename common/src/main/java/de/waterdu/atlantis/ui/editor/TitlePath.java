package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Makes the title of an editor page as a path, such as {@code Gyms > Fire > Battle}: the titles of its editor parent
 * pages, then its own title. A path that is too wide for the title of a chest loses parents from its start, and
 * {@code …} shows that parents are missing.
 */
final class TitlePath {

    /**
     * The widest title, in pixels of the default font, that stays inside a chest menu.
     */
    static final int MAX_WIDTH = 160;

    private static final String SEPARATOR = " > ";
    private static final String MORE = "…";

    private TitlePath() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes the title of a page. A page without an editor page as its parent keeps its title.
     *
     * @param page the page
     * @return the title as a path, or the title of the page
     */
    static Object of(EditorPage page) {
        var parents = new ArrayList<String>();
        for (Page parent = page.parent(); parent instanceof EditorPage editor; parent = editor.parent()) {
            parents.addFirst(TextUtils.plain(editor.title()));
        }

        if (parents.isEmpty()) {
            return page.title();
        }

        var own = TextUtils.asString(page.title());
        var shown = TitlePath.shorten(parents, TextUtils.plain(page.title()));
        return shown.isEmpty() ? own : Tags.DARK_GRAY + TextUtils.escape(shown + SEPARATOR) + Tags.close(Tags.DARK_GRAY) + own;
    }

    /**
     * Gets the part of the path before the own title that fits.
     *
     * @param parents the plain titles of the parents, from the first page
     * @param own the plain title of the page
     * @return the parents joined with {@code " > "}, with {@code …} in place of the parents that do not fit, or an
     *     empty string if no parent fits
     */
    static String shorten(List<String> parents, String own) {
        var ownWidth = TitlePath.width(SEPARATOR + own);
        for (var first = 0; first < parents.size(); first++) {
            var shown = (first == 0 ? "" : MORE + SEPARATOR) + String.join(SEPARATOR, parents.subList(first, parents.size()));
            if (TitlePath.width(shown) + ownWidth <= MAX_WIDTH) {
                return shown;
            }
        }

        return TitlePath.width(MORE) + ownWidth <= MAX_WIDTH ? MORE : "";
    }

    /**
     * Estimates the width of text in the default font of Minecraft, without bold.
     *
     * @param text the plain text
     * @return the width in pixels, with the space after each character
     */
    static int width(String text) {
        var width = 0;
        for (var i = 0; i < text.length(); i++) {
            width += TitlePath.width(text.charAt(i));
        }

        return width;
    }

    /**
     * Estimates the width of a character in the default font of Minecraft.
     *
     * @param character the character
     * @return the width in pixels, with the space after it
     */
    private static int width(char character) {
        return switch (character) {
            case 'i', '!', ',', '.', ':', ';', '|', '\'' -> 2;
            case 'l', '`' -> 3;
            case 'I', 't', '[', ']', ' ', '"', '*' -> 4;
            case 'f', 'k', '<', '>', '(', ')', '{', '}' -> 5;
            case '@', '~' -> 7;
            case '…' -> 8;
            default -> 6;
        };
    }
}
