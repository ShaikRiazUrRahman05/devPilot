package devPilot.backend.services.indexing;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a natural-language question into a safe Postgres {@code to_tsquery} string.
 *
 * Only letters, digits and underscores survive, so user input can never inject tsquery operators.
 * Identifiers are also split on camelCase and snake_case ("getRepoTree" -> getrepotree | get | repo | tree)
 * so they match both code and comments. Terms are OR-ed; ranking rewards chunks matching more of them.
 */
public final class KeywordQueryBuilder {

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_]+");
    private static final Pattern CAMEL = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|_");
    private static final int MAX_TERMS = 24;
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "does", "for", "from", "how",
            "i", "in", "is", "it", "of", "on", "or", "the", "this", "to", "what", "when", "where", "which",
            "who", "why", "with", "you", "my", "we", "there", "any", "used", "use", "code", "file", "files");

    private KeywordQueryBuilder() {
    }

    public static String build(String question) {
        if (question == null) {
            return "";
        }
        Set<String> terms = new LinkedHashSet<>();
        Matcher m = TOKEN.matcher(question);
        while (m.find() && terms.size() < MAX_TERMS) {
            String token = m.group();
            add(terms, token);
            for (String part : CAMEL.split(token)) {
                add(terms, part);
            }
        }
        return String.join(" | ", terms);
    }

    private static void add(Set<String> terms, String raw) {
        String t = raw.toLowerCase(Locale.ROOT).replace("_", "");
        if (t.length() >= 2 && !STOP_WORDS.contains(t) && terms.size() < MAX_TERMS) {
            terms.add(t);
        }
    }
}
