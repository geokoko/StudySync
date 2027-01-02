package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.DailyReflection;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.StudyService;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ModalManager;
import com.studysync.presentation.ui.ToastHost;
import com.studysync.presentation.ui.UiExecutor;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * The diary: every past reflection in one browsable, searchable list on the
 * left; on the right either one day open for writing, or the whole diary
 * rendered natively as a virtualized scrolling thread of dated entries.
 *
 * <p>Entries are markdown — tables included — written as source in the editor
 * and read rendered natively via {@link MarkdownView}. They can be exported as
 * one {@code YYYY-MM-DD.md} file per day.</p>
 *
 * <p>Entries save themselves — a short pause in typing, leaving the editor,
 * or moving to another day all flush the text. Clearing an entry deletes it.</p>
 */
public class ReflectionDiaryPanel extends BorderPane implements RefreshablePanel {

    private static final DateTimeFormatter HEADER_FORMAT =
            DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy");
    private static final DateTimeFormatter LIST_FORMAT =
            DateTimeFormatter.ofPattern("EEE, d MMM yyyy");
    /** Column counts offered by the "Table" button. */
    private static final int[] TABLE_COLUMNS = {2, 3, 4, 5, 6};

    private final StudyService studyService;
    private final DateTimeService dateTimeService;
    private final Consumer<String> onOpenLink;
    private final Executor backgroundExecutor;
    private final ModalManager modalManager;
    private final ToastHost toastHost;
    private final AppNavigator appNavigator;

    private final ObservableList<DailyReflection> entries = FXCollections.observableArrayList();
    private final FilteredList<DailyReflection> matches = new FilteredList<>(entries);
    private final ListView<DailyReflection> entryList = new ListView<>(matches);
    private final ListView<DailyReflection> feedList = new ListView<>(matches);
    private final Label feedPlaceholder = new Label();
    private final TextField searchField = new TextField();
    private final Label entryCount = new Label();
    private final DatePicker datePicker = new DatePicker();
    private final Label dateHeader = new Label();
    private final ReflectionEditor reflectionEditor;
    private final TextArea editor;
    private final Label wordCount;
    private final Label status;
    private final ToggleButton writeToggle = new ToggleButton("Write");
    private final ToggleButton readToggle = new ToggleButton("Read");
    private final PauseTransition searchDebounce = new PauseTransition(Duration.millis(150));

    private LocalDate openDate;
    /** Bumped on every async reload; stale background loads compare against it on the FX thread. */
    private int reloadGeneration;

    public ReflectionDiaryPanel(StudyService studyService, DateTimeService dateTimeService) {
        this(studyService, dateTimeService, null, UiExecutor.shared(), null, null, AppNavigator.noOp(), true);
    }

    ReflectionDiaryPanel(StudyService studyService, DateTimeService dateTimeService,
                         Consumer<String> onOpenLink, Executor backgroundExecutor,
                         boolean loadImmediately) {
        this(studyService, dateTimeService, onOpenLink, backgroundExecutor, null, null, AppNavigator.noOp(), loadImmediately);
    }

    public ReflectionDiaryPanel(StudyService studyService, DateTimeService dateTimeService,
                                Consumer<String> onOpenLink, Executor backgroundExecutor) {
        this(studyService, dateTimeService, onOpenLink, backgroundExecutor, null, null, AppNavigator.noOp(), false);
    }

    public ReflectionDiaryPanel(StudyService studyService, DateTimeService dateTimeService,
                                Consumer<String> onOpenLink, Executor backgroundExecutor,
                                ModalManager modalManager, ToastHost toastHost, boolean loadImmediately) {
        this(studyService, dateTimeService, onOpenLink, backgroundExecutor, modalManager, toastHost,
                AppNavigator.noOp(), loadImmediately);
    }

