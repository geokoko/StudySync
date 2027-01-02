package com.studysync.presentation.ui.components;

import com.studysync.domain.exception.ValidationException;
import com.studysync.domain.service.TaskService;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;
import javafx.scene.text.TextFlow;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableBody;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.Document;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.ThematicBreak;

import java.util.function.Consumer;

/**
 * Native JavaFX renderer for CommonMark + GFM tables, replacing {@code WebView}.
 *
 * <p>Security invariants:</p>
 * <ul>
 *   <li>Raw HTML blocks and inline HTML render strictly as plain escaped text.</li>
 *   <li>Images never perform network or file fetches; only alt text is rendered.</li>
 *   <li>Links are validated through {@link TaskService#validateLinkUrl(String)} and opened
 *       via the supplied handler (typically {@code HostServices::showDocument}); invalid or
 *       non-HTTP(S) schemes (such as {@code javascript:}) render as inert text.</li>
 * </ul>
 */
final class MarkdownView extends VBox {

    private final VBox body = new VBox(8);
    private final Button copyButton = new Button("Copy");
    private final HBox toolbar = new HBox(8);
    private final Consumer<String> onOpenLink;
    private final Consumer<String> onCopy;
    private String sourceMarkdown = "";

    MarkdownView(Consumer<String> onOpenLink) {
        this(onOpenLink, MarkdownView::copyToSystemClipboard, true);
    }

    MarkdownView(Consumer<String> onOpenLink, boolean showCopyButton) {
        this(onOpenLink, MarkdownView::copyToSystemClipboard, showCopyButton);
    }

    MarkdownView(Consumer<String> onOpenLink, Consumer<String> onCopy, boolean showCopyButton) {
        super(6);
        this.onOpenLink = onOpenLink;
        this.onCopy = onCopy != null ? onCopy : MarkdownView::copyToSystemClipboard;
        getStyleClass().add("md-view");
        setMinWidth(0);
        body.setMinWidth(0);

        copyButton.getStyleClass().addAll("btn-gray", "btn-small");
        copyButton.setAccessibleText("Copy markdown text");
        copyButton.setOnAction(e -> copySourceText());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        toolbar.setAlignment(Pos.CENTER_RIGHT);
        toolbar.getChildren().addAll(spacer, copyButton);
        toolbar.setVisible(showCopyButton);
        toolbar.setManaged(showCopyButton);

        getChildren().addAll(toolbar, body);
    }

    /** Renders {@code markdown} into native JavaFX controls, replacing prior content. */
    void setMarkdown(String markdown) {
        this.sourceMarkdown = markdown == null ? "" : markdown;
        body.getChildren().clear();
        copyButton.setText("Copy");
        boolean empty = sourceMarkdown.isBlank();
        copyButton.setDisable(empty);
        if (empty) {
            Label placeholder = new Label("Nothing written yet.");
            placeholder.getStyleClass().add("md-empty");
            TaskStyleUtils.fontItalic(placeholder, 12);
            TaskStyleUtils.textColor(placeholder, TaskStyleUtils.COLOR_MUTED);
            body.getChildren().add(placeholder);
            return;
        }
        Node doc = Markdown.parse(sourceMarkdown);
        renderBlocks(doc, body);
    }

    String getSourceMarkdown() {
        return sourceMarkdown;
    }

    void copySourceText() {
        if (sourceMarkdown.isBlank()) {
            return;
        }
        onCopy.accept(sourceMarkdown);
        copyButton.setText("Copied");
    }

    /** Renders a standalone CommonMark fragment without a toolbar (e.g. inside virtualized cells). */
    static VBox renderBody(String markdown, Consumer<String> onOpenLink) {
        MarkdownView view = new MarkdownView(onOpenLink, false);
        view.setMarkdown(markdown);
        return view.body;
    }

