package io.ledgersplice;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

/** Translates stored operator-facing text at render time, including existing snapshots. */
@Component
class ConsoleMessages {
    private record TextPattern(Pattern pattern, String key, List<Integer> localizedGroups) {
        TextPattern(String regex, String key, Integer... localizedGroups) {
            this(Pattern.compile(regex), key, List.of(localizedGroups));
        }
    }

    private static final List<TextPattern> EVIDENCE = List.of(
            new TextPattern("Platform candidates: (\\d+); bank candidates: (\\d+)", "duplicates"),
            new TextPattern("Bank reference (.*)", "reference"),
            new TextPattern("Platform ([A-Z]+); bank ([A-Z]+|absent)", "states", 1, 2),
            new TextPattern("Due (\\S+); bank ([A-Z]+|absent)", "due", 2),
            new TextPattern("Bank rejected captured transaction", "rejected"),
            new TextPattern("([A-Z]{3}) / ([A-Z]{3})", "currencies"),
            new TextPattern("([A-Z]{3}) gross (-?\\d+) − bank net (-?\\d+) − fee (-?\\d+) = (-?\\d+) · (.*)", "amount"));

    private static final List<TextPattern> DIAGNOSTICS = List.of(
            new TextPattern("Waiting for (manifest\\.json|platform\\.csv|bank\\.csv)", "file"),
            new TextPattern("Waiting for complete (platform|bank) coverage", "coverage", 1),
            new TextPattern("(platform|bank) (checksum mismatch|CSV header mismatch|invalid row format or count|row count mismatch)", "feed", 1, 2),
            new TextPattern("Bank HTTP (\\d{3})", "http"));

    private final MessageSource messages;

    ConsoleMessages(MessageSource messages) {
        this.messages = messages;
    }

    public String state(String state, Locale locale) {
        return messages.getMessage("state." + state, null, state, locale);
    }

    public String evidence(String text, Locale locale) {
        return translate(text, locale, EVIDENCE, "evidence.");
    }

    public String diagnostic(String text, Locale locale) {
        return translate(text, locale, DIAGNOSTICS, "diagnostic.");
    }

    private String translate(String text, Locale locale, List<TextPattern> patterns, String prefix) {
        if (text == null || !"zh".equals(locale.getLanguage())) return text;
        for (var pattern : patterns) {
            var match = pattern.pattern().matcher(text);
            if (!match.matches()) continue;
            var args = new String[match.groupCount()];
            for (int i = 0; i < args.length; i++) args[i] = match.group(i + 1);
            for (int group : pattern.localizedGroups()) args[group - 1] = state(args[group - 1], locale);
            return messages.getMessage(prefix + pattern.key(), args, text, locale);
        }
        return messages.getMessage(prefix + text.replace(' ', '_'), null, text, locale);
    }
}