    public ReflectionDiaryPanel(StudyService studyService, DateTimeService dateTimeService,
                                Consumer<String> onOpenLink, Executor backgroundExecutor,
                                ModalManager modalManager, ToastHost toastHost,
                                AppNavigator appNavigator, boolean loadImmediately) {
        this.studyService = studyService;
        this.dateTimeService = dateTimeService;
        this.onOpenLink = onOpenLink;
        this.backgroundExecutor = backgroundExecutor != null ? backgroundExecutor : UiExecutor.shared();
        this.modalManager = modalManager;
        this.toastHost = toastHost;
        this.appNavigator = appNavigator != null ? appNavigator : AppNavigator.noOp();
        this.openDate = dateTimeService.getCurrentDate();
        this.reflectionEditor = new ReflectionEditor(studyService, () -> {
            reloadEntriesAsync();
            this.appNavigator.notifyDataChanged();
        });
        this.editor = reflectionEditor.getTextArea();
        this.wordCount = reflectionEditor.getWordCountLabel();
        this.status = reflectionEditor.getStatusLabel();

        getStyleClass().addAll("tab-content-area", "panel-bg-warm");
        setPadding(new Insets(20));
        setLeft(buildSidebar());
        setCenter(buildEditor());
        BorderPane.setMargin(getCenter(), new Insets(0, 0, 0, 20));

        searchDebounce.setOnFinished(e -> applyFilter(searchField.getText()));
        dateTimeService.addDateChangeListener(this::onDateChanged);

        if (loadImmediately) {
            updateDisplay();
        }
    }

    // ── Layout ──────────────────────────────────────────────────

    private VBox buildSidebar() {
        VBox sidebar = new VBox(12);
        sidebar.getStyleClass().add("section-card");
        sidebar.setPadding(new Insets(15));
        sidebar.setPrefWidth(300);
        sidebar.setMinWidth(300);

        Label title = new Label("Diary");
        title.setGraphic(TaskStyleUtils.iconLabel("✎", 20));
        TaskStyleUtils.fontBold(title, 20);

        searchField.setPromptText("Search entries…");
        searchField.textProperty().addListener((obs, old, text) -> searchDebounce.playFromStart());

        TaskStyleUtils.fontNormal(entryCount, 11);
        TaskStyleUtils.textColor(entryCount, TaskStyleUtils.COLOR_MUTED);

        entryList.setCellFactory(view -> new EntryCell());
        entryList.setPlaceholder(new Label("No reflections yet."));
        entryList.getSelectionModel().selectedItemProperty().addListener((obs, old, entry) -> {
            if (entry != null && !entry.getDate().equals(openDate)) {
                goTo(entry.getDate());
            }
        });
        VBox.setVgrow(entryList, Priority.ALWAYS);

        sidebar.getChildren().addAll(title, searchField, entryCount, entryList);
        return sidebar;
    }

