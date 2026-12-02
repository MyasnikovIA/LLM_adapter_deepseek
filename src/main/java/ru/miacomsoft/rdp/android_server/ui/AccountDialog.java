package ru.miacomsoft.rdp.android_server.ui;

import ru.miacomsoft.rdp.android_server.config.Config;
import ru.miacomsoft.rdp.android_server.model.Account;
import ru.miacomsoft.rdp.android_server.service.BrowserLauncher;
import ru.miacomsoft.rdp.android_server.storage.AccountStorage;
import ru.miacomsoft.rdp.android_server.storage.ChannelStorage;
import ru.miacomsoft.rdp.android_server.util.PasswordGenerator;
import ru.miacomsoft.rdp.android_server.util.RussianNameGenerator;
import ru.miacomsoft.rdp.android_server.util.Translit;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionListener;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class AccountDialog extends JDialog {

    public static final String OUTLOOK_URL = "https://outlook.live.com/mail/";

    private final AccountStorage storage;
    private final ChannelStorage channelStorage;
    private final Account source;

    private Account result;
    private boolean saved = false;

    // --- основные поля ---
    private JTextField    nameField;
    private JTextField    emailField;
    private JTextField    passwordField;
    private JTextField    passwordExtraField;
    private JTextField    urlField;
    private JTextField    chromePathField;

    // --- расширения (per-account override) ---
    private JCheckBox     inheritExtensionCheck;
    private JTextArea     extensionDirArea;      // один путь = одна строка
    private JButton       extensionPickBtn;
    private JButton       extensionClearBtn;
    private JLabel        extensionHint;

    private JTextField    profileDirField;
    private JTextArea     commentArea;
    private JCheckBox     hiddenCheck;

    // --- жизненный цикл ---
    private JTextField    createdDateField;
    private JComboBox<String> channelCombo;
    private JTextField    startedUsedDateField;
    private JTextField    fullyUsedDateField;
    private JLabel        statusLabel;

    public AccountDialog(Window owner, Account source,
                         AccountStorage storage,
                         ChannelStorage channelStorage) {
        super(owner,
                source == null ? "Новый аккаунт" : "Редактирование аккаунта",
                ModalityType.APPLICATION_MODAL);
        this.storage        = storage;
        this.channelStorage = channelStorage;
        this.source         = source;

        buildUi();
        if (source != null) fill(source);
        else                initDefaults();

        pack();
        setSize(940, 920);
        setLocationRelativeTo(owner);
    }

    // ---------- UI ----------

    private void buildUi() {
        nameField          = new JTextField(30);
        emailField         = new JTextField(30);
        passwordField      = new JTextField(30);
        passwordExtraField = new JTextField(30);
        urlField           = new JTextField(30);
        chromePathField    = new JTextField(30);
        profileDirField    = new JTextField(30);

        // --- расширения ---
        inheritExtensionCheck = new JCheckBox("Использовать каталоги из настроек");
        inheritExtensionCheck.setToolTipText(
                "Если включено — для этого аккаунта будут использоваться все\n" +
                        "каталоги расширений из общих настроек (config.extensionDir).\n" +
                        "Если выключено и список пуст — расширения для этого\n" +
                        "аккаунта НЕ подключаются.\n" +
                        "Если выключено и есть пути — используются только они.");

        extensionDirArea = new JTextArea(4, 30);
        extensionDirArea.setLineWrap(false);
        extensionDirArea.setWrapStyleWord(false);
        extensionDirArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));

        extensionPickBtn = new JButton("Добавить…");
        extensionPickBtn.setMargin(new Insets(2, 8, 2, 8));
        extensionPickBtn.setToolTipText("Добавить каталог расширения в список");
        extensionPickBtn.addActionListener(e -> addExtensionDir());

        extensionClearBtn = new JButton("Очистить");
        extensionClearBtn.setMargin(new Insets(2, 8, 2, 8));
        extensionClearBtn.setToolTipText("Удалить все пути из списка");
        extensionClearBtn.addActionListener(e -> {
            extensionDirArea.setText("");
            updateExtensionFieldState();
        });

        extensionHint = new JLabel(" ");
        extensionHint.setFont(extensionHint.getFont().deriveFont(Font.ITALIC, 11f));
        extensionHint.setForeground(new Color(0x707070));

        inheritExtensionCheck.addActionListener(e -> updateExtensionFieldState());

        commentArea = new JTextArea(3, 30);
        commentArea.setLineWrap(true);
        commentArea.setWrapStyleWord(true);

        hiddenCheck = new JCheckBox("Скрыть из основного вида");

        createdDateField     = new JTextField(12);
        startedUsedDateField = new JTextField(12);
        fullyUsedDateField   = new JTextField(12);
        createdDateField.setToolTipText("YYYY-MM-DD");
        startedUsedDateField.setToolTipText("YYYY-MM-DD");
        fullyUsedDateField.setToolTipText("YYYY-MM-DD");
        statusLabel = new JLabel(" ");
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.BOLD));

        channelCombo = new JComboBox<>();
        refreshChannels();
        channelCombo.setEditable(false);

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(4, 4, 4, 4);
        g.anchor = GridBagConstraints.WEST;
        g.fill   = GridBagConstraints.HORIZONTAL;

        int row = 0;

        addRowWithButtons(form, g, row++, "Имя:", nameField,
                new NamedButton("🎲", e -> onGenerateName()),
                new NamedButton("Сгенерировать всё", e -> onGenerateAll()));

        addEmailRow(form, g, row++);

        addPasswordRow(form, g, row++, "Пароль почты:",           passwordField);
        addPasswordRow(form, g, row++, "Доп. пароль (DeepSeek):", passwordExtraField);

        addRow(form, g, row++, "URL:",               urlField);
        addRow(form, g, row++, "Путь к chrome.exe:", chromePathField);

        // --- расширения: чекбокс + textarea + кнопки + подсказка ---
        addExtensionRow(form, g, row++);

        addRow(form, g, row++, "Профиль (--user-data-dir):", profileDirField);

        // --- Комментарий ---
        g.gridx = 0; g.gridy = row;
        form.add(new JLabel("Комментарий:"), g);
        g.gridx = 1; g.gridy = row; g.weightx = 1;
        form.add(new JScrollPane(commentArea), g);
        row++;

        addRowWithToday(form, g, row++, "Дата создания:", createdDateField, false);

        JPanel channelPanel = new JPanel(new BorderLayout(4, 0));
        channelPanel.add(channelCombo, BorderLayout.CENTER);
        JButton addChannelBtn = new JButton("+ Добавить…");
        addChannelBtn.setMargin(new Insets(2, 6, 2, 6));
        addChannelBtn.addActionListener(e -> onAddChannel());
        channelPanel.add(addChannelBtn, BorderLayout.EAST);
        addRow(form, g, row++, "Канал:", channelPanel);

        addRowWithToday(form, g, row++, "Начал использоваться:", startedUsedDateField, false);
        addRowWithToday(form, g, row++, "Полностью использован:", fullyUsedDateField, true);

        g.gridx = 1; g.gridy = row++;
        form.add(hiddenCheck, g);

        g.gridx = 0; g.gridy = row;
        form.add(new JLabel("Статус:"), g);
        g.gridx = 1; g.gridy = row++;
        form.add(statusLabel, g);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton openBtn   = new JButton("Открыть браузер для настройки");
        JButton saveBtn   = new JButton("Сохранить");
        JButton cancelBtn = new JButton("Отмена");
        buttons.add(openBtn);
        buttons.add(Box.createHorizontalStrut(20));
        buttons.add(saveBtn);
        buttons.add(cancelBtn);

        openBtn.addActionListener(e -> onOpenBrowser());
        saveBtn.addActionListener(e -> onSave());
        cancelBtn.addActionListener(e -> dispose());

        emailField.addFocusListener(new FocusAdapter() {
            @Override public void focusLost(FocusEvent e) { autoFillProfile(); }
        });
        nameField.addFocusListener(new FocusAdapter() {
            @Override public void focusLost(FocusEvent e) { onNameLostFocus(); }
        });

        FocusAdapter recompute = new FocusAdapter() {
            @Override public void focusLost(FocusEvent e) { updateStatusLabel(); }
        };
        startedUsedDateField.addFocusListener(recompute);
        fullyUsedDateField.addFocusListener(recompute);

        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(null);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        root.add(scroll, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        setContentPane(root);

        updateStatusLabel();
    }

    // ---------- Строители строк ----------

    private void addRow(JPanel p, GridBagConstraints g, int row,
                        String label, JComponent field) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel(label), g);
        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(field, g);
    }

    private void addRowWithButtons(JPanel p, GridBagConstraints g, int row,
                                   String label, JTextField field,
                                   NamedButton... btns) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel(label), g);

        JPanel wrap = new JPanel(new BorderLayout(4, 0));
        wrap.add(field, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        for (NamedButton nb : btns) actions.add(nb.asJButton());
        wrap.add(actions, BorderLayout.EAST);

        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(wrap, g);
    }

    private void addEmailRow(JPanel p, GridBagConstraints g, int row) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel("Email:"), g);

        JPanel wrap = new JPanel(new BorderLayout(4, 0));
        wrap.add(emailField, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));

        JButton regen = new JButton("↻");
        regen.setToolTipText("Сгенерировать email из имени");
        regen.setMargin(new Insets(2, 6, 2, 6));
        regen.addActionListener(e -> regenerateEmail());
        actions.add(regen);

        JButton openOutlook = new JButton("Открыть Outlook");
        openOutlook.setToolTipText("Открыть " + OUTLOOK_URL + " в Chrome с текущим профилем");
        openOutlook.setMargin(new Insets(2, 6, 2, 6));
        openOutlook.addActionListener(e -> onOpenOutlook());
        actions.add(openOutlook);

        JButton copyUrl = new JButton("Копировать URL");
        copyUrl.setToolTipText("Скопировать " + OUTLOOK_URL + " в буфер обмена");
        copyUrl.setMargin(new Insets(2, 6, 2, 6));
        copyUrl.addActionListener(e -> copyToClipboard(OUTLOOK_URL));
        actions.add(copyUrl);

        wrap.add(actions, BorderLayout.EAST);
        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(wrap, g);
    }

    private void addPasswordRow(JPanel p, GridBagConstraints g, int row,
                                String label, JTextField field) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel(label), g);

        JPanel wrap = new JPanel(new BorderLayout(4, 0));
        wrap.add(field, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        JButton copy = new JButton("Копировать");
        copy.setMargin(new Insets(2, 6, 2, 6));
        copy.addActionListener(e -> copyToClipboard(field.getText()));
        actions.add(copy);

        JButton gen = new JButton("🎲");
        gen.setToolTipText("Сгенерировать новый сложный пароль");
        gen.setMargin(new Insets(2, 6, 2, 6));
        gen.addActionListener(e -> field.setText(PasswordGenerator.generate()));
        actions.add(gen);

        wrap.add(actions, BorderLayout.EAST);
        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(wrap, g);
    }

    /**
     * Строка «Расширения»:
     *   [x] Использовать каталоги из настроек
     *   [ textarea: один путь = одна строка ]
     *   [Добавить…] [Очистить]
     *   (подсказка: что означает текущий выбор)
     */
    private void addExtensionRow(JPanel p, GridBagConstraints g, int row) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel("Каталоги расширений:"), g);

        JPanel wrap = new JPanel(new BorderLayout(4, 0));

        JPanel inner = new JPanel(new BorderLayout(4, 0));
        JScrollPane areaScroll = new JScrollPane(extensionDirArea);
        areaScroll.setPreferredSize(new Dimension(400, 90));
        inner.add(areaScroll, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        actions.add(extensionPickBtn);
        actions.add(extensionClearBtn);
        inner.add(actions, BorderLayout.EAST);

        wrap.add(inner, BorderLayout.NORTH);
        wrap.add(inheritExtensionCheck, BorderLayout.CENTER);
        wrap.add(extensionHint, BorderLayout.SOUTH);

        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(wrap, g);
    }

    private void addRowWithToday(JPanel p, GridBagConstraints g, int row,
                                 String label, JTextField field, boolean withClear) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel(label), g);

        JPanel wrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        field.setPreferredSize(new Dimension(110, field.getPreferredSize().height));
        wrap.add(field);

        JButton today = new JButton("сегодня");
        today.setMargin(new Insets(2, 6, 2, 6));
        today.addActionListener(e -> {
            field.setText(LocalDate.now().toString());
            updateStatusLabel();
        });
        wrap.add(today);

        if (withClear) {
            JButton clear = new JButton("×");
            clear.setMargin(new Insets(2, 6, 2, 6));
            clear.addActionListener(e -> { field.setText(""); updateStatusLabel(); });
            wrap.add(clear);
        }

        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(wrap, g);
    }

    private void refreshChannels() {
        Object cur = channelCombo.getSelectedItem();
        channelCombo.removeAllItems();
        channelCombo.addItem("");
        for (String ch : channelStorage.getChannels()) channelCombo.addItem(ch);
        if (cur instanceof String && !((String) cur).isEmpty()) {
            channelCombo.setSelectedItem(cur);
        }
    }

    // ---------- Данные ----------

    private void initDefaults() {
        Config cfg = Config.get();
        Account a = new Account();
        a.createdDate = LocalDate.now().toString();
        a.channel     = "LAN";

        a.url = (cfg.getDeepseekUrl() == null || cfg.getDeepseekUrl().isEmpty())
                ? Account.DEFAULT_URL : cfg.getDeepseekUrl();

        String cfgChrome = cfg.getChromePath();
        a.chromePath = (cfgChrome == null || cfgChrome.isEmpty())
                ? Account.DEFAULT_CHROME : cfgChrome;

        a.extensionDir = null; // наследовать из настроек

        fill(a);
        nameField.requestFocusInWindow();
    }

    private void fill(Account a) {
        nameField.setText(nz(a.name));
        emailField.setText(nz(a.email));
        passwordField.setText(nz(a.password));
        passwordExtraField.setText(nz(a.passwordExtra));
        urlField.setText(a.url == null ? Account.DEFAULT_URL : a.url);

        String chrome = a.chromePath;
        if (chrome == null || chrome.isBlank()) {
            String cfgChrome = Config.get().getChromePath();
            chrome = (cfgChrome == null || cfgChrome.isEmpty())
                    ? Account.DEFAULT_CHROME : cfgChrome;
        }
        chromePathField.setText(chrome);

        // extensionDir:
        //   null      → наследовать, показываем каталоги из Config
        //   []        → без плагина, пустое поле
        //   [a,b,…]   → показываем по строке на каждый
        if (a.extensionDir == null) {
            inheritExtensionCheck.setSelected(true);
            List<String> cfgDirs = Config.get().getExtensionDirs();
            extensionDirArea.setText(joinLines(cfgDirs));
        } else {
            inheritExtensionCheck.setSelected(false);
            extensionDirArea.setText(joinLines(a.extensionDir));
        }
        updateExtensionFieldState();

        profileDirField.setText(nz(a.profileDir));
        commentArea.setText(nz(a.comment));
        hiddenCheck.setSelected(a.hidden);

        createdDateField.setText(nz(a.createdDate));
        if (a.channel != null && !a.channel.isEmpty()
                && !channelStorage.getChannels().contains(a.channel)) {
            try { channelStorage.add(a.channel); } catch (IOException ignored) {}
            refreshChannels();
        }
        channelCombo.setSelectedItem(a.channel == null ? "" : a.channel);
        startedUsedDateField.setText(nz(a.startedUsedDate));
        fullyUsedDateField.setText(nz(a.fullyUsedDate));
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String joinLines(List<String> dirs) {
        if (dirs == null || dirs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String d : dirs) {
            if (d == null) continue;
            String t = d.trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        return sb.toString();
    }

    /** Разбирает textarea построчно → список непустых путей (без дубликатов). */
    private static List<String> parseExtensionDirs(String text) {
        if (text == null || text.isBlank()) return Collections.emptyList();
        Set<String> set = new LinkedHashSet<>();
        for (String line : text.split("\\R")) {
            String t = line.trim();
            if (!t.isEmpty()) set.add(t);
        }
        return new ArrayList<>(set);
    }

    /**
     * Обновляет состояние textarea и подсказки в зависимости от чекбокса.
     */
    private void updateExtensionFieldState() {
        boolean inherit = inheritExtensionCheck.isSelected();
        extensionDirArea.setEnabled(!inherit);
        extensionPickBtn.setEnabled(!inherit);
        extensionClearBtn.setEnabled(!inherit);

        if (inherit) {
            List<String> cfgDirs = Config.get().getExtensionDirs();
            extensionDirArea.setText(joinLines(cfgDirs));
            extensionDirArea.setForeground(new Color(0x808080));
            String hint = (cfgDirs == null || cfgDirs.isEmpty())
                    ? "В настройках каталоги расширений не заданы — плагины не будут подключены."
                    : "Будут использоваться каталоги из настроек (" + cfgDirs.size() + "):";
            extensionHint.setText(hint);
        } else {
            extensionDirArea.setForeground(Color.BLACK);
            int count = parseExtensionDirs(extensionDirArea.getText()).size();
            if (count == 0) {
                extensionHint.setText("Список пуст — расширения для этого аккаунта НЕ будут подключены.");
            } else {
                extensionHint.setText("Будут использоваться указанные каталоги только для этого аккаунта ("
                        + count + ").");
            }
        }
    }

    private void autoFillProfile() {
        String email = emailField.getText().trim();
        if (email.isEmpty()) return;
        String current  = profileDirField.getText().trim();
        String expected = "C:\\ChromeForTesting\\Chrome_Profiles\\"
                + email.replaceAll("[^A-Za-z0-9._@\\-]", "_");
        if (current.isEmpty()
                || current.startsWith("C:\\ChromeForTesting\\Chrome_Profiles\\")) {
            profileDirField.setText(expected);
        }
    }

    // ---------- Генерация ----------

    private List<String> existingEmailsExceptThis() {
        List<String> list = new ArrayList<>();
        for (Account a : storage.getAccounts()) {
            if (source != null && a.id != null && a.id.equals(source.id)) continue;
            if (a.email != null && !a.email.isBlank()) list.add(a.email);
        }
        return list;
    }

    private void regenerateEmail() {
        String name = nameField.getText().trim();
        if (name.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Сначала введите Имя.",
                    "Нет имени", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        int year = suggestYear(name);
        String email = Translit.makeOutlookEmail(name, year, existingEmailsExceptThis());
        emailField.setText(email);
        autoFillProfile();
    }

    private int suggestYear(String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(19\\d{2}|20\\d{2}|2100)")
                .matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        return LocalDate.now().getYear();
    }

    private void onGenerateName() {
        String name = RussianNameGenerator.generate();
        nameField.setText(name);

        int year = suggestYear(name);
        emailField.setText(Translit.makeOutlookEmail(name, year, existingEmailsExceptThis()));

        autoFillProfile();

        passwordField.setText(PasswordGenerator.generate());
        passwordExtraField.setText(PasswordGenerator.generate());
    }

    private void onGenerateAll() {
        onGenerateName();
    }

    private void onNameLostFocus() {
        if (source != null) return;
        String name = nameField.getText().trim();
        if (name.isEmpty()) return;

        if (emailField.getText().trim().isEmpty()) {
            int year = suggestYear(name);
            emailField.setText(Translit.makeOutlookEmail(name, year, existingEmailsExceptThis()));
            autoFillProfile();
        }
        if (passwordField.getText().isEmpty()) {
            passwordField.setText(PasswordGenerator.generate());
        }
        if (passwordExtraField.getText().isEmpty()) {
            passwordExtraField.setText(PasswordGenerator.generate());
        }
    }

    // ---------- Действия ----------

    private void onAddChannel() {
        String s = JOptionPane.showInputDialog(this,
                "Название нового канала (например MOBILE_PETR):",
                "Добавить канал", JOptionPane.PLAIN_MESSAGE);
        if (s == null) return;
        s = s.trim();
        if (s.isEmpty()) return;
        if (channelStorage.getChannels().contains(s)) {
            channelCombo.setSelectedItem(s);
            return;
        }
        try {
            channelStorage.add(s);
            refreshChannels();
            channelCombo.setSelectedItem(s);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Не удалось сохранить channels.json:\n" + ex.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void onOpenBrowser() {
        autoFillProfile();
        Account a = collect();
        try {
            BrowserLauncher.launchForSetup(a);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Не удалось открыть Chrome:\n" + ex.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void onOpenOutlook() {
        autoFillProfile();
        Account a = collect();
        try {
            BrowserLauncher.openUrl(a, OUTLOOK_URL);
        } catch (IOException ex) {
            try {
                if (Desktop.isDesktopSupported()
                        && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(URI.create(OUTLOOK_URL));
                } else {
                    throw ex;
                }
            } catch (Exception ex2) {
                JOptionPane.showMessageDialog(this,
                        "Не удалось открыть Outlook:\n" + ex.getMessage(),
                        "Ошибка", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void copyToClipboard(String s) {
        if (s == null || s.isEmpty()) return;
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(s), null);
    }

    private void onSave() {
        if (nameField.getText().trim().isEmpty()
                && emailField.getText().trim().isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Заполните хотя бы Имя или Email.",
                    "Проверка", JOptionPane.WARNING_MESSAGE);
            return;
        }
        result = collect();
        saved  = true;
        dispose();
    }

    public boolean isSaved()   { return saved; }
    public Account getResult() { return result; }

    // ---------- Сборка модели ----------

    private Account collect() {
        Account a = (source != null) ? source : new Account();
        a.name          = nameField.getText().trim();
        a.email         = emailField.getText().trim();
        a.password      = passwordField.getText();
        a.passwordExtra = passwordExtraField.getText();
        a.url           = urlField.getText().trim();
        a.chromePath    = chromePathField.getText().trim();
        a.profileDir    = profileDirField.getText().trim();
        a.comment       = commentArea.getText().trim();
        a.hidden        = hiddenCheck.isSelected();

        // extensionDir:
        //   чекбокс включён → null (наследовать из Config);
        //   чекбокс выключен + пусто → [] (без плагина);
        //   чекбокс выключен + заполнено → [пути…].
        if (inheritExtensionCheck.isSelected()) {
            a.extensionDir = null;
        } else {
            List<String> dirs = parseExtensionDirs(extensionDirArea.getText());
            a.extensionDir = dirs; // может быть пустой список — это ок
        }

        a.createdDate     = blankToNull(createdDateField.getText());
        a.startedUsedDate = blankToNull(startedUsedDateField.getText());
        a.fullyUsedDate   = blankToNull(fullyUsedDateField.getText());
        Object ch = channelCombo.getSelectedItem();
        a.channel = (ch == null) ? null : ch.toString().trim();

        if (a.fullyUsedDate != null
                && (a.startedUsedDate == null || a.startedUsedDate.isBlank())) {
            a.startedUsedDate = (a.createdDate != null && !a.createdDate.isBlank())
                    ? a.createdDate : LocalDate.now().toString();
        }

        a.createdDate     = validateIsoOrNull(a.createdDate);
        a.startedUsedDate = validateIsoOrNull(a.startedUsedDate);
        a.fullyUsedDate   = validateIsoOrNull(a.fullyUsedDate);
        return a;
    }

    /**
     * Добавляет выбранный каталог в КОНЕЦ списка (несколько каталогов).
     * Если такой путь уже есть — не дублирует.
     */
    private void addExtensionDir() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Выберите каталог расширения (можно несколько)");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setAcceptAllFileFilterUsed(false);

        List<String> current = parseExtensionDirs(extensionDirArea.getText());
        if (!current.isEmpty()) {
            File last = new File(current.get(current.size() - 1));
            if (last.isDirectory()) {
                fc.setCurrentDirectory(last);
            } else if (last.getParentFile() != null && last.getParentFile().isDirectory()) {
                fc.setCurrentDirectory(last.getParentFile());
            }
        } else {
            List<String> cfgDirs = Config.get().getExtensionDirs();
            if (cfgDirs != null && !cfgDirs.isEmpty()) {
                File f = new File(cfgDirs.get(0));
                if (f.isDirectory()) fc.setCurrentDirectory(f);
            }
        }

        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File sel = fc.getSelectedFile();
            if (sel == null) return;
            String path = sel.getAbsolutePath();

            if (!new File(sel, "manifest.json").isFile()) {
                int r = JOptionPane.showConfirmDialog(this,
                        "В выбранном каталоге нет manifest.json.\n" +
                                "Проверьте, что это корень распакованного расширения:\n" + sel +
                                "\n\nВсё равно добавить?",
                        "Возможно, не тот каталог",
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (r != JOptionPane.YES_OPTION) return;
            }

            if (current.contains(path)) {
                return; // уже есть — ничего не делаем
            }
            current.add(path);
            extensionDirArea.setText(joinLines(current));
            updateExtensionFieldState();
        }
    }

    private static String blankToNull(String s) {
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    private static String validateIsoOrNull(String s) {
        if (s == null) return null;
        try { LocalDate.parse(s); return s; }
        catch (Exception ex) {
            JOptionPane.showMessageDialog(null,
                    "Дата \"" + s + "\" не в формате YYYY-MM-DD — оставлено как есть.",
                    "Формат даты", JOptionPane.WARNING_MESSAGE);
            return s;
        }
    }

    private void updateStatusLabel() {
        String started = startedUsedDateField.getText().trim();
        String fully   = fullyUsedDateField.getText().trim();
        String status; Color color;
        if (!fully.isEmpty()) {
            status = "Исчерпан — годится только для блиц-вопросов";
            color  = new Color(0xB00020);
        } else if (!started.isEmpty()) {
            status = "Активен"; color = new Color(0x207020);
        } else {
            status = "Не использован"; color = new Color(0x404040);
        }
        statusLabel.setText(status);
        statusLabel.setForeground(color);
    }

    private static class NamedButton {
        final String text;
        final ActionListener action;
        NamedButton(String text, ActionListener action) {
            this.text = text; this.action = action;
        }
        JButton asJButton() {
            JButton b = new JButton(text);
            b.setMargin(new Insets(2, 8, 2, 8));
            b.addActionListener(action);
            return b;
        }
    }
}