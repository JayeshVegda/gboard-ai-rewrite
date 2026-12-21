package dev.arch.gboardairewrite;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure prompt formatting and response extraction compatible with Gboard's native
 * {@code composer_stylization_base} backend and {@code ConversationalRewritePrompterImpl}.
 */
public final class PromptBuilder {
    public static final int MAX_INPUT_CHARS = 5500;

    private static final String HEADER_COMMON_FOOTER =
            "<EXAMPLE>\n"
                    + "<CONTEXT>\n"
                    + "<CURRENT_DRAFT>\n"
                    + "Hey, can you shoot me the info ASAP? I wanna check it before noon.\n"
                    + "</CURRENT_DRAFT>\n"
                    + "</CONTEXT>\n"
                    + "<INSTRUCTION>Rephrase into natural British English.</INSTRUCTION>\n"
                    + "Your output:\n"
                    + "<INSTRUCTION_CLASS>MODIFICATION</INSTRUCTION_CLASS>\n"
                    + "<DRAFT>Hi there, could you please send over those details as soon as possible? I'd like to have a look before midday.</DRAFT>\n"
                    + "</EXAMPLE>\n"
                    + "\n"
                    + "<EXAMPLE>\n"
                    + "<CONTEXT>\n"
                    + "<CURRENT_DRAFT>\n"
                    + "Hi, I think the best way forward is to probably perform both of the repairs you mentioned the other day. Please let me know what you think.\n"
                    + "</CURRENT_DRAFT>\n"
                    + "</CONTEXT>\n"
                    + "<INSTRUCTION>Make it more concise.</INSTRUCTION>\n"
                    + "Your output:\n"
                    + "<INSTRUCTION_CLASS>MODIFICATION</INSTRUCTION_CLASS>\n"
                    + "<DRAFT>I'd like to go ahead with both repairs. What do you think?</DRAFT>\n"
                    + "</EXAMPLE>\n"
                    + "\n"
                    + "---\n"
                    + "## User's Current Request: Context Information\n";

    private static final String COMPACT_REPHRASE_HEADER =
            "# Mission\n"
                    + "You are Gboard Writing Tools. Thoroughly follow <INSTRUCTION> to rewrite and restyle <CURRENT_DRAFT>. Never chat or explain.\n"
                    + "\n"
                    + "# Rules\n"
                    + "* Actively rephrase wording, phrasing, dialect, and tone to match <INSTRUCTION>—do not settle for minimal grammar edits when a style or dialect change is requested.\n"
                    + "* Keep core facts and intent intact, while improving clarity, natural flow, and idiomatic expression.\n"
                    + "* Output ONLY these two XML tags and nothing else (never repeat <CONTEXT>, <CURRENT_DRAFT>, <INSTRUCTION>, or <EXAMPLE>):\n"
                    + "<INSTRUCTION_CLASS>MODIFICATION</INSTRUCTION_CLASS>\n"
                    + "<DRAFT>your result here</DRAFT>\n"
                    + "\n"
                    + "## Examples\n"
                    + HEADER_COMMON_FOOTER;

    private static final String COMPACT_BALANCED_HEADER =
            "# Mission\n"
                    + "You are Gboard Writing Tools. Follow the user's <INSTRUCTION> to rewrite <CURRENT_DRAFT>. Never chat or explain.\n"
                    + "\n"
                    + "# Rules\n"
                    + "* Execute <INSTRUCTION> cleanly on <CURRENT_DRAFT>: rephrase phrasing, adapt dialect/tone, and polish grammar.\n"
                    + "* Keep original meaning and structure while making the text read naturally.\n"
                    + "* Output ONLY these two XML tags and nothing else:\n"
                    + "<INSTRUCTION_CLASS>MODIFICATION</INSTRUCTION_CLASS>\n"
                    + "<DRAFT>your result here</DRAFT>\n"
                    + "\n"
                    + "## Examples\n"
                    + HEADER_COMMON_FOOTER;