    private VBox buildEditor() {
        VBox pane = new VBox(12);
        pane.getStyleClass().add("section-card");
        pane.setPadding(new Insets(20));

        Button prev = new Button();
        prev.setGraphic(TaskStyleUtils.iconLabel("◀", 12));
        prev.setAccessibleText("Previous day");
        prev.getStyleClass().add("btn-primary");
        prev.setOnAction(e -> goTo(openDate.minusDays(1)));

        Button next = new Button();
        next.setGraphic(TaskStyleUtils.iconLabel("▶", 12));
        next.setAccessibleText("Next day");
        next.getStyleClass().add("btn-primary");
        next.setOnAction(e -> goTo(openDate.plusDays(1)));

        Button today = new Button("Today");
        today.getStyleClass().add("btn-purple");
        today.setOnAction(e -> goTo(dateTimeService.getCurrentDate()));

        TaskStyleUtils.fontBold(dateHeader, 18);

        datePicker.setOnAction(e -> {
            LocalDate picked = datePicker.getValue();
            if (picked != null && !picked.equals(openDate)) {
                goTo(picked);
            }
        });

        ToggleGroup modes = new ToggleGroup();
        writeToggle.setToggleGroup(modes);
        readToggle.setToggleGroup(modes);
        writeToggle.setSelected(true);
        modes.selectedToggleProperty().addListener((obs, old, selected) -> {
            if (selected == null) {
                old.setSelected(true); // never leave both off
                return;
            }
            showFeed(selected == readToggle);
        });

        MenuButton tableButton = new MenuButton("Table");
        tableButton.setGraphic(TaskStyleUtils.iconLabel("▦", 12));
        tableButton.getStyleClass().add("btn-primary");
        for (int columns : TABLE_COLUMNS) {
            MenuItem item = new MenuItem(columns + " columns");
            int cols = columns;
            item.setOnAction(e -> insertTable(cols));
            tableButton.getItems().add(item);
        }
        tableButton.disableProperty().bind(readToggle.selectedProperty());

        MenuButton exportButton = new MenuButton("Export");
        exportButton.setGraphic(TaskStyleUtils.iconLabel("⇩", 12));
        exportButton.getStyleClass().add("btn-purple");
        MenuItem exportOne = new MenuItem("This entry…");
        exportOne.setOnAction(e -> exportEntry());
        MenuItem exportAllItem = new MenuItem("All shown entries…");
        exportAllItem.setOnAction(e -> exportAll(exportAllItem));
        exportButton.getItems().addAll(exportOne, exportAllItem);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(10, prev, next, dateHeader, spacer, datePicker, today);
        header.setAlignment(Pos.CENTER_LEFT);

        Region toolbarSpacer = new Region();
        HBox.setHgrow(toolbarSpacer, Priority.ALWAYS);
        HBox toolbar = new HBox(10, writeToggle, readToggle, toolbarSpacer, tableButton, exportButton);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        // One paragraph: a TextInputControl strips line breaks from its prompt text.
        editor.setPromptText("How did today go? What went well, what got in the way, what did you learn, "
                + "and what would you do differently tomorrow? Markdown works here: **bold**, # headings, "
                + "lists, and tables (the Table button drops one in). Read shows it rendered.");

        feedPlaceholder.setWrapText(true);
        TaskStyleUtils.fontItalic(feedPlaceholder, 13);
        TaskStyleUtils.textColor(feedPlaceholder, TaskStyleUtils.COLOR_MUTED);
        updateFeedPlaceholder();
        feedList.setCellFactory(view -> new FeedCell());
        feedList.setPlaceholder(feedPlaceholder);
        feedList.getStyleClass().addAll("transparent-bg", "diary-feed-list");
        feedList.setVisible(false);
        feedList.setManaged(false);

        StackPane body = new StackPane(editor, feedList);
        VBox.setVgrow(body, Priority.ALWAYS);

        Region footSpacer = new Region();
        HBox.setHgrow(footSpacer, Priority.ALWAYS);
        HBox footer = new HBox(10, wordCount, footSpacer, status);
        footer.setAlignment(Pos.CENTER_LEFT);

        pane.getChildren().addAll(header, toolbar, body, footer);
        return pane;
    }

    // ── Behaviour ───────────────────────────────────────────────

    /** Deep-link entry point from {@link AppNavigator}: opens {@code date} in Write mode. */
    public void openDate(LocalDate date) {
        if (date == null) {
            return;
        }
        reloadEntriesAsync();
        goTo(date);
    }

    /** Navigating to a specific day means writing in it — reading is the thread. */
    private void goTo(LocalDate date) {
        open(date);
        writeToggle.setSelected(true);
        editor.requestFocus();
    }

    /**
     * Flushes the open entry, then swaps the editor over to {@code date}.
     * A failed save aborts the move, so the unsaved text stays on screen.
     */
    private void open(LocalDate date) {
        if (!reflectionEditor.openDate(date)) {
            datePicker.setValue(openDate);
            syncSelection();
            return;
        }
        openDate = date;
        dateHeader.setText(describe(date));
        datePicker.setValue(date);
        syncSelection();
    }

    /**
     * Persists the editor's text when it differs from what is stored.
     */
    private boolean flush() {
        return reflectionEditor.flush();
    }

    private void reloadEntriesAsync() {
        int generation = ++reloadGeneration;
        if (entries.isEmpty()) {
            entryCount.setText("Loading entries…");
        }
        CompletableFuture.supplyAsync(studyService::getAllDailyReflections, backgroundExecutor)
                .whenComplete((all, error) -> Platform.runLater(() -> {
                    if (generation != reloadGeneration) {
                        return;
                    }
                    if (error != null) {
                        Throwable cause = error.getCause() != null ? error.getCause() : error;
                        entryCount.setText("Unable to load entries: " + cause.getMessage());
                        return;
                    }
                    List<DailyReflection> loaded = all != null ? all : List.of();
                    entries.setAll(loaded);
                    entryCount.setText(loaded.size() == 1 ? "1 entry" : loaded.size() + " entries");
                    updateFeedPlaceholder();
                    syncSelection();
                }));
    }

