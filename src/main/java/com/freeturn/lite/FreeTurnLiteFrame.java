package com.freeturn.lite;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

final class FreeTurnLiteFrame extends JFrame {
    private static final DateTimeFormatter SESSION_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final CoreProcessRunner runner = new CoreProcessRunner();

    private final JTextArea shareUri = new JTextArea(2, 28);
    private final JTextField corePath = new JTextField();
    private final JTextField peer = new JTextField();
    private final JTextField subUrl = new JTextField();
    private final JTextArea links = new JTextArea(4, 28);
    private final JTextField listen = new JTextField();
    private final JComboBox<String> provider = new JComboBox<>(new String[]{"vk", CoreConfig.WORKSPACE, "direct"});
    private final JComboBox<String> platform = new JComboBox<>(new String[]{"desktop", "mobile"});
    private final JSpinner threads = new JSpinner(new SpinnerNumberModel(12, 0, 256, 1));
    private final JSpinner streamsPerCred = new JSpinner(new SpinnerNumberModel(12, 0, 256, 1));
    private final JCheckBox tcpMode = new JCheckBox("TCP mode (-mode tcp)");
    private final JCheckBox bond = new JCheckBox("Bonding (-bond)");
    private final JCheckBox udpTransport = new JCheckBox("UDP TURN transport");
    private final JTextField kcpFlags = new JTextField();
    private final JCheckBox debug = new JCheckBox("Debug log");
    private final JCheckBox routes = new JCheckBox("Exclude TURN from VPN (-routes, needs admin)");
    private final JComboBox<String> dnsMode = new JComboBox<>(new String[]{"auto", "plain", "doh"});
    private final JTextField dnsServers = new JTextField();
    private final JComboBox<String> obfProfile = new JComboBox<>(new String[]{"none", "rtpopus", "rtpopus2", "rtpopus3"});
    private final JTextField obfKey = new JTextField();
    private final JSpinner obfTiming = new JSpinner(new SpinnerNumberModel(0, 0, 60, 5));
    private final JTextField clientId = new JTextField();
    private final JCheckBox useRawArgs = new JCheckBox("Raw arguments mode");
    private final JTextArea rawArgs = new JTextArea(3, 28);
    private final JTextArea wireGuardConfig = new JTextArea(5, 28);
    private final JTextField wireGuardName = new JTextField();
    private final JSpinner wireGuardMtu = new JSpinner(new SpinnerNumberModel(1280, 0, 1500, 1));
    private final JTextArea log = new JTextArea();
    private final JLabel status = new JLabel("Остановлен");
    private final JLabel configPath = new JLabel(CoreConfig.CONFIG_FILE.toString());
    private final JButton start = new JButton("Start");
    private final JButton stop = new JButton("Stop");
    private final JButton save = new JButton("Save");
    private final JLabel vkSessionStatus = new JLabel();
    private final JButton vkLogin = new JButton("Log in to VK…");
    private final JButton vkPaste = new JButton("Paste cookies…");
    private final JButton vkForget = new JButton("Forget");
    private final JSpinner vkCalls = new JSpinner(new SpinnerNumberModel(0, 0, VkCalls.MAX_CALLS, 1));
    private final JLabel vkCallsHint = new JLabel();
    private boolean vkCallsAccepted;
    private volatile boolean vkCallsCancelled;
    private boolean creatingVkCalls;
    private final JCheckBox checkUpdatesAtStartup = new JCheckBox("Check at startup");
    private final JButton checkUpdates = new JButton("Check for updates");
    private volatile boolean vkLoginCancelled;
    private Thread vkLoginWorker;
    private boolean vkLoginRunning;
    private boolean vkSessionHintShown;
    private UpdateChecker.Release availableUpdate;
    private boolean checkingUpdates;

    FreeTurnLiteFrame(String initialUri) {
        super("FreeTurnLite for Windows " + AppInfo.VERSION);
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(1040, 760));
        setLocationByPlatform(true);
        setLayout(new BorderLayout(8, 8));
        add(topBar(), BorderLayout.NORTH);
        add(content(), BorderLayout.CENTER);
        add(bottomBar(), BorderLayout.SOUTH);

