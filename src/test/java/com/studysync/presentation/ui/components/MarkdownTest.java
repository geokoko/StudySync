package com.studysync.presentation.ui.components;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.text.Text;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkdownTest {

    @BeforeAll
    static void startJavaFx() throws Exception {
        SessionVisibilityTest.startJavaFx();
        Platform.setImplicitExit(false);
    }

    @Test
    void tableSkeletonRendersAsAGridPaneWithTheRequestedColumns() throws Exception {
        onFx(() -> {
            MarkdownView view = new MarkdownView(url -> { });
            view.setMarkdown(Markdown.tableSkeleton(6));

            GridPane table = nodes(view, GridPane.class).stream().findFirst().orElseThrow();
            assertEquals(6, table.getColumnConstraints().size());
            long headerCells = table.getChildren().stream()
                    .filter(node -> node.getStyleClass().contains("md-table-header")).count();
            long bodyCells = table.getChildren().stream()
                    .filter(node -> node.getStyleClass().contains("md-table-cell")).count();
            assertEquals(6, headerCells);
            assertEquals(12, bodyCells); // two empty body rows × six columns
        });
    }

    @Test
    void filledInTableAndBlocksRenderNatively() throws Exception {
        onFx(() -> {
            String entry = """
                    # Daily Summary

                    Tracked the day with **focus** and `code`:

                    > Keep going

                    - First item
                    - Second item

                    | Time  | HR | Anxiety |
                    | ----- | -: | ------: |
                    | 09:00 | 70 |    2/10 |
                    | 14:00 | 92 |    5/10 |
                    """;

            MarkdownView view = new MarkdownView(url -> { });
            view.setMarkdown(entry);

            GridPane table = nodes(view, GridPane.class).stream().findFirst().orElseThrow();
            assertEquals(3, table.getColumnConstraints().size());
            String allText = renderedText(view);
            assertTrue(allText.contains("Daily Summary"), allText);
            assertTrue(allText.contains("09:00"), allText);
            assertTrue(allText.contains("92"), allText);
            assertTrue(allText.contains("Keep going"), allText);
            assertTrue(allText.contains("First item"), allText);
        });
    }

    @Test
    void rawHtmlRendersAsPlainTextAndUnsafeLinksStayInert() throws Exception {
        onFx(() -> {
            List<String> opened = new ArrayList<>();
            MarkdownView view = new MarkdownView(opened::add);
            view.setMarkdown("<script>alert('x')</script>\n\n[go](javascript:alert('x'))");

            assertTrue(nodes(view, Hyperlink.class).isEmpty(), "javascript: links must never become Hyperlinks");
            String text = renderedText(view);
            assertTrue(text.contains("<script>alert('x')</script>"), text);
            assertTrue(text.contains("go"), text);
            assertTrue(opened.isEmpty());
        });
    }

    @Test
    void validHttpLinksInvokeTheOpenHandler() throws Exception {
        onFx(() -> {
            List<String> opened = new ArrayList<>();
            MarkdownView view = new MarkdownView(opened::add);
            view.setMarkdown("Read [StudySync Guide](https://example.com/guide?a=1).");

            Hyperlink link = nodes(view, Hyperlink.class).stream().findFirst().orElseThrow();
            assertEquals("StudySync Guide", link.getText());
            link.fire();
            assertEquals(List.of("https://example.com/guide?a=1"), opened);
        });
    }

    @Test
    void remoteImagesRenderAltTextOnlyWithoutExposingTheUrl() throws Exception {
        onFx(() -> {
            MarkdownView view = new MarkdownView(url -> { });
            view.setMarkdown("![tracking pixel](https://attacker.example/pixel?id=42)");

            String text = renderedText(view);
            assertFalse(text.contains("attacker.example"), text);
            assertTrue(text.contains("tracking pixel"), text);
            assertTrue(nodes(view, Hyperlink.class).isEmpty());
        });
    }

    @Test
    void copyButtonCopiesSourceMarkdown() throws Exception {
        onFx(() -> {
            AtomicReference<String> copied = new AtomicReference<>();
            String source = "## Heading\n\nSome **bold** notes.";
            MarkdownView view = new MarkdownView(url -> { }, copied::set, true);
            view.setMarkdown(source);

            Button copy = nodes(view, Button.class).stream()
                    .filter(b -> "Copy".equals(b.getText()))
                    .findFirst().orElseThrow();
            copy.fire();

            assertEquals(source, copied.get());
            assertEquals("Copied", copy.getText());
        });
    }

    @Test
    void previewLineSkipsTableRowsAndStripsMarkers() {
        assertEquals("Rough afternoon", Markdown.previewLine("## Rough afternoon\n\n| a | b |\n| - | - |"));
        assertEquals("bold start", Markdown.previewLine("**bold start**"));
        // Nothing but a table: better to show the first row than nothing at all.
        assertEquals("| Time | HR |", Markdown.previewLine("| Time | HR |\n| --- | --- |"));
        assertEquals("", Markdown.previewLine(null));
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            action.run();
            return null;
        });
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    private static <T extends Node> List<T> nodes(Node root, Class<T> type) {
        List<T> result = new ArrayList<>();
        if (type.isInstance(root)) {
            result.add(type.cast(root));
        }
        if (root instanceof Parent parent) {
            parent.getChildrenUnmodifiable().forEach(child -> result.addAll(nodes(child, type)));
        }
        return result;
    }

    private static String renderedText(Node root) {
        StringBuilder out = new StringBuilder();
        for (Node node : nodes(root, Node.class)) {
            if (node instanceof Text text) {
                out.append(text.getText()).append('\n');
            } else if (node instanceof Label label && label.getText() != null) {
                out.append(label.getText()).append('\n');
            } else if (node instanceof Hyperlink link && link.getText() != null) {
                out.append(link.getText()).append('\n');
            }
        }
        return out.toString();
    }
}