    /** Swaps the right-hand pane between the day editor and the virtualized reading thread. */
    private void showFeed(boolean reading) {
        if (reading) {
            if (!flush()) {
                writeToggle.setSelected(true);
                return;
            }
            updateFeedPlaceholder();
            feedList.refresh();
        }
        feedList.setVisible(reading);
        feedList.setManaged(reading);
        editor.setVisible(!reading);
        editor.setManaged(!reading);
        wordCount.setVisible(!reading);
        if (reading) {
            scrollFeedToOpenDate();
        }
    }

    private void scrollFeedToOpenDate() {
        feedList.getSelectionModel().clearSelection();
        if (openDate == null) {
            return;
        }
        for (int i = 0; i < matches.size(); i++) {
            if (openDate.equals(matches.get(i).getDate())) {
                feedList.scrollTo(i);
                return;
            }
        }
    }

    private void updateFeedPlaceholder() {
        boolean searching = searchField.getText() != null && !searchField.getText().isBlank();
        feedPlaceholder.setText(searching
                ? "No entries match that search."
                : "Nothing written yet — switch to Write and start today's entry.");
    }

    /** Drops a markdown table skeleton in at the caret. */
    private void insertTable(int columns) {
        int caret = editor.getCaretPosition();
        editor.insertText(caret, Markdown.tableSkeleton(columns));
        editor.requestFocus();
    }

    /** Writes the open day to a single {@code .md} file the user picks. */
    private void exportEntry() {
        if (!flush()) return;
        String text = editor.getText() == null ? "" : editor.getText();
        if (text.isBlank()) {
            report("Nothing to export for this day", TaskStyleUtils.COLOR_MUTED);
            return;
        }

        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export reflection");
        chooser.setInitialFileName(openDate + ".md");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Markdown", "*.md"));
        File target = chooser.showSaveDialog(getScene() == null ? null : getScene().getWindow());
        if (target == null) {
            return;
        }
        Path destination = target.toPath();
        String payload = endWithNewline(text);
        LocalDate startedOnDate = openDate;
        report("Exporting…", TaskStyleUtils.COLOR_MUTED);
        CompletableFuture.runAsync(() -> {
            try {
                Files.writeString(destination, payload);
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }, backgroundExecutor).whenComplete((ignored, error) -> Platform.runLater(() -> {
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                String msg = "Export failed: " + cause.getMessage();
                reportExportOutcome(startedOnDate, msg, TaskStyleUtils.COLOR_DANGER, true);
            } else {
                String msg = "Exported to " + target.getName();
                reportExportOutcome(startedOnDate, msg, TaskStyleUtils.COLOR_SUCCESS, false);
            }
        }));
    }