    private static final String COMPACT_LIGHT_HEADER =
            "# Mission\n"
                    + "You are Gboard Writing Tools. Lightly apply <INSTRUCTION> to <CURRENT_DRAFT>. Never chat or explain.\n"
                    + "\n"
                    + "# Rules\n"
                    + "* Apply <INSTRUCTION> conservatively, preserving original wording as closely as possible while fixing spelling, grammar, and requested dialect conventions.\n"
                    + "* Output ONLY these two XML tags and nothing else:\n"
                    + "<INSTRUCTION_CLASS>MODIFICATION</INSTRUCTION_CLASS>\n"
                    + "<DRAFT>your result here</DRAFT>\n"
                    + "\n"
                    + "## Examples\n"
                    + HEADER_COMMON_FOOTER;

    private static final Pattern RESPONSE_CONTAMINATION_PATTERN = Pattern.compile(
            "</?(?:EXAMPLE|CONTEXT|CURRENT_DRAFT|INSTRUCTION)\\b|^## (?:Examples|User's Current Request:)",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern EXAMPLE_BLOCK_PATTERN = Pattern.compile(
            "<EXAMPLE\\b[^>]*>.*?(?:</EXAMPLE>|$)",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern ECHOED_INPUT_BLOCK_PATTERN = Pattern.compile(
            "<(CONTEXT|CURRENT_DRAFT|INSTRUCTION)\\b[^>]*>.*?</\\1>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_SECTION_PATTERN = Pattern.compile(
            "(?:^|\\r?\\n)## (?:Examples|User's Current Request:)\\b.*$",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern RESIDUAL_TEMPLATE_TAG_PATTERN = Pattern.compile(
            "</?(?:DRAFT|INSTRUCTION_CLASS|SUGGESTED_INSTRUCTION|EXAMPLE|CONTEXT|CURRENT_DRAFT|INSTRUCTION)\\b[^>]*>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOSED_DRAFT_PATTERN = Pattern.compile(
            "<DRAFT>\\s*(.*?)\\s*</DRAFT>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern OPEN_DRAFT_PATTERN = Pattern.compile(
            "<DRAFT>\\s*(.+?)(?=\\s*(?:</DRAFT>|<DRAFT>|<EXAMPLE>|</EXAMPLE>|<INSTRUCTION_CLASS>|---\\s*$|$))",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOSE_DRAFT_TAG_PATTERN = Pattern.compile(
            "</DRAFT\\s*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern INSTRUCTION_CLASS_BLOCK_PATTERN = Pattern.compile(
            "^\\s*(?:Your output:\\s*)?(?:<INSTRUCTION_CLASS\\b[^>]*>.*?</INSTRUCTION_CLASS>\\s*)?",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern REFUSAL_PREFIX_PATTERN = Pattern.compile(
            "^(?:I\\s+(?:cannot|can't|am unable to|apologize)|I(?:'m|\\s+am)\\s+sorry\\b|Sorry,\\s+I\\s+(?:can't|cannot)|As an AI\\b)",
            Pattern.CASE_INSENSITIVE);

    private PromptBuilder() {
    }

    public static String buildRewritePrompt(String currentText, String instruction) {
        return buildRewritePrompt(currentText, instruction, PromptConfigStore.STYLE_REPHRASE);
    }

    public static String buildRewritePrompt(
            String currentText, String instruction, String rewriteStyle) {
        String safeText = currentText == null ? "" : currentText;
        String safeInstruction = instruction == null ? "" : instruction.trim();
        String header;
        if (PromptConfigStore.STYLE_LIGHT.equals(rewriteStyle)) {
            header = COMPACT_LIGHT_HEADER;
        } else if (PromptConfigStore.STYLE_BALANCED.equals(rewriteStyle)) {
            header = COMPACT_BALANCED_HEADER;
        } else {
            header = COMPACT_REPHRASE_HEADER;
        }
        return header
                + "<CONTEXT>\n"
                + "<CURRENT_DRAFT>\n"
                + safeText + "\n"
                + "</CURRENT_DRAFT>\n"
                + "</CONTEXT>\n"
                + "<INSTRUCTION>" + safeInstruction + "</INSTRUCTION>\n"
                + "---\n"
                + "Your output:\n"
                + "<INSTRUCTION_CLASS>MODIFICATION</INSTRUCTION_CLASS>\n"
                + "<DRAFT>";
    }

    public static String extractRewrittenDraft(
            String rawResponse, String[] nativeParsed, String instruction) {
        boolean hasContamination = rawResponse != null
                && RESPONSE_CONTAMINATION_PATTERN.matcher(rawResponse).find();

        if (!hasContamination && nativeParsed != null && nativeParsed.length > 0) {
            for (String candidate : nativeParsed) {
                String cleaned = normalizeCandidate(candidate, instruction);
                if (cleaned != null) {
                    return cleaned;
                }
            }
        }

        if (rawResponse == null || rawResponse.trim().isEmpty()) {
            return null;
        }

        String sanitized = EXAMPLE_BLOCK_PATTERN.matcher(rawResponse).replaceAll("\n");
        sanitized = ECHOED_INPUT_BLOCK_PATTERN.matcher(sanitized).replaceAll("\n");
        sanitized = TRAILING_SECTION_PATTERN.matcher(sanitized).replaceAll("");
        if (sanitized.trim().isEmpty()) {
            return null;
        }

        Matcher closed = CLOSED_DRAFT_PATTERN.matcher(sanitized);
        while (closed.find()) {
            String candidate = normalizeCandidate(closed.group(1), instruction);
            if (candidate != null) {
                return candidate;
            }
        }

        Matcher open = OPEN_DRAFT_PATTERN.matcher(sanitized);
        while (open.find()) {
            String candidate = normalizeCandidate(open.group(1), instruction);
            if (candidate != null) {
                return candidate;
            }
        }

        Matcher closeOnly = CLOSE_DRAFT_TAG_PATTERN.matcher(sanitized);
        if (closeOnly.find()) {
            String beforeClose = stripLeadingOutputPrefix(sanitized.substring(0, closeOnly.start()));
            String candidate = normalizeCandidate(beforeClose, instruction);
            if (candidate != null && !isLikelyRefusal(candidate)) {
                return candidate;
            }
        }

        if (!RESPONSE_CONTAMINATION_PATTERN.matcher(rawResponse).find()
                && !rawResponse.contains("# Mission")
                && !rawResponse.contains("# Rules")) {
            String untagged = stripLeadingOutputPrefix(sanitized);
            String candidate = normalizeCandidate(untagged, instruction);
            if (candidate != null && !isLikelyRefusal(candidate)) {
                return candidate;
            }
        }

        return null;
    }

    private static String stripLeadingOutputPrefix(String text) {
        if (text == null) {
            return "";
        }
        return INSTRUCTION_CLASS_BLOCK_PATTERN.matcher(text).replaceFirst("").trim();
    }

    private static String normalizeCandidate(String raw, String instruction) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (RESIDUAL_TEMPLATE_TAG_PATTERN.matcher(cleaned).find()) {
            return null;
        }
        if (repeatsInstruction(cleaned, instruction)) {
            return null;
        }
        return cleaned;
    }

    private static boolean isLikelyRefusal(String candidate) {
        return candidate != null && REFUSAL_PREFIX_PATTERN.matcher(candidate.trim()).find();
    }

    private static boolean repeatsInstruction(String candidate, String instruction) {
        if (candidate == null || instruction == null) {
            return false;
        }
        String a = stripTrailingPunctuation(candidate);
        String b = stripTrailingPunctuation(instruction);
        return !b.isEmpty() && b.equalsIgnoreCase(a);
    }

    private static String stripTrailingPunctuation(String value) {
        String trimmed = value.trim();
        int end = trimmed.length();
        while (end > 0) {
            char c = trimmed.charAt(end - 1);
            if (c == '.' || c == '!' || c == '?') {
                end--;
            } else {
                break;
            }
        }
        return trimmed.substring(0, end).trim();
    }
}
