package de.waterdu.tridentfixture;

import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageKey;

/**
 * An empty page with a {@link PageKey}, so that the Trident GameTests can check that the page registry follows the
 * addon. It is the same in each variant.
 */
@PageKey("trident_fixture:page")
public final class TridentFixturePage implements Page {}
