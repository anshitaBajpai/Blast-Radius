package com.sia.analyzer;

/** Keeps text from elsewhere from breaking the Markdown around it. */
public final class Markdown {

    private Markdown() {
    }

    public static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    /** For a table cell. */
    public static String cell(String text) {
        return oneLine(text).replace("|", "\\|");
    }
}