    private static void copyToSystemClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void renderBlocks(Node parent, VBox target) {
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) {
            javafx.scene.Node rendered = renderBlock(child);
            if (rendered != null) {
                target.getChildren().add(rendered);
            }
        }
    }

    private javafx.scene.Node renderBlock(Node node) {
        if (node instanceof Document) {
            VBox box = new VBox(8);
            box.setMinWidth(0);
            renderBlocks(node, box);
            return box;
        }
        if (node instanceof Heading heading) {
            int size = switch (heading.getLevel()) {
                case 1 -> 18;
                case 2 -> 16;
                case 3 -> 14;
                default -> 13;
            };
            TextFlow flow = new TextFlow();
            flow.getStyleClass().add("md-heading");
            flow.setMinWidth(0);
            renderInlines(heading, flow, true, false, size);
            return flow;
        }
        if (node instanceof Paragraph paragraph) {
            TextFlow flow = new TextFlow();
            flow.getStyleClass().add("md-paragraph");
            flow.setMinWidth(0);
            flow.setLineSpacing(3);
            renderInlines(paragraph, flow, false, false, 13);
            return flow;
        }
        if (node instanceof BulletList list) {
            VBox box = new VBox(4);
            box.setPadding(new Insets(0, 0, 0, 12));
            box.setMinWidth(0);
            for (Node item = list.getFirstChild(); item != null; item = item.getNext()) {
                if (item instanceof ListItem listItem) {
                    box.getChildren().add(renderListItem("\u2022", listItem));
                }
            }
            return box;
        }
        if (node instanceof OrderedList list) {
            VBox box = new VBox(4);
            box.setPadding(new Insets(0, 0, 0, 12));
            box.setMinWidth(0);
            int number = list.getStartNumber() > 0 ? list.getStartNumber() : 1;
            for (Node item = list.getFirstChild(); item != null; item = item.getNext()) {
                if (item instanceof ListItem listItem) {
                    box.getChildren().add(renderListItem(number + ".", listItem));
                    number++;
                }
            }
            return box;
        }
        if (node instanceof BlockQuote quote) {
            VBox box = new VBox(6);
            box.getStyleClass().add("md-blockquote");
            box.setMinWidth(0);
            renderBlocks(quote, box);
            return box;
        }
        if (node instanceof FencedCodeBlock code) {
            return renderCodeBlock(code.getLiteral());
        }
        if (node instanceof IndentedCodeBlock code) {
            return renderCodeBlock(code.getLiteral());
        }
        if (node instanceof ThematicBreak) {
            Separator separator = new Separator();
            separator.getStyleClass().add("md-rule");
            return separator;
        }
        if (node instanceof HtmlBlock html) {
            TextFlow flow = new TextFlow();
            flow.getStyleClass().add("md-paragraph");
            flow.setMinWidth(0);
            Text raw = styledText(html.getLiteral() == null ? "" : html.getLiteral().stripTrailing(),
                    false, false, false, 13);
            flow.getChildren().add(raw);
            return flow;
        }
        if (node instanceof TableBlock table) {
            return renderTable(table);
        }
        return null;
    }

    private HBox renderListItem(String markerText, ListItem item) {
        Label marker = new Label(markerText);
        marker.setMinWidth(Region.USE_PREF_SIZE);
        TaskStyleUtils.fontBold(marker, 12);
        VBox content = new VBox(4);
        content.setMinWidth(0);
        HBox.setHgrow(content, Priority.ALWAYS);
        renderBlocks(item, content);
        HBox row = new HBox(6, marker, content);
        row.setAlignment(Pos.TOP_LEFT);
        row.setMinWidth(0);
        return row;
    }

    private VBox renderCodeBlock(String literal) {
        String text = literal == null ? "" : literal.stripTrailing();
        Label code = new Label(text);
        code.setWrapText(true);
        code.setMaxWidth(Double.MAX_VALUE);
        code.getStyleClass().add("md-code-text");
        VBox box = new VBox(code);
        box.getStyleClass().add("md-code-block");
        box.setMinWidth(0);
        return box;
    }

    private GridPane renderTable(TableBlock table) {
        GridPane grid = new GridPane();
        grid.getStyleClass().add("md-table");
        grid.setMinWidth(0);
        int rowIndex = 0;
        int maxColumns = 0;
        for (Node section = table.getFirstChild(); section != null; section = section.getNext()) {
            boolean header = section instanceof TableHead;
            if (!(section instanceof TableHead) && !(section instanceof TableBody)) {
                continue;
            }
            for (Node row = section.getFirstChild(); row != null; row = row.getNext()) {
                if (!(row instanceof TableRow)) {
                    continue;
                }
                int colIndex = 0;
                for (Node cellNode = row.getFirstChild(); cellNode != null; cellNode = cellNode.getNext()) {
                    if (!(cellNode instanceof TableCell cell)) {
                        continue;
                    }
                    TextFlow flow = new TextFlow();
                    flow.setMinWidth(0);
                    flow.setTextAlignment(tableTextAlignment(cell.getAlignment()));
                    renderInlines(cell, flow, header, false, 12);
                    VBox wrapper = new VBox(flow);
                    wrapper.getStyleClass().add(header ? "md-table-header" : "md-table-cell");
                    wrapper.setAlignment(tableAlignment(cell.getAlignment()));
                    wrapper.setMaxWidth(Double.MAX_VALUE);
                    GridPane.setHgrow(wrapper, Priority.ALWAYS);
                    GridPane.setHalignment(wrapper, tableHPos(cell.getAlignment()));
                    grid.add(wrapper, colIndex, rowIndex);
                    colIndex++;
                }
                maxColumns = Math.max(maxColumns, colIndex);
                rowIndex++;
            }
        }
        for (int c = 0; c < maxColumns; c++) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setMinWidth(0);
            cc.setHgrow(Priority.ALWAYS);
            cc.setFillWidth(true);
            grid.getColumnConstraints().add(cc);
        }
        return grid;
    }

    private static TextAlignment tableTextAlignment(TableCell.Alignment alignment) {
        if (alignment == TableCell.Alignment.RIGHT) {
            return TextAlignment.RIGHT;
        }
        if (alignment == TableCell.Alignment.CENTER) {
            return TextAlignment.CENTER;
        }
        return TextAlignment.LEFT;
    }

    private static Pos tableAlignment(TableCell.Alignment alignment) {
        if (alignment == TableCell.Alignment.RIGHT) {
            return Pos.CENTER_RIGHT;
        }
        if (alignment == TableCell.Alignment.CENTER) {
            return Pos.CENTER;
        }
        return Pos.CENTER_LEFT;
    }

    private static HPos tableHPos(TableCell.Alignment alignment) {
        if (alignment == TableCell.Alignment.RIGHT) {
            return HPos.RIGHT;
        }
        if (alignment == TableCell.Alignment.CENTER) {
            return HPos.CENTER;
        }
        return HPos.LEFT;
    }

    private void renderInlines(Node parent, TextFlow flow, boolean bold, boolean italic, int fontSize) {
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof org.commonmark.node.Text text) {
                flow.getChildren().add(styledText(text.getLiteral(), bold, italic, false, fontSize));
            } else if (child instanceof SoftLineBreak) {
                flow.getChildren().add(styledText(" ", bold, italic, false, fontSize));
            } else if (child instanceof HardLineBreak) {
                flow.getChildren().add(styledText("\n", bold, italic, false, fontSize));
            } else if (child instanceof Emphasis) {
                renderInlines(child, flow, bold, true, fontSize);
            } else if (child instanceof StrongEmphasis) {
                renderInlines(child, flow, true, italic, fontSize);
            } else if (child instanceof Code code) {
                flow.getChildren().add(styledText(code.getLiteral(), bold, italic, true, Math.max(11, fontSize - 1)));
            } else if (child instanceof HtmlInline html) {
                flow.getChildren().add(styledText(html.getLiteral(), bold, italic, false, fontSize));
            } else if (child instanceof Image image) {
                // Never fetch remote or local image URLs from untrusted markdown; show alt text only.
                String alt = collectPlainText(image).trim();
                if (!alt.isEmpty()) {
                    Text altNode = styledText("[" + alt + "]", false, true, false, fontSize);
                    altNode.getStyleClass().add("md-image-alt");
                    flow.getChildren().add(altNode);
                }
            } else if (child instanceof Link link) {
                renderLink(link, flow, bold, italic, fontSize);
            } else {
                renderInlines(child, flow, bold, italic, fontSize);
            }
        }
    }

    private void renderLink(Link link, TextFlow flow, boolean bold, boolean italic, int fontSize) {
        String label = collectPlainText(link);
        if (label.isBlank()) {
            label = link.getDestination() == null ? "" : link.getDestination();
        }
        String validatedUrl = validateHttpLink(link.getDestination());
        if (validatedUrl != null && onOpenLink != null) {
            Hyperlink hyperlink = new Hyperlink(label);
            hyperlink.getStyleClass().add("md-link");
            hyperlink.setPadding(Insets.EMPTY);
            hyperlink.setTooltip(new Tooltip(validatedUrl));
            if (bold && italic) {
                TaskStyleUtils.fontBold(hyperlink, fontSize);
                TaskStyleUtils.fontItalic(hyperlink, fontSize);
            } else if (bold) {
                TaskStyleUtils.fontBold(hyperlink, fontSize);
            } else if (italic) {
                TaskStyleUtils.fontItalic(hyperlink, fontSize);
            } else {
                TaskStyleUtils.fontNormal(hyperlink, fontSize);
            }
            hyperlink.setOnAction(e -> onOpenLink.accept(validatedUrl));
            flow.getChildren().add(hyperlink);
        } else {
            flow.getChildren().add(styledText(label, bold, italic, false, fontSize));
        }
    }

    private static String validateHttpLink(String destination) {
        if (destination == null || destination.isBlank()) {
            return null;
        }
        try {
            return TaskService.validateLinkUrl(destination);
        } catch (ValidationException invalid) {
            return null;
        }
    }

    private static String collectPlainText(Node node) {
        StringBuilder out = new StringBuilder();
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof org.commonmark.node.Text text) {
                out.append(text.getLiteral());
            } else if (child instanceof Code code) {
                out.append(code.getLiteral());
            } else if (child instanceof SoftLineBreak || child instanceof HardLineBreak) {
                out.append(' ');
            } else {
                out.append(collectPlainText(child));
            }
        }
        return out.toString();
    }

    private static Text styledText(String literal, boolean bold, boolean italic, boolean code, int fontSize) {
        Text text = new Text(literal == null ? "" : literal);
        text.getStyleClass().add("md-text");
        StringBuilder style = new StringBuilder();
        if (code) {
            style.append("-fx-font-family: 'Monospace'; ");
            text.getStyleClass().add("md-inline-code");
        }
        if (bold) {
            style.append("-fx-font-weight: bold; ");
        }
        if (italic) {
            style.append("-fx-font-style: italic; ");
        }
        style.append("-fx-font-size: ").append(fontSize).append("px;");
        text.setStyle(style.toString());
        return text;
    }
}
