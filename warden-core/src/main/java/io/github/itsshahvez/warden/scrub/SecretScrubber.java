package io.github.itsshahvez.warden.scrub;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regex-based secret redaction, applied before anything is written to the evidence vault and again
 * to the final fix-pack. Errs on the side of redacting: a false positive costs a few characters of
 * context, a false negative leaks a credential into an agent transcript.
 *
 * <p>Covers: PEM private key blocks, {@code Bearer} tokens, credentials in URLs (JDBC and others,
 * {@code scheme://user:pass@host}), AWS access key ids ({@code AKIA}/{@code ASIA}), and
 * {@code password=}/{@code secret=}/{@code api_key=}-style assignments (key kept, value redacted).
 */
public final class SecretScrubber {

    public static final String REDACTED = "[REDACTED]";

    private record Rule(Pattern pattern, String replacement) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule(Pattern.compile("-----BEGIN ([A-Z0-9 ]*)PRIVATE KEY-----.*?-----END \\1PRIVATE KEY-----", Pattern.DOTALL),
                    "-----BEGIN $1PRIVATE KEY----- " + REDACTED + " -----END $1PRIVATE KEY-----"),
            new Rule(Pattern.compile("(?i)\\b(Bearer\\s+)[A-Za-z0-9._~+/=-]+"),
                    "$1" + REDACTED),
            new Rule(Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://[^\\s/:@\"'<>]+:)[^\\s@/\"'<>]+@"),
                    "$1" + REDACTED + "@"),
            new Rule(Pattern.compile("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"),
                    REDACTED),
            new Rule(Pattern.compile("(?i)\\b([a-z0-9_.-]*(?:password|passwd|pwd|secret|api[_-]?key|apikey"
                            + "|access[_-]?token|auth[_-]?token|client[_-]?secret)[a-z0-9_.-]*)"
                            + "(\\s*[=:]\\s*)(?!\\[REDACTED])(?:\"[^\"\\n]*\"|'[^'\\n]*'|[^\\s\"'&;,<>)\\]}]+)"),
                    null));

    private SecretScrubber() {
    }

    public static String scrub(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String s = text;
        for (Rule r : RULES) {
            Matcher m = r.pattern.matcher(s);
            s = r.replacement != null ? m.replaceAll(r.replacement) : m.replaceAll(SecretScrubber::assignment);
        }
        return s;
    }

    /** {@code key=value} → {@code key=[REDACTED]}; a quoted value keeps its quotes. */
    private static String assignment(java.util.regex.MatchResult m) {
        String whole = m.group();
        String value = whole.substring(m.group(1).length() + m.group(2).length());
        char q = value.charAt(0);
        String redacted = (q == '"' || q == '\'') ? q + REDACTED + q : REDACTED;
        return Matcher.quoteReplacement(m.group(1) + m.group(2) + redacted);
    }
}
