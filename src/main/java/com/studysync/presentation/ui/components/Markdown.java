package com.studysync.presentation.ui.components;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;

import java.util.List;

/**
 * Markdown parsing and text helpers for reflections and task notes: entries are
 * stored as plain CommonMark text (with GFM tables) and rendered natively into
 * JavaFX nodes via {@link MarkdownView}.
 */
final class Markdown {

    private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();

    private Markdown() { /* utility class */ }

    /** Parses CommonMark + GFM tables into an AST ready for native rendering. */
    static Node parse(String markdown) {
        return PARSER.parse(markdown == null ? "" : markdown);
    }

    /**
     * A GitHub-flavoured table skeleton: placeholder headers and two empty
     * rows, padded so the source stays readable while it is being filled in.
     */
    static String tableSkeleton(int columns) {
        int cols = Math.max(1, columns);
        StringBuilder md = new StringBuilder("\n");
        for (int c = 1; c <= cols; c++) {
            md.append("| Column ").append(c).append(' ');
        }
        md.append("|\n");
        for (int c = 1; c <= cols; c++) {
            md.append("| --- ");
        }
        md.append("|\n");
        for (int row = 0; row < 2; row++) {
            md.append("|     ".repeat(cols)).append("|\n");
        }
        return md.toString();
    }

    /**
     * The first line worth putting in a list: heading markers and inline
     * emphasis are stripped, table rules and quote markers skipped, so an
     * entry that opens with a table still shows something readable.
     */
    static String previewLine(String markdown) {
        if (markdown == null) {
            return "";
        }
        for (String line : markdown.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith(">") || trimmed.startsWith("|")
                    || trimmed.startsWith("---") || trimmed.startsWith("```")) {
                continue;
            }
            return trimmed.replaceAll("^#+\\s*", "").replaceAll("[*_`]", "").trim();
        }
        // Nothing but tables or quotes — fall back to the first non-empty line.
        for (String line : markdown.split("\\R")) {
            if (!line.isBlank()) {
                return line.trim();
            }
        }
        return "";
    }
}
