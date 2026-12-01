package ru.miacomsoft.rdp.android_server.ui;

import ru.miacomsoft.rdp.android_server.config.Config;

import javax.swing.*;
import javax.swing.filechooser.FileFilter;
import java.awt.*;
import java.io.File;
import java.io.IOException;

/**
 * Диалог настроек приложения.
 *
 * Позволяет изменить поля config.json, которые не относятся
 * к отдельному аккаунту:
 *   • extensionDir       — каталог пользовательского расширения (unpacked),
 *                          которое подключается через --load-extension;
 *   • chromePathWindows  — путь к chrome.exe (рекомендуется Chrome for Testing);
 *   • chromePathLinux    — путь к chrome на Linux;
 *   • deepseekUrl        — URL по умолчанию;
 *   • modelName          — имя модели в Ollama / OpenAI API;
 *   • mailClientUrl      — URL почтового клиента (popup);
 *   • mailAdminUrl       — URL админки почты (popup);
 *   • hideAddressBar     — режим --app;
 *   • debug              — печать входящих JSON;
 *   • autoLaunchBrowsers — запускать браузеры из browsers[] при старте.
 *
 * После нажатия «Сохранить»:
 *   1) значения записываются в Config (in-memory);
 *   2) Config.save() пишет их в тот же config.json, из которого
 *      загружались настройки.
 *
 * Изменения, требующие перезапуска (chromePath, extensionDir),
 * вступают в силу при СЛЕДУЮЩЕМ запуске браузера — это нормально,
 * потому что флаги --load-extension передаются при каждом spawn
 * процесса Chrome.
 */
public class SettingsDialog extends JDialog {

    private final Config cfg;

    // поля
    private JTextField extensionDirField;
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
        setSize(820, 520);
        setLocationRelativeTo(owner);
    }

    public boolean isSaved() { return saved; }

    // ============================================================
    //  UI
    // ============================================================
    private void buildUi() {
        extensionDirField      = new JTextField(40);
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

        // --- Расширение ---
        addRowWithDirPicker(form, g, row++, "Каталог расширения:",
                extensionDirField,
                "Каталог распакованного Chrome-расширения (manifest.json)");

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

    /** Строка с полем + кнопка «Выбрать каталог…». */
    private void addRowWithDirPicker(JPanel p, GridBagConstraints g, int row,
                                     String label, JTextField field, String tooltip) {
        g.gridx = 0; g.gridy = row; g.weightx = 0;
        p.add(new JLabel(label), g);

        JPanel wrap = new JPanel(new BorderLayout(4, 0));
        wrap.add(field, BorderLayout.CENTER);
        JButton pick = new JButton("Выбрать…");
        pick.setMargin(new Insets(2, 8, 2, 8));
        if (tooltip != null) pick.setToolTipText(tooltip);
        pick.addActionListener(e -> chooseDirectory(field));
        wrap.add(pick, BorderLayout.EAST);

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
        extensionDirField.setText(nz(cfg.getExtensionDir()));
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

    // ============================================================
    //  Диалоги выбора пути
    // ============================================================
    private void chooseDirectory(JTextField target) {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Выберите каталог расширения");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setAcceptAllFileFilterUsed(false);

        String current = target.getText().trim();
        if (!current.isEmpty()) {
            File f = new File(current);
            if (f.isDirectory()) fc.setCurrentDirectory(f);
        }

        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File sel = fc.getSelectedFile();
            if (sel != null) {
                target.setText(sel.getAbsolutePath());
                // Подсказка: если внутри нет manifest.json — предупредим
                if (!new File(sel, "manifest.json").isFile()) {
                    JOptionPane.showMessageDialog(this,
                            "В выбранном каталоге нет manifest.json.\n" +
                                    "Проверьте, что это корень распакованного расширения:\n" + sel,
                            "Возможно, не тот каталог",
                            JOptionPane.WARNING_MESSAGE);
                }
            }
        }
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
        // --- валидация путей (если заданы) ---
        String ext = extensionDirField.getText().trim();
        if (!ext.isEmpty() && !new File(ext).isDirectory()) {
            JOptionPane.showMessageDialog(this,
                    "Каталог расширения не найден:\n" + ext,
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
            return;
        }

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
        cfg.setExtensionDir(ext);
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
        if (!ext.isEmpty() && win.toLowerCase().contains("program files")
                && !win.toLowerCase().contains("chrome for testing")
                && !win.toLowerCase().contains("chrome-win64")) {
            JOptionPane.showMessageDialog(this,
                    "Расширение задано, но chrome.exe похож на стабильный Chrome.\n" +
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