package ru.miacomsoft.rdp.android_server.ui;

import ru.miacomsoft.rdp.android_server.config.Config;

import javax.swing.*;
import javax.swing.filechooser.FileFilter;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Диалог настроек приложения.
 *
 * ИЗМЕНЕНИЕ (поддержка нескольких расширений):
 *   Поле «Каталоги расширений» теперь многострочное (textarea):
 *   один путь = одна строка. Кнопки:
 *     • «Добавить…» — добавить каталог в конец списка (с проверкой manifest.json);
 *     • «Очистить»  — удалить все пути.
 *
 *   Сохраняется через Config.setExtensionDirs(List<String>).
 *   При сохранении каждый путь проверяется на существование (все должны
 *   быть валидными каталогами, иначе — ошибка).
 *
 *   Обратная совместимость: старые config.json с одиночной строкой
 *   "extensionDir": "C:/ext" читаются корректно (Config превращает в [C:/ext]).
 */
public class SettingsDialog extends JDialog {

    private final Config cfg;

    // поля
    private JTextArea  extensionDirsArea;
    private JButton    extensionAddBtn;
    private JButton    extensionClearBtn;
    private JTextField chromePathWindowsField;
    private JTextField chromePathLinuxField;
    private JTextField deepseekUrlField;
    private JTextField modelNameField;
    private JTextField mailClientUrlField;
    private JTextField mailAdminUrlField;
    private JCheckBox  hideAddressBarCheck;
    private JCheckBox  debugCheck;
    private JCheckBox  autoLaunchBrowsersCheck;

    private JLabel     configFileLabel;

    private boolean saved = false;

    public SettingsDialog(Window owner) {
        super(owner, "Настройки", ModalityType.APPLICATION_MODAL);
        this.cfg = Config.get();

        buildUi();
        fillFromConfig();

        pack();
        setSize(860, 620);
        setLocationRelativeTo(owner);
    }

    public boolean isSaved() { return saved; }

