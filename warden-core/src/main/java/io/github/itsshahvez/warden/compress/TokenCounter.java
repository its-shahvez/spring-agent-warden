package io.github.itsshahvez.warden.compress;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;

/**
 * cl100k_base token counts (JTokkit). Used for the fix-pack budget and the "Raw -> Fix-pack" header.
 *
 * <p>Ported from {@code com.tokenopt.core.TokenEstimator} in agent-token-optimizer
 * (sibling project by the same author), without the Spring {@code @Service} wiring.
 */
public final class TokenCounter {

    private static final Encoding ENCODING =
            Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    private TokenCounter() {
    }

    public static int count(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return ENCODING.countTokens(text);
    }
}
