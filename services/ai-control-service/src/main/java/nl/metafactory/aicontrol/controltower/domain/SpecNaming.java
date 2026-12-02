package nl.metafactory.aicontrol.controltower.domain;

import java.text.Normalizer;
import java.util.Locale;

/** Folder slugs for generated specs: lowercase ASCII, digits and dashes, at most 65 characters. */
public final class SpecNaming {

    static final int MAX_SLUG = 65;

    private SpecNaming() {
    }

    public static String slug(String title) {
        String normalized = Normalizer.normalize(title, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        String clean = normalized.replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (clean.isEmpty()) {
            return "feature";
        }
        return clean.substring(0, Math.min(clean.length(), MAX_SLUG)).replaceAll("-$", "");
    }
}