    // ============================================================
    //  UI
    // ============================================================
    private void buildUi() {
        extensionDirsArea      = new JTextArea(4, 40);
        extensionDirsArea.setLineWrap(false);
        extensionDirsArea.setWrapStyleWord(false);
        extensionDirsArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));

        extensionAddBtn = new JButton("Добавить…");
        extensionAddBtn.setMargin(new Insets(2, 8, 2, 8));
        extensionAddBtn.setToolTipText("Добавить каталог расширения в список");
        extensionAddBtn.addActionListener(e -> addExtensionDir());

        extensionClearBtn = new JButton("Очистить");
        extensionClearBtn.setMargin(new Insets(2, 8, 2, 8));
        extensionClearBtn.setToolTipText("Удалить все пути из списка");
        extensionClearBtn.addActionListener(e -> extensionDirsArea.setText(""));

        chromePathWindowsField = new JTextField(40);
        chromePathLinuxField   = new JTextField(40);
        deepseekUrlField       = new JTextField(40);
        modelNameField         = new JTextField(40);
        mailClientUrlField     = new JTextField(40);
        mailAdminUrlField      = new JTextField(40);

        hideAddressBarCheck     = new JCheckBox("Скрыть адресную строку (режим --app)");
        debugCheck              = new JCheckBox("Печатать входящие JSON-запросы (debug)");
        autoLaunchBrowsersCheck = new JCheckBox("Запускать браузеры из browsers[] при старте");

        configFileLabel = new JLabel(" ");
        configFileLabel.setFont(configFileLabel.getFont().deriveFont(Font.PLAIN));
        configFileLabel.setForeground(new Color(0x505050));

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(4, 4, 4, 4);
        g.anchor = GridBagConstraints.WEST;
        g.fill   = GridBagConstraints.HORIZONTAL;

        int row = 0;

        // --- Расширения ---
        addExtensionRow(form, g, row++);

        // --- Chrome ---
        addRowWithFilePicker(form, g, row++, "chrome.exe (Windows):",
                chromePathWindowsField,
                "Рекомендуется chrome.exe из Chrome for Testing:\n" +
                        "--load-extension игнорируется стабильным Chrome 137+");

        addRowWithFilePicker(form, g, row++, "chrome (Linux):",
                chromePathLinuxField,
                "Путь к google-chrome / chromium на Linux");

        // --- URL и модель ---
        addRow(form, g, row++, "DeepSeek URL:", deepseekUrlField);
        addRow(form, g, row++, "Имя модели:",  modelNameField);

        // --- Почта ---
        addRow(form, g, row++, "Mail client URL:", mailClientUrlField);
        addRow(form, g, row++, "Mail admin URL:",  mailAdminUrlField);

        // --- Чекбоксы ---
        g.gridx = 1; g.gridy = row++;
        form.add(hideAddressBarCheck, g);
        g.gridx = 1; g.gridy = row++;
        form.add(debugCheck, g);
        g.gridx = 1; g.gridy = row++;
        form.add(autoLaunchBrowsersCheck, g);

        // --- Путь к config.json (readonly) ---
        g.gridx = 0; g.gridy = row;
        form.add(new JLabel("config.json:"), g);
        g.gridx = 1; g.gridy = row++;
        form.add(configFileLabel, g);

        // --- Кнопки ---
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton saveBtn   = new JButton("Сохранить");
        JButton cancelBtn = new JButton("Отмена");
        buttons.add(saveBtn);
        buttons.add(cancelBtn);

        saveBtn.addActionListener(e -> onSave());
        cancelBtn.addActionListener(e -> dispose());

        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(null);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        root.add(scroll, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        setContentPane(root);
    }

    private void addRow(JPanel p, GridBagConstraints g, int row,
                        String label, JComponent field) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel(label), g);
        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(field, g);
    }

    /** Строка «Каталоги расширений»: textarea + кнопки Добавить/Очистить. */
    private void addExtensionRow(JPanel p, GridBagConstraints g, int row) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel("Каталоги расширений:"), g);

        JPanel wrap = new JPanel(new BorderLayout(4, 0));

        JScrollPane areaScroll = new JScrollPane(extensionDirsArea);
        areaScroll.setPreferredSize(new Dimension(420, 100));
        areaScroll.setToolTipText(
                "Каталоги распакованных Chrome-расширений (manifest.json).\n" +
                        "Один путь = одна строка.\n" +
                        "Все каталоги будут переданы в Chrome через\n" +
                        "--load-extension=<p1,p2,…> и --disable-extensions-except=<p1,p2,…>");
        wrap.add(areaScroll, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        actions.add(extensionAddBtn);
        actions.add(extensionClearBtn);
        wrap.add(actions, BorderLayout.EAST);

        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(wrap, g);
    }

    /** Строка с полем + кнопка «Выбрать файл…». */
    private void addRowWithFilePicker(JPanel p, GridBagConstraints g, int row,
                                      String label, JTextField field, String tooltip) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel(label), g);

        JPanel wrap = new JPanel(new BorderLayout(4, 0));
        wrap.add(field, BorderLayout.CENTER);
        JButton pick = new JButton("Выбрать…");
        pick.setMargin(new Insets(2, 8, 2, 8));
        if (tooltip != null) pick.setToolTipText(tooltip);
        pick.addActionListener(e -> chooseChromeExecutable(field));
        wrap.add(pick, BorderLayout.EAST);

        g.gridx = 1; g.gridy = row; g.weightx = 1;
        p.add(wrap, g);
    }

    // ============================================================
    //  Заполнение из Config
    // ============================================================
    private void fillFromConfig() {
        List<String> extDirs = cfg.getExtensionDirs();
        extensionDirsArea.setText(joinLines(extDirs));

        chromePathWindowsField.setText(nz(cfg.getChromePathWindows()));
        chromePathLinuxField.setText(nz(cfg.getChromePathLinux()));
        deepseekUrlField.setText(nz(cfg.getDeepseekUrl()));
        modelNameField.setText(nz(cfg.getModelName()));
        mailClientUrlField.setText(nz(cfg.getMailClientUrl()));
        mailAdminUrlField.setText(nz(cfg.getMailAdminUrl()));

        hideAddressBarCheck.setSelected(cfg.isHideAddressBar());
        debugCheck.setSelected(cfg.isDebug());
        autoLaunchBrowsersCheck.setSelected(cfg.isAutoLaunchBrowsers());

        File f = Config.getConfigFile();
        configFileLabel.setText(f == null
                ? "(config.json не загружен — сохранение недоступно)"
                : f.getAbsolutePath());
        configFileLabel.setForeground(f == null
                ? new Color(0xB00020)
                : new Color(0x505050));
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

    private static List<String> parseLines(String text) {
        if (text == null || text.isBlank()) return Collections.emptyList();
        Set<String> set = new LinkedHashSet<>();
        for (String line : text.split("\\R")) {
            String t = line.trim();
            if (!t.isEmpty()) set.add(t);
        }
        return new ArrayList<>(set);
    }

    // ============================================================
    //  Диалоги выбора пути
    // ============================================================
    /**
     * Добавляет каталог расширения в конец списка.
     * Проверяет: каталог существует, в нём есть manifest.json (с подтверждением),
     * и путь ещё не добавлен.
     */
    private void addExtensionDir() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Выберите каталог расширения");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setAcceptAllFileFilterUsed(false);

        List<String> current = parseLines(extensionDirsArea.getText());
        if (!current.isEmpty()) {
            File last = new File(current.get(current.size() - 1));
            if (last.isDirectory()) {
                fc.setCurrentDirectory(last);
            } else if (last.getParentFile() != null && last.getParentFile().isDirectory()) {
                fc.setCurrentDirectory(last.getParentFile());
            }
        }

        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;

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

        if (current.contains(path)) return; // уже есть
        current.add(path);
        extensionDirsArea.setText(joinLines(current));
    }

    private void chooseChromeExecutable(JTextField target) {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Выберите chrome.exe / chrome / chromium");
        fc.setFileSelectionMode(JFileChooser.FILES_ONLY);
        fc.setAcceptAllFileFilterUsed(true);
        fc.setFileFilter(new FileFilter() {
            @Override public boolean accept(File f) {
                if (f.isDirectory()) return true;
                String n = f.getName().toLowerCase();
                return n.endsWith(".exe") || n.equals("chrome") || n.equals("chromium")
                        || n.startsWith("google-chrome") || n.startsWith("chromium-browser");
            }
            @Override public String getDescription() {
                return "Chrome / Chromium";
            }
        });

        String current = target.getText().trim();
        if (!current.isEmpty()) {
            File f = new File(current);
            if (f.isFile()) fc.setSelectedFile(f);
            else if (f.getParentFile() != null && f.getParentFile().isDirectory())
                fc.setCurrentDirectory(f.getParentFile());
        }

        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File sel = fc.getSelectedFile();
            if (sel != null) target.setText(sel.getAbsolutePath());
        }
    }

    // ============================================================
    //  Сохранение
    // ============================================================
    private void onSave() {
        // --- валидация каталогов расширений (каждый должен существовать) ---
        List<String> extDirs = parseLines(extensionDirsArea.getText());
        for (String d : extDirs) {
            if (!new File(d).isDirectory()) {
                JOptionPane.showMessageDialog(this,
                        "Каталог расширения не найден:\n" + d,
                        "Ошибка", JOptionPane.ERROR_MESSAGE);
                return;
            }
        }

        // --- валидация chrome ---
        String win = chromePathWindowsField.getText().trim();
        if (!win.isEmpty() && !new File(win).isFile()) {
            JOptionPane.showMessageDialog(this,
                    "chrome.exe не найден:\n" + win,
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
            return;
        }

        String linux = chromePathLinuxField.getText().trim();
        if (!linux.isEmpty() && !new File(linux).isFile()) {
            JOptionPane.showMessageDialog(this,
                    "Chrome (Linux) не найден:\n" + linux,
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
            return;
        }

        // --- применяем к Config ---
        cfg.setExtensionDirs(extDirs);
        cfg.setChromePathWindows(win);
        cfg.setChromePathLinux(linux);
        cfg.setDeepseekUrl(deepseekUrlField.getText());
        cfg.setModelName(modelNameField.getText());
        cfg.setMailClientUrl(mailClientUrlField.getText());
        cfg.setMailAdminUrl(mailAdminUrlField.getText());
        cfg.setHideAddressBar(hideAddressBarCheck.isSelected());
        cfg.setDebug(debugCheck.isSelected());
        cfg.setAutoLaunchBrowsers(autoLaunchBrowsersCheck.isSelected());

        // --- пишем на диск ---
        try {
            cfg.save();
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Не удалось сохранить config.json:\n" + ex.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
            return;
        }

        // --- предупреждение про стабильный Chrome ---
        boolean winLooksStable = !win.isEmpty()
                && win.toLowerCase().contains("program files")
                && !win.toLowerCase().contains("chrome for testing")
                && !win.toLowerCase().contains("chrome-win64");
        if (!extDirs.isEmpty() && winLooksStable) {
            JOptionPane.showMessageDialog(this,
                    "Расширения заданы, но chrome.exe похож на стабильный Chrome.\n" +
                            "Начиная с версии 137 стабильный Chrome ИГНОРИРУЕТ --load-extension.\n" +
                            "Рекомендуется указать chrome.exe из Chrome for Testing:\n" +
                            "  C:\\ChromeForTesting\\chrome-win64\\chrome.exe",
                    "Совет по Chrome",
                    JOptionPane.INFORMATION_MESSAGE);
        }

        saved = true;
        dispose();
    }
}