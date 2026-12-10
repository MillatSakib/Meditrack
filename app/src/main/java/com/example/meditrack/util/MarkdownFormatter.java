package com.example.meditrack.util;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

/**
 * Lightweight zero-dependency Markdown-to-Spannable renderer for MediTrack AI chat bubbles.
 * Supports headings (###), bold (**text**), italic (*text*), inline code (`code`), and bullet lists (- / *).
 */
public final class MarkdownFormatter {

    private MarkdownFormatter() {
    }

    public static CharSequence format(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }

        SpannableStringBuilder out = new SpannableStringBuilder();
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);

        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
            }
            String line = lines[i];
            String trimmedStart = line.trim();

            if (trimmedStart.startsWith("### ") || trimmedStart.startsWith("## ") || trimmedStart.startsWith("# ")) {
                String heading = trimmedStart.replaceFirst("^#{1,6}\\s+", "");
                int start = out.length();
                appendInlineMarkdown(out, heading);
                int end = out.length();
                if (end > start) {
                    out.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new RelativeSizeSpan(1.06f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            } else if (trimmedStart.startsWith("- ") || trimmedStart.startsWith("* ")) {
                String bulletBody = trimmedStart.substring(2).trim();
                out.append("• ");
                appendInlineMarkdown(out, bulletBody);
            } else {
                appendInlineMarkdown(out, line);
            }
        }
        return out;
    }

    /**
     * Pure-Java plain-text Markdown stripper (safe on JVM unit tests without Android framework).
     */
    public static String toPlainText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("### ") || trimmed.startsWith("## ") || trimmed.startsWith("# ")) {
                trimmed = trimmed.replaceFirst("^#{1,6}\\s+", "");
                out.append(stripInlineMarkers(trimmed));
            } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                out.append("• ").append(stripInlineMarkers(trimmed.substring(2).trim()));
            } else {
                out.append(stripInlineMarkers(line));
            }
        }
        return out.toString();
    }

    private static String stripInlineMarkers(String text) {
        return text
                .replaceAll("\\*\\*(.+?)\\*\\*", "$1")
                .replaceAll("__(.+?)__", "$1")
                .replaceAll("`([^`]+)`", "$1")
                .replaceAll("(?<!\\w)\\*([^\\s*][^*]*?[^\\s*])\\*(?!\\w)", "$1");
    }

    private static void appendInlineMarkdown(SpannableStringBuilder sb, String text) {
        int len = text.length();
        int idx = 0;
        while (idx < len) {
            // Bold: **text** or __text__
            if (idx + 1 < len && ((text.charAt(idx) == '*' && text.charAt(idx + 1) == '*')
                    || (text.charAt(idx) == '_' && text.charAt(idx + 1) == '_'))) {
                String delim = text.substring(idx, idx + 2);
                int close = text.indexOf(delim, idx + 2);
                if (close > idx + 2) {
                    String inner = text.substring(idx + 2, close);
                    int start = sb.length();
                    appendInlineMarkdown(sb, inner);
                    int end = sb.length();
                    if (end > start) {
                        sb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    idx = close + 2;
                    continue;
                }
            }

            // Inline code: `text`
            if (text.charAt(idx) == '`') {
                int close = text.indexOf('`', idx + 1);
                if (close > idx + 1) {
                    String inner = text.substring(idx + 1, close);
                    int start = sb.length();
                    sb.append(inner);
                    int end = sb.length();
                    sb.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    idx = close + 1;
                    continue;
                }
            }

            // Italic: *text* (only when non-space immediately follows opening *)
            if (text.charAt(idx) == '*' && idx + 1 < len && text.charAt(idx + 1) != ' ' && text.charAt(idx + 1) != '*') {
                int close = text.indexOf('*', idx + 1);
                if (close > idx + 1 && text.charAt(close - 1) != ' ') {
                    String inner = text.substring(idx + 1, close);
                    int start = sb.length();
                    appendInlineMarkdown(sb, inner);
                    int end = sb.length();
                    if (end > start) {
                        sb.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    idx = close + 1;
                    continue;
                }
            }

            sb.append(text.charAt(idx));
            idx++;
        }
    }
}