    /**
     * Writes every entry the search currently shows into a folder, one
     * {@code YYYY-MM-DD.md} per day — an Obsidian vault of daily notes.
     */
    private void exportAll(MenuItem action) {
        if (!flush()) return;
        LocalDate startedOnDate = openDate;
        action.setDisable(true);
        resolveExportableEntries().whenComplete((exportable, error) -> Platform.runLater(() -> {
            action.setDisable(false);
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                reportExportOutcome(startedOnDate, "Export failed: " + cause.getMessage(),
                        TaskStyleUtils.COLOR_DANGER, true);
            } else if (exportable.isEmpty()) {
                if (!reflectionEditor.isDirty() && openDate.equals(startedOnDate)) {
                    report("No entries to export", TaskStyleUtils.COLOR_MUTED);
                }
            } else {
                chooseExportFolder(exportable);
            }
        }));
    }

    private void chooseExportFolder(List<DailyReflection> exportable) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Export " + exportable.size() + " reflections to folder");
        File folder = chooser.showDialog(getScene() == null ? null : getScene().getWindow());
        if (folder == null) {
            return;
        }

        List<String> clashes = new ArrayList<>();
        for (DailyReflection entry : exportable) {
            if (Files.exists(folder.toPath().resolve(entry.getDate() + ".md"))) {
                clashes.add(entry.getDate() + ".md");
            }
        }
        if (!clashes.isEmpty()) {
            if (modalManager != null) {
                String sample = String.join(", ", clashes.subList(0, Math.min(5, clashes.size())));
                if (clashes.size() > 5) {
                    sample += ", …";
                }
                modalManager.confirm(
                        "Overwrite existing notes?",
                        clashes.size() + " file(s) in " + folder.getName() + " will be overwritten: " + sample,
                        "Overwrite",
                        "btn-warning",
                        () -> exportAllToFolder(exportable, folder.toPath()));
                return;
            }
            if (!confirmOverwrite(clashes, folder)) {
                return;
            }
        }

        exportAllToFolder(exportable, folder.toPath());
    }

    /** Capture the filter on the FX thread before loading fresh persisted entries on a worker. */
    CompletableFuture<List<DailyReflection>> resolveExportableEntries() {
        String query = searchField.getText();
        return CompletableFuture.supplyAsync(() -> {
            List<DailyReflection> all = studyService.getAllDailyReflections();
            return all == null ? List.of() : all.stream()
                    .filter(entry -> matchesSearchQuery(entry, query))
                    .toList();
        }, backgroundExecutor);
    }

    void exportAllToFolder(List<DailyReflection> exportable, Path targetFolder) {
        LocalDate startedOnDate = openDate;
        if (!reflectionEditor.isDirty()) {
            report("Exporting " + exportable.size() + " entries…", TaskStyleUtils.COLOR_MUTED);
        }
        CompletableFuture.supplyAsync(() -> writeExportFiles(exportable, targetFolder), backgroundExecutor)
                .whenComplete((result, error) -> Platform.runLater(() -> {
                    if (error != null) {
                        Throwable cause = error.getCause() != null ? error.getCause() : error;
                        String msg = "Export failed: " + cause.getMessage();
                        reportExportOutcome(startedOnDate, msg, TaskStyleUtils.COLOR_DANGER, true);
                    } else if (result.errorMessage() != null) {
                        String msg = "Stopped after " + result.written() + " entries: " + result.errorMessage();
                        reportExportOutcome(startedOnDate, msg, TaskStyleUtils.COLOR_DANGER, true);
                    } else {
                        String folderName = targetFolder.getFileName() != null
                                ? targetFolder.getFileName().toString() : targetFolder.toString();
                        String msg = "Exported " + result.written() + " entries to " + folderName;
                        reportExportOutcome(startedOnDate, msg, TaskStyleUtils.COLOR_SUCCESS, false);
                    }
                }));
    }

    private void reportExportOutcome(LocalDate startedOnDate, String message, String color, boolean isError) {
        if (toastHost != null) {
            if (isError) {
                toastHost.error(message);
            } else {
                toastHost.success(message);
            }
        }
        if (!reflectionEditor.isDirty() && java.util.Objects.equals(openDate, startedOnDate)) {
            report(message, color);
        }
    }

    private record ExportResult(int written, String errorMessage) {
    }

    private static ExportResult writeExportFiles(List<DailyReflection> exportable, Path folder) {
        int written = 0;
        try {
            for (DailyReflection entry : exportable) {
                Path file = folder.resolve(entry.getDate() + ".md");
                String text = entry.getReflectionText() == null ? "" : entry.getReflectionText();
                Files.writeString(file, endWithNewline(text));
                written++;
            }
            return new ExportResult(written, null);
        } catch (IOException ex) {
            return new ExportResult(written, ex.getMessage());
        }
    }

    /** Export never silently replaces notes that are already in the folder. */
    private boolean confirmOverwrite(List<String> clashes, File folder) {
        String sample = String.join(", ", clashes.subList(0, Math.min(5, clashes.size())));
        if (clashes.size() > 5) {
            sample += ", …";
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                clashes.size() + " file(s) in " + folder.getName() + " will be overwritten: "
                        + sample + "\n\nContinue?",
                ButtonType.CANCEL, ButtonType.OK);
        confirm.initOwner(getScene() == null ? null : getScene().getWindow());
        confirm.setHeaderText(null);
        confirm.setTitle("Overwrite existing notes?");
        return confirm.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    /** Exported files end with exactly one newline, without touching the markdown. */
    private static String endWithNewline(String text) {
        return text.endsWith("\n") ? text : text + System.lineSeparator();
    }

    private void report(String message, String color) {
        reflectionEditor.report(message, color);
    }

    private void applyFilter(String query) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        matches.setPredicate(needle.isEmpty() ? null : entry -> matchesSearchQuery(entry, needle));
        updateFeedPlaceholder();
        syncSelection();
    }

    private static boolean matchesSearchQuery(DailyReflection entry, String query) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            return true;
        }
        String text = entry.getReflectionText();
        return (text != null && text.toLowerCase(Locale.ROOT).contains(needle))
                || entry.getDate().format(LIST_FORMAT).toLowerCase(Locale.ROOT).contains(needle);
    }

    /** Highlights the open day in the list without re-triggering navigation. */
    private void syncSelection() {
        for (DailyReflection entry : matches) {
            if (entry.getDate().equals(openDate)) {
                entryList.getSelectionModel().select(entry);
                return;
            }
        }
        entryList.getSelectionModel().clearSelection();
    }

    private String describe(LocalDate date) {
        return date.format(HEADER_FORMAT) + relativeSuffix(date);
    }

    private String relativeSuffix(LocalDate date) {
        LocalDate today = dateTimeService.getCurrentDate();
        if (date.equals(today)) return " · Today";
        if (date.equals(today.minusDays(1))) return " · Yesterday";
        return "";
    }

    private void onDateChanged(LocalDate newDate) {
        // Midnight rollover: keep "Today"/"Yesterday" labels honest.
        dateHeader.setText(describe(openDate));
        entryList.refresh();
        feedList.refresh();
    }

    @Override
    public void updateDisplay() {
        reloadEntriesAsync();
        if (!reflectionEditor.isDirty()) {
            open(openDate);
        }
    }

    @Override
    public boolean flushPendingChanges() {
        return flush();
    }

    @Override
    public void onNewAction() {
        goTo(dateTimeService.getCurrentDate());
    }

    @Override
    public void onSearchAction() {
        searchField.requestFocus();
        searchField.selectAll();
    }

    @Override
    public Node getView() {
        return this;
    }

    /** Virtualized native Markdown cell for Read mode; clicking the date jumps to Write mode. */
    private final class FeedCell extends ListCell<DailyReflection> {
        private final Hyperlink dateLink = new Hyperlink();
        private final MarkdownView markdownView = new MarkdownView(onOpenLink, true);
        private final VBox container = new VBox(6, dateLink, markdownView);
        private LocalDate currentDate;

        FeedCell() {
            dateLink.getStyleClass().add("md-date-link");
            TaskStyleUtils.fontBold(dateLink, 14);
            dateLink.setOnAction(e -> {
                if (currentDate != null) {
                    goTo(currentDate);
                }
            });
            container.getStyleClass().add("md-feed-entry");
            container.setMinWidth(0);
            container.prefWidthProperty().bind(feedList.widthProperty().subtract(28));
            setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        }

        @Override
        protected void updateItem(DailyReflection entry, boolean empty) {
            super.updateItem(entry, empty);
            if (empty || entry == null) {
                currentDate = null;
                setGraphic(null);
                return;
            }
            currentDate = entry.getDate();
            dateLink.setText(describe(entry.getDate()));
            markdownView.setMarkdown(entry.getReflectionText());
            setGraphic(container);
        }
    }

    /** Date line plus a one-line preview, reusing its nodes across cell recycling. */
    private final class EntryCell extends ListCell<DailyReflection> {
        private final Label date = new Label();
        private final Label preview = new Label();
        private final VBox box = new VBox(2, date, preview);

        EntryCell() {
            TaskStyleUtils.fontSemiBold(date, 12);
            TaskStyleUtils.fontNormal(preview, 11);
            preview.getStyleClass().add("cell-muted"); // stays readable when the row is selected
            box.setPadding(new Insets(4, 0, 4, 0));
        }

        @Override
        protected void updateItem(DailyReflection entry, boolean empty) {
            super.updateItem(entry, empty);
            if (empty || entry == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            date.setText(entry.getDate().format(LIST_FORMAT) + relativeSuffix(entry.getDate()));
            String text = Markdown.previewLine(entry.getReflectionText());
            preview.setText(text.length() > 70 ? text.substring(0, 70) + "…" : text);
            setText(null);
            setGraphic(box);
        }
    }
}