        bindActions();
        applyConfig(CoreConfig.load());
        if (initialUri != null && initialUri.regionMatches(true, 0, "freeturn://", 0, "freeturn://".length())) {
            shareUri.setText(initialUri);
            importShareUri();
        }
        refreshRunningState();
        pack();
        fitToScreen();
        if (checkUpdatesAtStartup.isSelected()) checkForUpdates(false);
    }

    private void fitToScreen() {
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(getWidth(), screen.width), Math.min(getHeight(), screen.height));
    }

    private JPanel topBar() {
        JPanel panel = new JPanel(new BorderLayout(8, 0));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 10, 0, 10));
        status.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 12));
        panel.add(status, BorderLayout.WEST);
        panel.add(new JLabel("FreeTurn запускает локальный endpoint, WireGuard/Amnezia поднимается отдельно."), BorderLayout.CENTER);
        JPanel updates = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        checkUpdatesAtStartup.setToolTipText("Проверять новую версию на GitHub при запуске");
        updates.add(checkUpdatesAtStartup);
        updates.add(checkUpdates);
        panel.add(updates, BorderLayout.EAST);
        return panel;
    }

    private JSplitPane content() {
        JScrollPane form = new JScrollPane(formPanel());
        form.setBorder(BorderFactory.createEmptyBorder());
        form.getVerticalScrollBar().setUnitIncrement(16);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, form, logPanel());
        split.setResizeWeight(0.58);
        split.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
        return split;
    }

    private JPanel formPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder("Core options"),
                BorderFactory.createEmptyBorder(6, 6, 6, 6)
        ));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        int row = 0;

        addLabel(panel, c, row, "freeturn:// URI");
        JPanel uriPanel = new JPanel(new BorderLayout(4, 0));
        JButton importUri = new JButton("Import");
        importUri.addActionListener(e -> importShareUri());
        shareUri.setLineWrap(true);
        uriPanel.add(new JScrollPane(shareUri), BorderLayout.CENTER);
        uriPanel.add(importUri, BorderLayout.EAST);
        addField(panel, c, row++, uriPanel);

        addLabel(panel, c, row, "Core exe");
        JPanel coreRow = new JPanel(new BorderLayout(4, 0));
        JButton browse = new JButton("Browse");
        browse.addActionListener(e -> browseCore());
        coreRow.add(corePath, BorderLayout.CENTER);
        coreRow.add(browse, BorderLayout.EAST);
        addField(panel, c, row++, coreRow);

        addLabel(panel, c, row, "Server (-peer)");
        addField(panel, c, row++, peer);
        addLabel(panel, c, row, "Subscription (-sub)");
        addField(panel, c, row++, subUrl);
        addLabel(panel, c, row, "Call links (-links)");
        links.setToolTipText("<html>Ссылки звонков VK Calls (https://vk.ru/call/join/...) или гостевые ссылки<br>"
                + "VK WorkSpace (https://" + CoreConfig.WORKSPACE_HOST + "/join/...), по одной в строке.<br>"
                + "Для WorkSpace вход в VK не нужен; смешивать ссылки двух видов нельзя.</html>");
        addField(panel, c, row++, new JScrollPane(links));
        addLabel(panel, c, row, "VK session");
        JPanel sessionRow = new JPanel(new BorderLayout(8, 0));
        sessionRow.add(vkSessionStatus, BorderLayout.CENTER);
        JPanel sessionButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        vkLogin.setToolTipText("<html>Открывает Chrome или Edge с отдельным временным профилем.<br>"
                + "После входа в VK куки сессии сохраняются для ядра, браузер закрывается,<br>"
                + "а временный профиль удаляется. Ваш обычный профиль браузера не используется.</html>");
        vkPaste.setToolTipText("Вставить строку заголовка Cookie с vk.ru вручную");
        sessionButtons.add(vkLogin);
        sessionButtons.add(vkPaste);
        sessionButtons.add(vkForget);
        sessionRow.add(sessionButtons, BorderLayout.EAST);
        addField(panel, c, row++, sessionRow);
        addLabel(panel, c, row, "New VK calls");
        JPanel callsRow = new JPanel(new BorderLayout(8, 0));
        vkCalls.setToolTipText("<html>0 - брать ссылки из Call links.<br>"
                + "1-" + VkCalls.MAX_CALLS + " - при каждом запуске создавать столько новых звонков от имени "
                + "аккаунта VK<br>и тянуть реле из всех сразу: больше звонков - больше потоков и скорость.</html>");
        callsRow.add(vkCalls, BorderLayout.WEST);
        callsRow.add(vkCallsHint, BorderLayout.CENTER);
        addField(panel, c, row++, callsRow);
        addLabel(panel, c, row, "Listen");
        addField(panel, c, row++, listen);

        addLabel(panel, c, row, "Provider / Platform");
        JPanel providerRow = new JPanel(new GridBagLayout());
        GridBagConstraints pc = new GridBagConstraints();
        pc.insets = new Insets(0, 0, 0, 6);
        pc.fill = GridBagConstraints.HORIZONTAL;
        pc.weightx = 0.35;
        providerRow.add(provider, pc);
        pc.gridx = 1;
        pc.weightx = 0.65;
        pc.insets = new Insets(0, 0, 0, 0);
        providerRow.add(platform, pc);
        addField(panel, c, row++, providerRow);

        addLabel(panel, c, row, "Threads / streams");
        JPanel threadRow = new JPanel(new GridBagLayout());
        GridBagConstraints tc = new GridBagConstraints();
        tc.insets = new Insets(0, 0, 0, 6);
        tc.fill = GridBagConstraints.HORIZONTAL;
        tc.weightx = 0.5;
        threadRow.add(threads, tc);
        tc.gridx = 1;
        tc.insets = new Insets(0, 0, 0, 0);
        threadRow.add(streamsPerCred, tc);
        addField(panel, c, row++, threadRow);

        addLabel(panel, c, row, "Mode");
        JPanel modeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        modeRow.add(tcpMode);
        modeRow.add(bond);
        modeRow.add(udpTransport);
        addField(panel, c, row++, modeRow);

        addLabel(panel, c, row, "KCP flags (TCP)");
        addField(panel, c, row++, kcpFlags);

        addLabel(panel, c, row, "DNS");
        JPanel dnsRow = new JPanel(new BorderLayout(6, 0));
        dnsRow.add(dnsMode, BorderLayout.WEST);
        dnsRow.add(dnsServers, BorderLayout.CENTER);
        addField(panel, c, row++, dnsRow);

        addLabel(panel, c, row, "Obfuscation");
        JPanel obfRow = new JPanel(new BorderLayout(6, 0));
        JButton generate = new JButton("Generate key");
        generate.addActionListener(e -> obfKey.setText(generateHexKey()));
        obfRow.add(obfProfile, BorderLayout.WEST);
        obfRow.add(obfKey, BorderLayout.CENTER);
        JPanel obfControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        obfControls.add(labeled("Timing, ms", obfTiming));
        obfControls.add(generate);
        obfRow.add(obfControls, BorderLayout.EAST);
        addField(panel, c, row++, obfRow);

        addLabel(panel, c, row, "Client ID");
        addField(panel, c, row++, clientId);

        addLabel(panel, c, row, "Flags");
        JPanel flagRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        flagRow.add(debug);
        flagRow.add(routes);
        addField(panel, c, row++, flagRow);

        addLabel(panel, c, row, "Raw args");
        JPanel rawPanel = new JPanel(new BorderLayout(4, 4));
        rawPanel.add(useRawArgs, BorderLayout.NORTH);
        rawPanel.add(new JScrollPane(rawArgs), BorderLayout.CENTER);
        addField(panel, c, row++, rawPanel);

        addLabel(panel, c, row, "WireGuard .conf");
        JPanel wgPanel = new JPanel(new BorderLayout(4, 4));
        wgPanel.add(new JScrollPane(wireGuardConfig), BorderLayout.CENTER);
        JPanel wgControls = new JPanel(new GridBagLayout());
        GridBagConstraints wc = new GridBagConstraints();
        wc.insets = new Insets(0, 0, 0, 6);
        wc.fill = GridBagConstraints.HORIZONTAL;
        wc.weightx = 1;
        wgControls.add(labeled("Tunnel name", wireGuardName), wc);
        wc.gridx = 1;
        wc.weightx = 0;
        wgControls.add(labeled("MTU", wireGuardMtu), wc);
        wgPanel.add(wgControls, BorderLayout.SOUTH);
        addField(panel, c, row, wgPanel);
        return panel;
    }

    private JScrollPane logPanel() {
        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        JScrollPane scroll = new JScrollPane(log);
        scroll.setBorder(BorderFactory.createTitledBorder("Core log"));
        scroll.setPreferredSize(new Dimension(0, 180));
        return scroll;
    }

    private JPanel bottomBar() {
        JPanel panel = new JPanel(new BorderLayout(8, 0));
        panel.setBorder(BorderFactory.createEmptyBorder(0, 10, 8, 10));
        configPath.setToolTipText("Config path");
        panel.add(configPath, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton copyWireGuard = new JButton("Copy WG config");
        JButton saveWireGuard = new JButton("Save WG config");
        JButton clear = new JButton("Clear log");
        copyWireGuard.addActionListener(e -> copyWireGuardConfig());
        saveWireGuard.addActionListener(e -> saveWireGuardConfig());
        clear.addActionListener(e -> log.setText(""));
        buttons.add(copyWireGuard);
        buttons.add(saveWireGuard);
        buttons.add(clear);
        buttons.add(save);
        buttons.add(start);
        buttons.add(stop);
        panel.add(buttons, BorderLayout.EAST);
        return panel;
    }

    private void bindActions() {
        save.addActionListener(e -> saveConfig());
        start.addActionListener(e -> startCore());
        stop.addActionListener(e -> {
            appendLog("Остановка запрошена пользователем");
            vkCallsCancelled = true;
            runner.stop();
            refreshRunningState();
        });
        vkCalls.addChangeListener(e -> {
            if ((Integer) vkCalls.getValue() > 0 && !vkCallsAccepted) confirmVkCalls();
            updateRawMode();
        });
        vkLogin.addActionListener(e -> {
            if (vkLoginRunning) {
                vkLoginCancelled = true;
            } else {
                loginToVk();
            }
        });
        vkPaste.addActionListener(e -> pasteVkCookies());
        vkForget.addActionListener(e -> forgetVkSession());
        checkUpdates.addActionListener(e -> {
            if (availableUpdate != null) {
                offerUpdate(availableUpdate);
            } else {
                checkForUpdates(true);
            }
        });
        checkUpdatesAtStartup.addActionListener(e -> saveCheckUpdatesSetting());
        useRawArgs.addActionListener(e -> updateRawMode());
        tcpMode.addActionListener(e -> updateRawMode());
        provider.addActionListener(e -> {
            // 0 оставляет число потоков ядру: для direct это 1.
            if (isDirect()) threads.setValue(0);
            updateRawMode();
        });
        links.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updateRawMode();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updateRawMode();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                updateRawMode();
            }
        });
        new Timer(500, e -> refreshRunningState()).start();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (runner.isRunning()) {
                    int choice = JOptionPane.showConfirmDialog(
                            FreeTurnLiteFrame.this,
                            "Ядро еще запущено. Остановить и выйти?",
                            "FreeTurnLite",
                            JOptionPane.YES_NO_OPTION
                    );
                    if (choice != JOptionPane.YES_OPTION) return;
                }
                dispose();
                vkCallsCancelled = true;
                stopVkLogin();
                runner.shutdown();
                System.exit(0);
            }
        });
    }

    private void addLabel(JPanel panel, GridBagConstraints c, int row, String text) {
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 0;
        c.gridwidth = 1;
        c.anchor = GridBagConstraints.WEST;
        panel.add(new JLabel(text), c);
    }

    private void addField(JPanel panel, GridBagConstraints c, int row, java.awt.Component field) {
        c.gridx = 1;
        c.gridy = row;
        c.weightx = 1;
        c.gridwidth = 1;
        c.anchor = GridBagConstraints.CENTER;
        panel.add(field, c);
    }

    private JPanel labeled(String label, java.awt.Component field) {
        JPanel panel = new JPanel(new BorderLayout(4, 0));
        panel.add(new JLabel(label), BorderLayout.WEST);
        panel.add(field, BorderLayout.CENTER);
        return panel;
    }

    private void browseCore() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Windows executables", "exe"));
        chooser.setDialogTitle("Select free-turn-proxy.exe");
        if (!corePath.getText().isBlank()) chooser.setSelectedFile(new java.io.File(corePath.getText()));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            corePath.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void importShareUri() {
        String raw = shareUri.getText();
        if (raw.isBlank()) {
            showError("Вставьте freeturn:// ссылку.");
            return;
        }
        try {
            CoreConfig config = readConfig();
            FreeturnUri.applyTo(config, raw);
            applyConfig(config);
            config.save();
            appendLog("freeturn:// imported: peer=" + config.peer + ", listen=" + config.listen);
            if ("vk".equals(config.provider) && config.links.isBlank()) {
                appendLog("VK call link не входит в эту ссылку, вставьте его в Call links.");
            }
            if (config.wireGuardConfig.isBlank()) appendLog("WireGuard config не найден в URI, его можно вставить отдельно.");
        } catch (Exception e) {
            showError("Не удалось импортировать freeturn://: " + e.getMessage());
        }
    }

    private void applyConfig(CoreConfig config) {
        checkUpdatesAtStartup.setSelected(config.checkUpdates);
        corePath.setText(config.corePath);
        peer.setText(config.peer);
        subUrl.setText(config.subUrl);
        links.setText(config.links);
        listen.setText(config.listen);
        provider.setSelectedItem(config.provider);
        platform.setSelectedItem(config.platform);
        threads.setValue(config.threads);
        streamsPerCred.setValue(config.streamsPerCred);
        tcpMode.setSelected(config.tcpMode);
        bond.setSelected(config.bond);
        udpTransport.setSelected(config.udpTransport);
        kcpFlags.setText(config.kcpFlags);
        debug.setSelected(config.debug);
        routes.setSelected(config.routes);
        dnsMode.setSelectedItem(config.dnsMode);
        dnsServers.setText(config.dnsServers);
        obfProfile.setSelectedItem(config.obfProfile);
        obfKey.setText(config.obfKey);
        obfTiming.setValue(config.obfTimingMs);
        clientId.setText(config.clientId);
        useRawArgs.setSelected(config.useRawArgs);
        rawArgs.setText(config.rawArgs);
        wireGuardConfig.setText(config.wireGuardConfig);
        wireGuardName.setText(config.wireGuardName);
        wireGuardMtu.setValue(config.wireGuardMtu);
        vkCallsAccepted = config.vkCallsAccepted;
        vkCalls.setValue(config.vkCallCount);
        updateRawMode();
    }

    private CoreConfig readConfig() {
        CoreConfig config = new CoreConfig();
        config.corePath = corePath.getText();
        config.peer = peer.getText();
        config.subUrl = subUrl.getText();
        config.links = links.getText();
        config.listen = listen.getText();
        config.provider = selected(provider);
        config.platform = selected(platform);
        config.threads = (Integer) threads.getValue();
        config.streamsPerCred = (Integer) streamsPerCred.getValue();
        config.tcpMode = tcpMode.isSelected();
        config.bond = bond.isSelected();
        config.udpTransport = udpTransport.isSelected();
        config.kcpFlags = kcpFlags.getText();
        config.debug = debug.isSelected();
        config.routes = routes.isSelected();
        config.dnsMode = selected(dnsMode);
        config.dnsServers = dnsServers.getText();
        config.obfProfile = selected(obfProfile);
        config.obfKey = obfKey.getText();
        config.obfTimingMs = (Integer) obfTiming.getValue();
        config.clientId = clientId.getText();
        config.useRawArgs = useRawArgs.isSelected();
        config.rawArgs = rawArgs.getText();
        config.wireGuardConfig = wireGuardConfig.getText();
        config.wireGuardName = wireGuardName.getText().trim().isEmpty() ? "freeturn-wg" : wireGuardName.getText().trim();
        config.wireGuardMtu = (Integer) wireGuardMtu.getValue();
        config.checkUpdates = checkUpdatesAtStartup.isSelected();
        config.vkCallCount = (Integer) vkCalls.getValue();
        config.vkCallsAccepted = vkCallsAccepted;
        return config;
    }

    private void saveConfig() {
        try {
            readConfig().save();
            appendLog("Настройки сохранены: " + CoreConfig.CONFIG_FILE);
        } catch (Exception e) {
            showError("Не удалось сохранить настройки: " + e.getMessage());
        }
    }

    private void startCore() {
        CoreConfig config = readConfig();
        String validation = config.validate();
        if (!validation.isBlank()) {
            showError(validation);
            return;
        }
        try {
            config.save();
        } catch (Exception e) {
            showError("Не удалось сохранить настройки: " + e.getMessage());
            return;
        }
        if (config.createsVkCalls()) {
            createVkCallsThenStart(config);
        } else {
            launchCore(config);
        }
    }

    // Звонки создаются заново при каждом запуске; ссылки идут только ядру и не сохраняются.
    private void createVkCallsThenStart(CoreConfig config) {
        int count = config.vkCallCount;
        creatingVkCalls = true;
        vkCallsCancelled = false;
        refreshRunningState();
        appendLog("VK: создаю звонков: " + count);
        Thread worker = new Thread(() -> {
            List<String> created = null;
            String message;
            try {
                VkSession.Data session = VkSession.read(Path.of(config.vkSessionFile));
                VkCalls.Result result = new VkCalls().create(count, session, () -> vkCallsCancelled,
                        line -> SwingUtilities.invokeLater(() -> appendLog(line)));
                if (result.rotatedCookies() != null) {
                    VkSession.write(Path.of(config.vkSessionFile),
                            new VkSession.Data(result.rotatedCookies(), session.userAgent()));
                }
                created = result.links();
                message = "VK: получено ссылок " + created.size() + "/" + count + ", запускаю ядро";
            } catch (VkCalls.Failure e) {
                message = "VK: получено ссылок " + e.created + "/" + e.requested + ", " + e.getMessage()
                        + ". Проверьте вход в VK или уменьшите число звонков.";
            } catch (VkCalls.CancelledException e) {
                message = e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                message = "Создание звонков VK прервано.";
            } catch (IOException e) {
                message = "Не удалось прочитать сессию VK: " + e.getMessage();
            }
            List<String> links = created;
            String text = message;
            SwingUtilities.invokeLater(() -> finishVkCalls(config, links, text));
        }, "freeturn-vk-calls");
        worker.setDaemon(true);
        worker.start();
    }

    private void finishVkCalls(CoreConfig config, List<String> links, String message) {
        creatingVkCalls = false;
        appendLog(message);
        if (links != null && !vkCallsCancelled) {
            config.links = String.join("\n", links);
            config.vkCallCount = 0;
            launchCore(config);
        } else if (links == null && !vkCallsCancelled) {
            showError(message);
        }
        refreshRunningState();
    }

    private void confirmVkCalls() {
        int choice = JOptionPane.showConfirmDialog(this,
                "<html><body style='width: 380px'>При каждом запуске FreeTurnLite будет создавать новые звонки "
                        + "от имени вашего аккаунта VK.<br><br>VK может счесть создание нескольких звонков "
                        + "подозрительной активностью и ограничить аккаунт. Включайте это на свой страх и риск.</body></html>",
                "Несколько звонков VK", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice == JOptionPane.OK_OPTION) {
            vkCallsAccepted = true;
            try {
                CoreConfig stored = CoreConfig.load();
                stored.vkCallsAccepted = true;
                stored.save();
            } catch (IOException e) {
                showError("Не удалось сохранить настройки: " + e.getMessage());
            }
        } else {
            vkCalls.setValue(0);
        }
    }

    private void launchCore(CoreConfig config) {
        runner.start(config, new CoreProcessRunner.Listener() {
            @Override
            public void onLine(String line) {
                SwingUtilities.invokeLater(() -> {
                    appendLog(line);
                    maybeHintVkSession(line);
                });
            }

            @Override
            public void onExit(int exitCode) {
                SwingUtilities.invokeLater(() -> {
                    appendLog("Процесс завершен, код " + exitCode);
                    refreshRunningState();
                });
            }

            @Override
            public void onError(String message) {
                SwingUtilities.invokeLater(() -> {
                    appendLog(message);
                    showError(message);
                    refreshRunningState();
                });
            }
        });
        refreshRunningState();
    }

    private boolean isDirect() {
        return "direct".equals(selected(provider));
    }

    private void updateRawMode() {
        boolean raw = useRawArgs.isSelected();
        boolean relayOptions = !raw && !isDirect();
        // Аккаунт VK, его платформа и streams-per-cred нужны только VK Calls, не гостевому WorkSpace.
        boolean vkOptions = relayOptions
                && "vk".equals(CoreConfig.effectiveProvider(selected(provider), links.getText()));
        rawArgs.setEnabled(raw);
        peer.setEnabled(!raw);
        subUrl.setEnabled(!raw);
        links.setEnabled(relayOptions);
        listen.setEnabled(!raw);
        provider.setEnabled(!raw);
        platform.setEnabled(vkOptions);
        threads.setEnabled(!raw);
        streamsPerCred.setEnabled(vkOptions);
        vkCalls.setEnabled(vkOptions);
        int calls = (Integer) vkCalls.getValue();
        vkCallsHint.setText(!vkOptions ? "только для звонков VK Calls с аккаунтом"
                : calls == 0 ? "ссылки из Call links"
                : "при запуске создаются новые звонки VK, Call links не используются");
        tcpMode.setEnabled(!raw);
        bond.setEnabled(!raw && tcpMode.isSelected());
        kcpFlags.setEnabled(!raw && tcpMode.isSelected());
        udpTransport.setEnabled(relayOptions);
        refreshVkSession(vkOptions);
        debug.setEnabled(!raw);
        routes.setEnabled(!raw);
        dnsMode.setEnabled(!raw);
        dnsServers.setEnabled(!raw);
        obfProfile.setEnabled(!raw);
        obfKey.setEnabled(!raw);
        obfTiming.setEnabled(!raw);
        clientId.setEnabled(!raw);
    }

    private void copyWireGuardConfig() {
        CoreConfig config = readConfig();
        String validation = config.validateWireGuardExport();
        if (!validation.isBlank()) {
            showError(validation);
            return;
        }
        try {
            config.save();
            Toolkit.getDefaultToolkit()
                    .getSystemClipboard()
                    .setContents(new StringSelection(config.wireGuardExport()), null);
            appendLog("WireGuard config copied to clipboard. Endpoint = " + config.listen.trim());
            appendWireGuardRoutingWarning();
        } catch (Exception e) {
            showError("Не удалось скопировать WireGuard config: " + e.getMessage());
        }
    }

    private void saveWireGuardConfig() {
        CoreConfig config = readConfig();
        String validation = config.validateWireGuardExport();
        if (!validation.isBlank()) {
            showError(validation);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save WireGuard config");
        chooser.setSelectedFile(new java.io.File(config.wireGuardName + ".conf"));
        chooser.setFileFilter(new FileNameExtensionFilter("WireGuard config", "conf"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            config.save();
            Files.writeString(chooser.getSelectedFile().toPath(), config.wireGuardExport(), StandardCharsets.UTF_8);
            appendLog("WireGuard config saved: " + chooser.getSelectedFile().getAbsolutePath());
            appendWireGuardRoutingWarning();
        } catch (Exception e) {
            showError("Не удалось сохранить WireGuard config: " + e.getMessage());
        }
    }

    private void appendWireGuardRoutingWarning() {
        appendLog("Важно: исключите free-turn-proxy.exe из туннеля во внешнем VPN-клиенте или включите -routes, "
                + "иначе возможна петля маршрутизации.");
    }

    private void refreshRunningState() {
        boolean running = runner.isRunning();
        status.setText(creatingVkCalls ? "Создание звонков VK…" : running ? "Запущен" : "Остановлен");
        start.setEnabled(!running && !creatingVkCalls);
        stop.setEnabled(running || creatingVkCalls);
    }

    private void appendLog(String line) {
        log.append(line);
        log.append(System.lineSeparator());
        log.setCaretPosition(log.getDocument().getLength());
    }

    private void refreshVkSession(boolean vkOptions) {
        boolean exists = VkSession.exists(VkSession.FILE);
        String text;
        if (vkLoginRunning) {
            text = "Идёт вход в VK в окне браузера…";
        } else if (exists) {
            text = "Сохранена" + sessionTime();
        } else {
            text = "Нет: войдите в VK, без сессии VK-провайдер не запустится";
        }
        vkSessionStatus.setText(text);
        vkSessionStatus.setToolTipText(VkSession.FILE.toString());
        vkLogin.setText(vkLoginRunning ? "Cancel login" : "Log in to VK…");
        vkLogin.setEnabled(vkOptions || vkLoginRunning);
        vkPaste.setEnabled(vkOptions && !vkLoginRunning);
        vkForget.setEnabled(vkOptions && !vkLoginRunning && exists);
    }

    private static String sessionTime() {
        try {
            FileTime modified = Files.getLastModifiedTime(VkSession.FILE);
            return ", обновлена " + SESSION_TIME.format(modified.toInstant().atZone(ZoneId.systemDefault()));
        } catch (IOException e) {
            return "";
        }
    }

    private void loginToVk() {
        Optional<Path> browser = VkBrowserLogin.findBrowser();
        if (browser.isEmpty()) {
            showError("Не найден Chrome или Edge. Войдите в VK в любом браузере и вставьте куки через «Paste cookies…».");
            return;
        }
        vkLoginRunning = true;
        vkLoginCancelled = false;
        updateRawMode();
        Path profile = CoreConfig.CONFIG_DIR.resolve("vk-login-profile");
        Thread worker = new Thread(() -> {
            String result;
            boolean saved = false;
            try {
                VkSession.Data data = VkBrowserLogin.login(browser.get(), profile, () -> vkLoginCancelled,
                        message -> SwingUtilities.invokeLater(() -> appendLog(message)));
                VkSession.write(VkSession.FILE, data);
                saved = true;
                result = "Сессия VK сохранена: " + VkSession.FILE;
            } catch (VkBrowserLogin.CancelledException e) {
                result = e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result = "Вход в VK прерван.";
            } catch (Exception e) {
                result = "Не удалось войти в VK: " + e.getMessage();
            }
            String message = result;
            boolean success = saved;
            SwingUtilities.invokeLater(() -> finishVkLogin(message, success));
        }, "freeturn-vk-login");
        worker.setDaemon(true);
        vkLoginWorker = worker;
        worker.start();
    }

    // Иначе System.exit оставит открытым окно браузера и его временный профиль.
    private void stopVkLogin() {
        Thread worker = vkLoginWorker;
        if (worker == null || !worker.isAlive()) return;
        vkLoginCancelled = true;
        try {
            worker.join(20_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void finishVkLogin(String message, boolean saved) {
        vkLoginRunning = false;
        appendLog(message);
        if (saved) {
            vkSessionHintShown = false;
            if (runner.isRunning()) appendLog("Перезапустите ядро, чтобы оно взяло новую сессию VK.");
        }
        updateRawMode();
    }

    private void pasteVkCookies() {
        JTextArea input = new JTextArea(6, 60);
        input.setLineWrap(true);
        int choice = JOptionPane.showConfirmDialog(this,
                new Object[]{
                        "Строка заголовка Cookie с vk.ru из браузера, где вы вошли в VK:",
                        new JScrollPane(input)
                },
                "VK cookies", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) return;
        String header = VkSession.parsePasted(input.getText());
        if (header.isEmpty()) {
            showError("В строке нет кук вида name=value.");
            return;
        }
        if (!VkSession.hasLogin(header)) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "В куках нет " + VkSession.LOGIN_COOKIE + ": похоже, это не сессия вошедшего аккаунта. Всё равно сохранить?",
                    "VK cookies", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) return;
        }
        try {
            VkSession.write(VkSession.FILE, new VkSession.Data(header, ""));
            appendLog("Сессия VK сохранена: " + VkSession.FILE);
            vkSessionHintShown = false;
        } catch (IOException e) {
            showError("Не удалось сохранить сессию VK: " + e.getMessage());
        }
        updateRawMode();
    }

    private void forgetVkSession() {
        int choice = JOptionPane.showConfirmDialog(this,
                "Удалить сохранённую сессию VK? Для VK-провайдера понадобится войти заново.",
                "FreeTurnLite", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) return;
        try {
            Files.deleteIfExists(VkSession.FILE);
            appendLog("Сессия VK удалена.");
        } catch (IOException e) {
            showError("Не удалось удалить сессию VK: " + e.getMessage());
        }
        updateRawMode();
    }

    // Ядро пишет VK_SESSION_EXPIRED/VK_SESSION_REQUIRED, когда куки устарели или отклонены.
    private void maybeHintVkSession(String line) {
        if (vkSessionHintShown) return;
        if (line.contains("VK_SESSION_EXPIRED") || line.contains("VK_SESSION_REQUIRED")
                || line.contains("сессия VK истекла") || line.contains("сессия VK не найдена")) {
            vkSessionHintShown = true;
            appendLog("Сессия VK не принята: войдите заново кнопкой «Log in to VK…» и перезапустите ядро.");
        }
    }

    private void openUrl(String url) {
        if (url == null || url.isBlank()) return;
        try {
            Desktop.getDesktop().browse(URI.create(url));
        } catch (Exception e) {
            showError("Не удалось открыть URL: " + e.getMessage());
        }
    }

    private void checkForUpdates(boolean manual) {
        if (checkingUpdates) return;
        checkingUpdates = true;
        checkUpdates.setEnabled(false);
        Thread worker = new Thread(() -> {
            Optional<UpdateChecker.Release> release = Optional.empty();
            Exception error = null;
            try {
                release = UpdateChecker.newerRelease(UpdateChecker.LATEST_RELEASE, AppInfo.VERSION);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                error = e;
            } catch (Exception e) {
                error = e;
            }
            Optional<UpdateChecker.Release> found = release;
            Exception failure = error;
            SwingUtilities.invokeLater(() -> showUpdateResult(found, failure, manual));
        }, "freeturn-update-check");
        worker.setDaemon(true);
        worker.start();
    }

    private void showUpdateResult(Optional<UpdateChecker.Release> release, Exception error, boolean manual) {
        checkingUpdates = false;
        checkUpdates.setEnabled(true);
        if (error != null) {
            String reason = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            appendLog("Не удалось проверить обновления: " + reason);
            if (manual) showError("Не удалось проверить обновления: " + reason);
            return;
        }
        if (release.isEmpty()) {
            if (manual) {
                JOptionPane.showMessageDialog(this, "У вас последняя версия FreeTurnLite " + AppInfo.VERSION + ".",
                        "FreeTurnLite", JOptionPane.INFORMATION_MESSAGE);
            }
            return;
        }
        availableUpdate = release.get();
        checkUpdates.setText("Update to " + availableUpdate.version());
        checkUpdates.setToolTipText(availableUpdate.pageUrl());
        appendLog("Доступна новая версия FreeTurnLite " + availableUpdate.version() + ": " + availableUpdate.pageUrl());
        if (manual) offerUpdate(availableUpdate);
    }

    private void offerUpdate(UpdateChecker.Release release) {
        int choice = JOptionPane.showConfirmDialog(
                this,
                "Доступна FreeTurnLite " + release.version() + ", у вас " + AppInfo.VERSION + ".\n"
                        + "Открыть страницу релиза, чтобы скачать архив?",
                "FreeTurnLite",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.INFORMATION_MESSAGE
        );
        if (choice == JOptionPane.YES_OPTION) openUrl(release.pageUrl());
    }

    // Сохраняет только этот флаг: несохранённые правки остальных полей не должны попасть в файл.
    private void saveCheckUpdatesSetting() {
        try {
            CoreConfig stored = CoreConfig.load();
            stored.checkUpdates = checkUpdatesAtStartup.isSelected();
            stored.save();
        } catch (IOException e) {
            showError("Не удалось сохранить настройки: " + e.getMessage());
        }
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "FreeTurnLite", JOptionPane.ERROR_MESSAGE);
    }

    private static String selected(JComboBox<String> comboBox) {
        Object selected = comboBox.getSelectedItem();
        return selected == null ? "" : selected.toString();
    }

    private static String generateHexKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
