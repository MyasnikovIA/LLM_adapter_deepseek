package ru.miacomsoft.rdp.android_server.ui;

import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.blitz.BlitzAccountManager;
import ru.miacomsoft.rdp.android_server.bridge.TabRegistry;
import ru.miacomsoft.rdp.android_server.config.Config;
import ru.miacomsoft.rdp.android_server.model.Account;
import ru.miacomsoft.rdp.android_server.server.PluginRegistry;
import ru.miacomsoft.rdp.android_server.service.BrowserLauncher;
import ru.miacomsoft.rdp.android_server.storage.AccountStorage;
import ru.miacomsoft.rdp.android_server.storage.ChannelStorage;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public class MainFrame extends JFrame {

    private static final String STATUS_ALL    = "Все";
    private static final String STATUS_USABLE = "Только рабочие (не исп.+активен)";
    private static final String STATUS_UNUSED = "Не использован";
    private static final String STATUS_ACTIVE = "Активен";
    private static final String STATUS_USEDUP = "Исчерпан";

    private final AccountStorage storage;
    private final ChannelStorage channelStorage;

    private final AccountsTableModel tableModel = new AccountsTableModel();
    private final JTable table = new JTable(tableModel);

    // ===== Фильтры =====
    private JTextField       searchField;
    private JComboBox<String> statusFilter;
    private JComboBox<String> channelFilter;
    private JCheckBox         showHiddenCheck;
    private JTextField        createdFromField, createdToField;
    private JTextField        startedFromField, startedToField;
    private JTextField        usedUpFromField,  usedUpToField;

    private final JLabel statusLabel = new JLabel(" ");

    // ===== Обновление счётчиков (плагин + ollama-bridge) =====
    private Timer pluginTimer;

    public MainFrame(AccountStorage storage, ChannelStorage channelStorage) {
        super("DeepSeek Accounts Launcher");
        this.storage        = storage;
        this.channelStorage = channelStorage;

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1350, 740);
        setLocationRelativeTo(null);

        // ================== ПАНЕЛЬ ФИЛЬТРОВ ==================
        JPanel filterRoot = new JPanel(new BorderLayout());

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));

        searchField = new JTextField(20);
        searchField.setToolTipText("Поиск по имени / email / каналу / комментарию (Ctrl+F)");
        attachLiveReload(searchField);

        statusFilter = new JComboBox<>(new String[]{
                STATUS_ALL, STATUS_USABLE, STATUS_UNUSED, STATUS_ACTIVE, STATUS_USEDUP
        });
        statusFilter.addActionListener(e -> reloadView());

        channelFilter = new JComboBox<>();
        refreshChannelFilter();
        channelFilter.addActionListener(e -> reloadView());

        showHiddenCheck = new JCheckBox("Показывать скрытые", false);
        showHiddenCheck.addActionListener(e -> reloadView());

        JButton resetBtn = new JButton("Сбросить фильтры");
        resetBtn.addActionListener(e -> resetFilters());

        row1.add(new JLabel("Поиск:"));
        row1.add(searchField);
        row1.add(Box.createHorizontalStrut(8));
        row1.add(new JLabel("Статус:"));
        row1.add(statusFilter);
        row1.add(Box.createHorizontalStrut(8));
        row1.add(new JLabel("Канал:"));
        row1.add(channelFilter);
        row1.add(Box.createHorizontalStrut(8));
        row1.add(showHiddenCheck);
        row1.add(Box.createHorizontalStrut(8));
        row1.add(resetBtn);

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));

        createdFromField = dateField();
        createdToField   = dateField();
        startedFromField = dateField();
        startedToField   = dateField();
        usedUpFromField  = dateField();
        usedUpToField    = dateField();

        addDateRange(row2, "Создан:",   createdFromField, createdToField);
        row2.add(Box.createHorizontalStrut(14));
        addDateRange(row2, "Начал:",    startedFromField, startedToField);
        row2.add(Box.createHorizontalStrut(14));
        addDateRange(row2, "Исчерпан:", usedUpFromField,  usedUpToField);

        filterRoot.add(row1, BorderLayout.NORTH);
        filterRoot.add(row2, BorderLayout.CENTER);

        JPanel topButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        JButton addBtn  = new JButton("Добавить");
        JButton editBtn = new JButton("Изменить");
        JButton delBtn  = new JButton("Удалить");
        JButton saveBtn = new JButton("Сохранить");
        // НОВОЕ: кнопка настроек
        JButton settingsBtn = new JButton("⚙ Настройки");
        settingsBtn.setToolTipText("Каталог расширения, путь к Chrome for Testing, URL и т.д.");
        topButtons.add(addBtn);
        topButtons.add(editBtn);
        topButtons.add(delBtn);
        topButtons.add(saveBtn);
        topButtons.add(Box.createHorizontalStrut(12));
        topButtons.add(settingsBtn);

        JPanel top = new JPanel(new BorderLayout());
        top.add(filterRoot, BorderLayout.CENTER);
        top.add(topButtons, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);

        // ================== ТАБЛИЦА ==================
        table.setRowHeight(24);
        table.setAutoCreateRowSorter(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setDefaultRenderer(Object.class, new AccountCellRenderer());
        setupColumnWidths();
        add(new JScrollPane(table), BorderLayout.CENTER);

        // ================== НИЖНЯЯ ПАНЕЛЬ ==================
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        JButton launchBtn    = new JButton("Запустить");
        JButton hideBtn      = new JButton("Скрыть / Показать");
        JButton markUsedBtn  = new JButton("Пометить использованным");
        JButton markStartBtn = new JButton("Пометить началом");
        JButton markDoneBtn  = new JButton("Пометить исчерпанным");
        bottom.add(launchBtn);
        bottom.add(hideBtn);
        bottom.add(markUsedBtn);
        bottom.add(markStartBtn);
        bottom.add(markDoneBtn);

        // ---- BLITZ-кнопки ----
        bottom.add(Box.createHorizontalStrut(20));
        JButton blitzStartBtn = new JButton("Блиц ▶");
        blitzStartBtn.setToolTipText("Запустить первый блиц-аккаунт (вручную)");
        JButton blitzNextBtn  = new JButton("Блиц ▶▶");
        blitzNextBtn.setToolTipText("Перейти к следующему блиц-аккаунту");
        JButton blitzStopBtn  = new JButton("Блиц ■");
        blitzStopBtn.setToolTipText("Остановить блиц-менеджер (закрыть текущую вкладку)");
        blitzStartBtn.setMargin(new Insets(2, 6, 2, 6));
        blitzNextBtn.setMargin(new Insets(2, 6, 2, 6));
        blitzStopBtn.setMargin(new Insets(2, 6, 2, 6));
        bottom.add(blitzStartBtn);
        bottom.add(blitzNextBtn);
        bottom.add(blitzStopBtn);

        bottom.add(Box.createHorizontalStrut(20));
        bottom.add(statusLabel);
        add(bottom, BorderLayout.SOUTH);

        // ================== СЛУШАТЕЛИ ==================
        addBtn.addActionListener(e  -> onAdd());
        editBtn.addActionListener(e -> onEdit());
        delBtn.addActionListener(e  -> onDelete());
        saveBtn.addActionListener(e -> saveSafe());

        // НОВОЕ: открытие настроек
        settingsBtn.addActionListener(e -> onSettings());

        launchBtn.addActionListener(e    -> onLaunch());
        hideBtn.addActionListener(e      -> onToggleHidden());
        markUsedBtn.addActionListener(e  -> onMarkUsed());
        markStartBtn.addActionListener(e -> onMarkStarted());
        markDoneBtn.addActionListener(e  -> onMarkFullyUsed());

        // ---- BLITZ-обработчики ----
        blitzStartBtn.addActionListener(e -> {
            BlitzAccountManager.start();
            updateStatus();
        });
        blitzNextBtn.addActionListener(e -> {
            BlitzAccountManager.next();
            updateStatus();
        });
        blitzStopBtn.addActionListener(e -> {
            BlitzAccountManager.stop();
            updateStatus();
        });

        // Двойной клик = Запустить
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    onLaunch();
                }
            }
        });

        // Контекстное меню
        JPopupMenu popup = new JPopupMenu();
        JMenuItem miLaunch    = new JMenuItem("Запустить");
        JMenuItem miEdit      = new JMenuItem("Изменить");
        JMenuItem miMarkUsed  = new JMenuItem("Пометить использованным");
        JMenuItem miMarkStart = new JMenuItem("Пометить началом");
        JMenuItem miMarkDone  = new JMenuItem("Пометить исчерпанным");
        JMenuItem miUnDone    = new JMenuItem("Снять метку 'исчерпан'");
        JMenuItem miToggle    = new JMenuItem("Скрыть / Показать");
        JMenuItem miDelete    = new JMenuItem("Удалить");
        miLaunch.addActionListener(e    -> onLaunch());
        miEdit.addActionListener(e      -> onEdit());
        miMarkUsed.addActionListener(e  -> onMarkUsed());
        miMarkStart.addActionListener(e -> onMarkStarted());
        miMarkDone.addActionListener(e  -> onMarkFullyUsed());
        miUnDone.addActionListener(e    -> onUnmarkFullyUsed());
        miToggle.addActionListener(e    -> onToggleHidden());
        miDelete.addActionListener(e    -> onDelete());
        popup.add(miLaunch);
        popup.add(miEdit);
        popup.add(miMarkUsed);
        popup.add(miMarkStart);
        popup.add(miMarkDone);
        popup.add(miUnDone);
        popup.addSeparator();
        popup.add(miToggle);
        popup.add(miDelete);
        table.setComponentPopupMenu(popup);

        installShortcuts();

        reloadView();

        pluginTimer = new Timer(3000, e -> updateStatus());
        pluginTimer.setRepeats(true);
        pluginTimer.start();
    }

    // ================== НАСТРОЙКИ ==================

    /**
     * Открывает диалог настроек. После сохранения:
     *   • Config уже обновлён и записан в config.json (внутри SettingsDialog);
     *   • перезапускать приложение не нужно для extensionDir / chromePath —
     *     они подхватываются при СЛЕДУЮЩЕМ запуске браузера
     *     (BrowserLauncher/ChromeLauncher передают флаги при каждом spawn).
     *   • обновляем statusLabel, чтобы было видно актуальное состояние.
     */
    private void onSettings() {
        SettingsDialog dlg = new SettingsDialog(this);
        dlg.setVisible(true);
        if (dlg.isSaved()) {
            // показать в статус-баре, что настройки применены
            String ext = Config.get().getExtensionDir();
            String chrome = Config.get().getChromePath();
            StringBuilder msg = new StringBuilder("Настройки сохранены");
            if (!ext.isEmpty()) msg.append(" | extension=").append(ext);
            if (!chrome.isEmpty()) msg.append(" | chrome=").append(chrome);
            statusLabel.setText(msg.toString());
        }
    }

    // ================== ФИЛЬТРЫ ==================

    private JTextField dateField() {
        JTextField f = new JTextField(9);
        f.setToolTipText("YYYY-MM-DD (пустое = без ограничения)");
        attachLiveReload(f);
        return f;
    }

    private void attachLiveReload(JTextField f) {
        f.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { reloadView(); }
            public void removeUpdate(DocumentEvent e)  { reloadView(); }
            public void changedUpdate(DocumentEvent e) { reloadView(); }
        });
    }

    private void addDateRange(JPanel p, String label, JTextField from, JTextField to) {
        p.add(new JLabel(label));
        p.add(new JLabel("от"));
        p.add(from);
        p.add(new JLabel("до"));
        p.add(to);
    }

    private void resetFilters() {
        searchField.setText("");
        statusFilter.setSelectedIndex(0);
        if (channelFilter.getItemCount() > 0) channelFilter.setSelectedIndex(0);
        showHiddenCheck.setSelected(false);
        createdFromField.setText(""); createdToField.setText("");
        startedFromField.setText(""); startedToField.setText("");
        usedUpFromField.setText("");  usedUpToField.setText("");
        reloadView();
    }

    private void installShortcuts() {
        JRootPane rp = getRootPane();
        InputMap im   = rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am  = rp.getActionMap();

        im.put(KeyStroke.getKeyStroke("control F"), "focusSearch");
        am.put("focusSearch", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                searchField.requestFocusInWindow();
                searchField.selectAll();
            }
        });

        im.put(KeyStroke.getKeyStroke("ESCAPE"), "clearSearch");
        am.put("clearSearch", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                if (!searchField.getText().isEmpty()) searchField.setText("");
            }
        });

        // НОВОЕ: Ctrl+, — открыть настройки
        im.put(KeyStroke.getKeyStroke("control COMMA"), "openSettings");
        am.put("openSettings", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                onSettings();
            }
        });
    }

    private List<Account> filteredAccounts() {
        String search       = searchField.getText().trim().toLowerCase();
        String statusSel    = (String) statusFilter.getSelectedItem();
        String channelSel   = (String) channelFilter.getSelectedItem();
        boolean showHidden  = showHiddenCheck.isSelected();

        LocalDate createdFrom = parseDate(createdFromField);
        LocalDate createdTo   = parseDate(createdToField);
        LocalDate startedFrom = parseDate(startedFromField);
        LocalDate startedTo   = parseDate(startedToField);
        LocalDate usedUpFrom  = parseDate(usedUpFromField);
        LocalDate usedUpTo    = parseDate(usedUpToField);

        String wantStatus = null;
        boolean onlyUsable = false;
        if (STATUS_UNUSED.equals(statusSel)) wantStatus = "unused";
        if (STATUS_ACTIVE.equals(statusSel)) wantStatus = "active";
        if (STATUS_USEDUP.equals(statusSel)) wantStatus = "used_up";
        if (STATUS_USABLE.equals(statusSel)) onlyUsable = true;

        List<Account> out = new ArrayList<>();
        for (Account a : storage.getAccounts()) {
            if (!showHidden && a.hidden) continue;

            if (onlyUsable) {
                if ("used_up".equals(a.status())) continue;
            } else if (wantStatus != null && !wantStatus.equals(a.status())) {
                continue;
            }

            if (channelSel != null && !"Все каналы".equals(channelSel)) {
                if (!channelSel.equals(a.channel)) continue;
            }

            if (!search.isEmpty() && !matchesSearch(a, search)) continue;

            if (!inDateRange(a.createdDate,     createdFrom, createdTo)) continue;
            if (!inDateRange(a.startedUsedDate, startedFrom, startedTo)) continue;
            if (!inDateRange(a.fullyUsedDate,   usedUpFrom,  usedUpTo))  continue;

            out.add(a);
        }
        return out;
    }

    private static boolean matchesSearch(Account a, String q) {
        if (contains(a.name,    q)) return true;
        if (contains(a.email,   q)) return true;
        if (contains(a.comment, q)) return true;
        if (contains(a.channel, q)) return true;
        return false;
    }

    private static boolean contains(String s, String q) {
        return s != null && s.toLowerCase().contains(q);
    }

    private static LocalDate parseDate(JTextField f) {
        if (f == null) return null;
        String t = f.getText().trim();
        if (t.isEmpty()) return null;
        try { return LocalDate.parse(t); }
        catch (Exception ex) { return null; }
    }

    private static boolean inDateRange(String value, LocalDate from, LocalDate to) {
        if (from == null && to == null) return true;
        if (value == null || value.isBlank()) return false;
        LocalDate d;
        try { d = LocalDate.parse(value); }
        catch (Exception ex) { return false; }
        if (from != null && d.isBefore(from)) return false;
        if (to   != null && d.isAfter(to))    return false;
        return true;
    }

    private void refreshChannelFilter() {
        Object cur = channelFilter.getSelectedItem();
        channelFilter.removeAllItems();
        channelFilter.addItem("Все каналы");
        for (String ch : channelStorage.getChannels()) channelFilter.addItem(ch);
        if (cur instanceof String && !((String) cur).equals("Все каналы")) {
            channelFilter.setSelectedItem(cur);
        }
    }

    // ================== ОБНОВЛЕНИЕ ТАБЛИЦЫ ==================

    private void reloadView() {
        tableModel.setRows(filteredAccounts());
        updateStatus();
    }

    /** Строка «Показано … | плагин: N | ollama-bridge: M | блиц: …». */
    private void updateStatus() {
        int total  = storage.getAccounts().size();
        int shown  = tableModel.getRowCount();
        int unused = 0, active = 0, usedUp = 0;
        for (Account a : storage.getAccounts()) {
            switch (a.status()) {
                case "active":  active++;  break;
                case "used_up": usedUp++;  break;
                default:        unused++;
            }
        }

        int pluginTabs = PluginRegistry.snapshot().size();
        int ollamaTabs = TabRegistry.snapshotActive().size();

        // ---- BLITZ-статус ----
        Account blitzCur = BlitzAccountManager.current();
        String blitzCurStr = blitzCur == null ? "—" : blitzCur.email;
        int blitzPending = BlitzAccountManager.pendingList().size();

        statusLabel.setText(String.format(
                "Показано: %d из %d | не исп.: %d | активных: %d | исчерпано: %d"
                        + " | плагин: %d | ollama-bridge: %d"
                        + " | блиц: %s (осталось %d)",
                shown, total, unused, active, usedUp,
                pluginTabs, ollamaTabs,
                blitzCurStr, blitzPending));
    }

    private Account selectedAccount() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0) {
            JOptionPane.showMessageDialog(this,
                    "Сначала выберите строку в таблице.",
                    "Нет выбора", JOptionPane.INFORMATION_MESSAGE);
            return null;
        }
        return tableModel.get(table.convertRowIndexToModel(viewRow));
    }

    // ================== ДЕЙСТВИЯ ==================

    private void onLaunch() {
        Account a = selectedAccount();
        if (a == null) return;
        try {
            BrowserLauncher.launch(a);
            statusLabel.setText("Запущено: " + a.email);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Ошибка запуска Chrome:\n" + ex.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void onToggleHidden() {
        Account a = selectedAccount();
        if (a == null) return;
        a.hidden = !a.hidden;
        saveSafe();
        broadcastAccountUpdated(a, "ui-toggle-hidden");
        reloadView();
    }

    private void onMarkUsed() {
        Account a = selectedAccount();
        if (a == null) return;
        a.markUsed(LocalDate.now().toString());
        saveSafe();
        broadcastAccountUpdated(a, "ui-mark-used");
        reloadView();
        statusLabel.setText("Отмечено использование: " + a.email);
    }

    private void onMarkStarted() {
        Account a = selectedAccount();
        if (a == null) return;
        a.startedUsedDate = LocalDate.now().toString();
        saveSafe();
        broadcastAccountUpdated(a, "ui-mark-started");
        reloadView();
        statusLabel.setText("Начало использования: " + a.email);
    }

    private void onMarkFullyUsed() {
        Account a = selectedAccount();
        if (a == null) return;
        String d = LocalDate.now().toString();
        a.fullyUsedDate = d;
        if (a.startedUsedDate == null || a.startedUsedDate.isBlank()) {
            a.startedUsedDate = (a.createdDate != null && !a.createdDate.isBlank())
                    ? a.createdDate : d;
        }
        saveSafe();
        broadcastAccountUpdated(a, "ui-mark-fully-used");
        reloadView();
        statusLabel.setText("Помечен исчерпанным: " + a.email);
    }

    private void onUnmarkFullyUsed() {
        Account a = selectedAccount();
        if (a == null) return;
        a.fullyUsedDate = null;
        saveSafe();
        broadcastAccountUpdated(a, "ui-unmark-fully-used");
        reloadView();
        statusLabel.setText("Снята метка 'исчерпан': " + a.email);
    }

    private void onAdd() {
        AccountDialog dlg = new AccountDialog(this, null, storage, channelStorage);
        dlg.setVisible(true);
        refreshChannelFilter();
        if (dlg.isSaved() && dlg.getResult() != null) {
            Account created = dlg.getResult();
            storage.add(created);
            saveSafe();
            broadcastAccountUpdated(created, "ui-add");
            reloadView();
        }
    }

    private void onEdit() {
        Account a = selectedAccount();
        if (a == null) return;
        AccountDialog dlg = new AccountDialog(this, a, storage, channelStorage);
        dlg.setVisible(true);
        refreshChannelFilter();
        if (dlg.isSaved() && dlg.getResult() != null) {
            saveSafe();
            broadcastAccountUpdated(a, "ui-edit");
            reloadView();
        }
    }

    private void onDelete() {
        Account a = selectedAccount();
        if (a == null) return;
        int r = JOptionPane.showConfirmDialog(this,
                "Удалить запись \"" + a + "\"?\n(действие необратимо)",
                "Подтверждение", JOptionPane.YES_NO_OPTION);
        if (r != JOptionPane.YES_OPTION) return;
        storage.remove(a);
        saveSafe();
        JSONObject evt = new JSONObject();
        evt.put("type", "account-deleted");
        evt.put("accountId", a.id);
        evt.put("reason", "ui-delete");
        PluginRegistry.broadcast(evt.toString());
        reloadView();
    }

    private void saveSafe() {
        try {
            storage.save();
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Не удалось сохранить accounts.json:\n" + ex.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void broadcastAccountUpdated(Account a, String reason) {
        if (a == null) return;
        try {
            JSONObject evt = new JSONObject();
            evt.put("type", "account-updated");
            evt.put("accountId", a.id);
            evt.put("hidden", a.hidden);
            evt.put("status", a.status());
            evt.put("fullyUsedDate",   a.fullyUsedDate   == null ? JSONObject.NULL : a.fullyUsedDate);
            evt.put("startedUsedDate", a.startedUsedDate == null ? JSONObject.NULL : a.startedUsedDate);
            evt.put("channel", a.channel == null ? JSONObject.NULL : a.channel);
            evt.put("reason", reason == null ? "" : reason);
            PluginRegistry.broadcast(evt.toString());
        } catch (Exception ignored) {}
    }

    // ================== КОЛОНКИ И МОДЕЛЬ ==================

    private void setupColumnWidths() {
        int[] widths = {150, 230, 110, 100, 100, 100, 130, 230, 60};
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) {
            TableColumn c = table.getColumnModel().getColumn(i);
            c.setPreferredWidth(widths[i]);
        }
    }

    private static class AccountsTableModel extends AbstractTableModel {
        private final String[] cols = {
                "Имя", "Email", "Канал", "Создан", "Начал",
                "Исчерпан", "Статус", "Комментарий", "Скрыт"
        };
        private List<Account> rows = new ArrayList<>();

        void setRows(List<Account> rows) {
            this.rows = rows != null ? rows : new ArrayList<>();
            fireTableDataChanged();
        }

        Account get(int modelRow) { return rows.get(modelRow); }

        @Override public int getRowCount()    { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        @Override public Object getValueAt(int r, int c) {
            Account a = rows.get(r);
            switch (c) {
                case 0: return a.name;
                case 1: return a.email;
                case 2: return a.channel;
                case 3: return a.createdDate;
                case 4: return a.startedUsedDate;
                case 5: return a.fullyUsedDate;
                case 6: return a.statusLabel();
                case 7: return a.comment;
                case 8: return a.hidden ? "✔" : "";
                default: return "";
            }
        }
    }

    private class AccountCellRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object v,
                                                       boolean sel, boolean foc,
                                                       int row, int col) {
            Component c = super.getTableCellRendererComponent(t, v, sel, foc, row, col);
            int modelRow = t.convertRowIndexToModel(row);
            Account a = tableModel.get(modelRow);

            if (!sel) {
                if (a.hidden) {
                    c.setForeground(Color.GRAY);
                    c.setFont(c.getFont().deriveFont(Font.ITALIC));
                } else {
                    c.setForeground(t.getForeground());
                    c.setFont(c.getFont().deriveFont(Font.PLAIN));
                }
            }

            if (col == 6) {
                switch (a.status()) {
                    case "used_up": setForeground(new Color(0xB00020)); break;
                    case "active":  setForeground(new Color(0x207020)); break;
                    default:        setForeground(new Color(0x606060));
                }
            }
            return c;
        }
    }
}