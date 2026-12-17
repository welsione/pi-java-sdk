package welsione.pi.sdk.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parsed skill invocation block ({@code <skill ...>}); pi's {@code parseSkillBlock}. */
public record SkillBlock(String name, String location, String content, String userMessage) {
    private static final Pattern SKILL_BLOCK = Pattern.compile(
            "^<skill name=\"([^\"]+)\" location=\"([^\"]+)\">\\n([\\s\\S]*?)\\n</skill>(?:\\n\\n([\\s\\S]+))?$");

    /** Alias matching pi's exported {@code parseSkillBlock}. */
    public static SkillBlock parseSkillBlock(String text) {
        return parse(text);
    }

    /** Parse a leading skill block from prompt text; returns null if text is not a skill block. */
    public static SkillBlock parse(String text) {
        if (text == null) return null;
        Matcher matcher = SKILL_BLOCK.matcher(text);
        if (!matcher.matches()) return null;
        String user = matcher.group(4);
        return new SkillBlock(matcher.group(1), matcher.group(2), matcher.group(3),
                user == null || user.trim().isEmpty() ? null : user.trim());
    }
}
