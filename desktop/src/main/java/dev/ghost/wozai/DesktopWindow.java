package dev.ghost.wozai;

import dev.ghost.nearbyim.core.*;
import dev.ghost.nearbyim.core.Frame;
import dev.ghost.nearbyim.i18n.*;
import javax.swing.*;
import javax.swing.event.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import dev.ghost.nearbyim.core.AttachmentInfo;
import java.security.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Native Swing controls retain platform keyboard, scaling and accessibility behavior. */
final class DesktopWindow extends JFrame implements DesktopClient.Listener {
    @Serial private static final long serialVersionUID = 1L;
    private final Strings strings;
    private final DesktopStore store;
    private final DesktopIdentity.Identity identity;
    private final DesktopClient client;
    private final PublicMesh mesh;
    private final JTextArea meshHistory = new JTextArea(), meshInput = new JTextArea(3, 24);
    private final JLabel meshStatus = plainLabel("");
    private JButton meshSend;
    private JScrollPane meshScroll;
    private JDialog devicesDialog;
    private boolean meshSending, privateSending;
    private List<PublicMesh.Message> meshRendered = List.of();
    private Locale meshLocale;
    private final DesktopAvatars avatars;
    private final AppTheme.Avatar ownAvatar=new AppTheme.Avatar(null),chatAvatar=new AppTheme.Avatar(null);
    private AvatarDialog avatarDialog;
    private EmojiPicker emojiPicker;
    private final List<JList<DesktopStore.Peer>> avatarLists=new ArrayList<>();
    private final Map<String,AppTheme.Avatar> detailAvatars=new HashMap<>();
    private final Map<String,JDialog> avatarDetails=new HashMap<>();
    private final Map<String,Runnable> detailTextRefresh=new HashMap<>();
    private long avatarEditorGeneration;
    private final LanDiscovery discovery = new LanDiscovery();
    private final List<Runnable> translations = new ArrayList<>();
    private final DefaultListModel<DesktopStore.Peer> historyModel = new DefaultListModel<>();
    private final DefaultListModel<LanDiscovery.Nearby> nearbyModel = new DefaultListModel<>();
    private final Map<String, LanDiscovery.Nearby> discovered = new LinkedHashMap<>();
    private final JList<DesktopStore.Peer> history = new JList<>(historyModel);
    private final JList<LanDiscovery.Nearby> nearby = new JList<>(nearbyModel);
    private final MessagePane transcript = new MessagePane();
    private final JTextArea composer = new JTextArea(3, 30), addresses = new JTextArea(4, 30);
    private final JTextArea feedback = new JTextArea(2, 40);
    private final JLabel status = plainLabel(""), chatTitle = plainLabel("");
    private final JLabel composerNotice=plainLabel("");
    private final JButton send = new JButton(),sendFile=new JButton(),sendPhoto=new JButton(),attach=new JButton(),emoji=new JButton();
    private final java.util.concurrent.ThreadPoolExecutor attachmentWorker=new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.ArrayBlockingQueue<>(16),r->{Thread t=new Thread(r,"attachment-ui");t.setDaemon(true);return t;},new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    private final Map<String,java.awt.image.BufferedImage> thumbnails=new LinkedHashMap<>();
    private final Set<String> loadingThumbnails=new HashSet<>();
    private final LinkedHashSet<String> failedThumbnails=new LinkedHashSet<>();
    private final Set<String> pendingRetries=new HashSet<>();
    private final JTextField nickname = new JTextField(24);
    private final JTabbedPane tabs = new JTabbedPane();
    private final javax.swing.Timer draftTimer;
    private final javax.swing.Timer localeTimer;
    private final ReadVisibility readVisibility=new ReadVisibility();
    private final javax.swing.Timer readVisibilityTimer;
    private final Map<JDialog, List<Runnable>> dialogTranslations = new LinkedHashMap<>();
    record LanguageOption(String tag, String label) { @Override public String toString() { return label; } }
    private final JComboBox<LanguageOption> languages = new JComboBox<>();
    private final Map<Component, Font> baseFonts = new WeakHashMap<>();
    private DesktopClient.State state;
    private String selected, nicknameValue;
    private boolean updatingSelection, loadingDraft, shuttingDown;
    private long conversationGeneration;
    private List<DesktopStore.Message> renderedMessages;
    private List<TransferProgress> renderedProgress = List.of();
    private List<AttachmentBatchQueue.RetryState> renderedRetryStates=List.of();
    private List<Boolean> renderedRetryBatches=List.of();
    private List<TransferPath> renderedPaths=List.of();
    private JDialog requestDialog;
    private PhotoViewer photoViewer;
    private SecurityDialog securityDialog;
    private final Map<String,JDialog> informationDialogs = new HashMap<>();
    private DesktopClient.Request pendingRequest;
    private JTextArea requestDescription;
    private final List<JButton> requestChoices = new ArrayList<>();
    private UiText feedbackText = UiText.EMPTY;
    private UiText bluetoothText = UiText.of("bluetoothUnavailable");
    private final JTextField search = new JTextField();
    private final Map<String, DesktopStore.Message> summaries = new HashMap<>();
    private float fontScale = 1;
    private final DefaultListModel<DesktopBluetooth.Device> bluetoothModel = new DefaultListModel<>();
    private final JList<DesktopBluetooth.Device> bluetoothDevices = new JList<>(bluetoothModel);
    private final JButton bluetoothScan = new JButton();
    private final JTextArea bluetoothStatus = new JTextArea();
    private final java.util.concurrent.ExecutorService bluetoothWorker = java.util.concurrent.Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "wozai-bluetooth-ui"); t.setDaemon(true); return t; });
    private long scanGeneration;
    private boolean scanning, translating;
    private DesktopBluetooth.Inquiry bluetoothInquiry;
    @FunctionalInterface interface InquiryFactory { DesktopBluetooth.Inquiry open() throws IOException; }
    private final InquiryFactory inquiryFactory;

    DesktopWindow(DesktopStore store, DesktopIdentity.Identity identity, Path dataPath) throws IOException {
        this(store, identity, dataPath, DesktopBluetooth::openInquiry);
    }
    DesktopWindow(DesktopStore store, DesktopIdentity.Identity identity, Path dataPath, InquiryFactory inquiryFactory) throws IOException {
        this(store,identity,dataPath,inquiryFactory,DesktopLocale::systemDisplayLocale);
    }
    DesktopWindow(DesktopStore store, DesktopIdentity.Identity identity, Path dataPath, InquiryFactory inquiryFactory, java.util.function.Supplier<Locale> systemLocale) throws IOException {
        this.inquiryFactory = inquiryFactory;
        this.store = store; this.identity = identity;
        String language = store.language();
        AppTheme.install(store.setting("theme", "light").equals("dark"));
        strings = new Strings(language,systemLocale); nicknameValue = store.nickname();
        setIconImages(AppIcons.load());
        client = new DesktopClient(store, identity, this);
        mesh = new PublicMesh(dataPath.resolve("Mesh"), this::renderMesh);
        avatars = new DesktopAvatars(client::avatar,this::refreshAvatarViews);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(760, 540)); setSize(1060, 730); setLocationByPlatform(true);
        draftTimer = new javax.swing.Timer(450, e -> saveDraft()); draftTimer.setRepeats(false);
        tabs.setTabPlacement(JTabbedPane.BOTTOM);
        buildChat(); buildPublicMesh(); buildNearby(); buildSettings(dataPath);
        tabs.addChangeListener(event -> renderMesh());
        readVisibilityTimer=new javax.swing.Timer(250,e->{
            boolean eligible=isFocused()&&isShowing()&&tabs.getSelectedIndex()==0&&selected!=null&&client.canObserveMessages(selected)&&!shuttingDown;
            List<String> ids=readVisibility.update(selected,eligible?transcript.visibleIncomingText():List.of(),eligible,System.nanoTime());
            if(!ids.isEmpty())handle(client.observedMessages(selected,ids),"storageFailure");
        });
        addWindowFocusListener(new WindowAdapter(){public void windowLostFocus(WindowEvent e){readVisibilityTimer.stop();readVisibility.clear();}public void windowGainedFocus(WindowEvent e){readVisibility.clear();readVisibilityTimer.start();}});

        add(tabs, BorderLayout.CENTER);
        feedback.setBackground(AppTheme.tonal); feedback.setForeground(AppTheme.accent); feedback.setFont(feedback.getFont().deriveFont(13f)); feedback.setEditable(false); feedback.setLineWrap(true); feedback.setWrapStyleWord(true); feedback.setMargin(new Insets(8, 16, 8, 16)); feedback.setVisible(false);
        translations.add(() -> feedback.getAccessibleContext().setAccessibleName(strings.text("feedback"))); add(feedback, BorderLayout.SOUTH);
        localeTimer = new javax.swing.Timer(1000, e -> refreshSystemLanguage()); localeTimer.start();
        addWindowListener(new WindowAdapter() {
            public void windowClosing(WindowEvent e) { shutdown(); }
            public void windowActivated(WindowEvent e) { refreshSystemLanguage(); }
        });
        getRootPane().registerKeyboardAction(e -> shutdown(),KeyStroke.getKeyStroke(KeyEvent.VK_Q,InputEvent.CTRL_DOWN_MASK),JComponent.WHEN_IN_FOCUSED_WINDOW);
        getRootPane().registerKeyboardAction(e -> tabs.setSelectedIndex(0), KeyStroke.getKeyStroke(KeyEvent.VK_1, InputEvent.CTRL_DOWN_MASK), JComponent.WHEN_IN_FOCUSED_WINDOW);
        getRootPane().registerKeyboardAction(e -> tabs.setSelectedIndex(1), KeyStroke.getKeyStroke(KeyEvent.VK_2, InputEvent.CTRL_DOWN_MASK), JComponent.WHEN_IN_FOCUSED_WINDOW);
        getRootPane().registerKeyboardAction(e -> tabs.setSelectedIndex(2), KeyStroke.getKeyStroke(KeyEvent.VK_3, InputEvent.CTRL_DOWN_MASK), JComponent.WHEN_IN_FOCUSED_WINDOW);
        nearby.setCellRenderer(plainRenderer()); history.setCellRenderer(new HistoryRenderer());
        SwingUtilities.updateComponentTreeUI(this); styleNavigation();
        translations.add(() -> { history.getAccessibleContext().setAccessibleName(strings.text("chats")); nearby.getAccessibleContext().setAccessibleName(strings.text("nearby")); nearby.getAccessibleContext().setAccessibleDescription(strings.text("deviceCount", nearbyModel.size())); });
        translate(); scaleFonts(getContentPane(),fontScale); transcript.scale(fontScale); client.refresh();
    }
    private static JLabel plainLabel(String text) { JLabel label = new JLabel(text); label.putClientProperty("html.disable", true); return label; }
    private static DefaultListCellRenderer plainRenderer() { return new DefaultListCellRenderer() {
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
            putClientProperty("html.disable", true); super.getListCellRendererComponent(list, value, index, selected, focused);
            setBorder(BorderFactory.createEmptyBorder(10, 8, 10, 8)); return this;
        }
    }; }
    private JLabel label(String key) { JLabel label = plainLabel(strings.text(key)); translations.add(() -> label.setText(strings.text(key))); return label; }
    private JButton button(String key, Runnable action) { return button(key, action, translations); }
    private JButton button(String key, Runnable action, List<Runnable> targets) {
        JButton button = new JButton() { public Dimension getPreferredSize() { Dimension size=super.getPreferredSize(); size.height=Math.max(44,size.height); return size; } }; Runnable render = () -> button.setText(strings.text(key)); targets.add(render); render.run(); button.addActionListener(e -> action.run()); return button;
    }
    private static JPanel padded(LayoutManager layout) { JPanel panel = new JPanel(layout); panel.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16)); return panel; }
    private JTextArea note(String key) { return note(key, translations); }
    private JTextArea note(String key, List<Runnable> targets, Object... arguments) {
        JTextArea note = new JTextArea(); note.setEditable(false); note.setLineWrap(true); note.setWrapStyleWord(true); note.setOpaque(false);
        Runnable render = () -> note.setText(strings.text(key, arguments)); targets.add(render); render.run(); return note;
    }
    private void tab(JPanel panel, String key) { int index = tabs.getTabCount(); tabs.addTab("", AppTheme.icon(key.equals("chats") ? "chat_bubble" : key.equals("nearby") ? "wifi_tethering" : "settings"), panel); translations.add(() -> tabs.setTitleAt(index, strings.text(key))); }
    private void buildChat() {
        JPanel chat = padded(new BorderLayout(8, 12));
        JPanel top = new JPanel(new BorderLayout(12,0)); JPanel title=new JPanel(new GridLayout(2,1,0,4)); title.add(chatTitle); status.setForeground(AppTheme.muted); status.setFont(status.getFont().deriveFont(12f)); title.add(status); top.add(title,BorderLayout.CENTER);
        chatAvatar.setName("avatar.header");JButton details=new JButton();details.setLayout(new BorderLayout());details.add(chatAvatar);details.setPreferredSize(new Dimension(56,56));details.putClientProperty("JButton.buttonType","toolBarButton");details.addActionListener(e->peerDetails());translations.add(()->{details.setToolTipText(strings.text("avatarDetails"));details.getAccessibleContext().setAccessibleName(strings.text("avatarDetails"));});top.add(details,BorderLayout.LINE_START);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        actions.add(button("findNearby", this::showDevices));
        actions.add(button("reconnect", this::reconnect));
        JPopupMenu menu = new JPopupMenu();
        JMenuItem verify=new JMenuItem();verify.setIcon(AppTheme.icon("lock"));translations.add(()->verify.setText(strings.text("verifyIdentity")));verify.addActionListener(e->openVerification());menu.add(verify);
        JMenuItem clear = new JMenuItem(), revoke = new JMenuItem();
        translations.add(() -> { clear.setText(strings.text("clear")); revoke.setText(strings.text("revoke")); menu.applyComponentOrientation(orientation()); });
        clear.addActionListener(e -> { if (selected != null && confirm("clearConfirm")) handle(client.clear(selected), "storageFailure"); });
        revoke.addActionListener(e -> { if (selected != null && confirm("revokeConfirm")) handle(client.revoke(selected), "storageFailure"); });
        JMenuItem diagnostics=new JMenuItem();translations.add(()->diagnostics.setText(strings.text("transferDiagnostics")));
        diagnostics.addActionListener(e -> copyDiagnostics()); menu.add(diagnostics);
        for(String action:List.of("pause","resume","cancel")){String key=action.equals("pause")?"attachmentBatchPause":action.equals("resume")?"attachmentBatchResume":"attachmentBatchCancel";JMenuItem item=new JMenuItem();translations.add(()->item.setText(strings.text(key)));item.addActionListener(e->{if(selected!=null)handle(client.batchAction(selected,action),"attachmentFailed");});menu.add(item);}
        JMenuItem disconnect=new JMenuItem(); translations.add(() -> disconnect.setText(strings.text("disconnect"))); disconnect.addActionListener(e -> handle(client.disconnect(),"error")); menu.add(disconnect); menu.addSeparator(); menu.add(clear); menu.add(revoke);
        JButton more = new JButton(AppTheme.icon("more_vert")); more.setPreferredSize(new Dimension(44,44)); translations.add(() -> { more.setToolTipText(strings.text("more")); more.getAccessibleContext().setAccessibleName(strings.text("more")); });
        more.addActionListener(e -> menu.show(more, 0, more.getHeight())); actions.add(more);
        top.add(actions, BorderLayout.LINE_END); chatTitle.setFont(chatTitle.getFont().deriveFont(Font.BOLD,20f)); chat.add(top, BorderLayout.NORTH);

        translations.add(() -> transcript.getAccessibleContext().setAccessibleName(strings.text("messages")));
        JScrollPane messageScroll = AppTheme.scroll(transcript);messageScroll.getViewport().addChangeListener(e->readVisibility.clear()); chat.add(messageScroll, BorderLayout.CENTER);
        JPanel input = new JPanel(new BorderLayout(8, 6));
        send.putClientProperty("wozai.round",true);AppTheme.primary(send);send.setIcon(AppTheme.icon("send"));send.setPreferredSize(new Dimension(48,48));
        composer.setLineWrap(true); composer.setWrapStyleWord(true); composer.setMargin(new Insets(8,8,8,8));
        translations.add(() -> { composer.getAccessibleContext().setAccessibleName(strings.text("composer")); composer.getAccessibleContext().setAccessibleDescription(strings.text("sendHint")); send.setToolTipText(strings.text("send"));send.getAccessibleContext().setAccessibleName(strings.text("send")); });
        send.addActionListener(e -> sendMessage()); composer.setRows(1); composer.setBackground(AppTheme.surface); composer.setBorder(BorderFactory.createEmptyBorder(8,8,8,8));
        JScrollPane editor=new JScrollPane(composer); editor.setBorder(BorderFactory.createEmptyBorder()); editor.setOpaque(false); editor.getViewport().setOpaque(false); composer.setOpaque(false);
        JPanel capsule=new AppTheme.SurfacePanel(new BorderLayout(4,0));capsule.setBorder(BorderFactory.createEmptyBorder(2,4,2,4));capsule.add(editor,BorderLayout.CENTER);
        emoji.setIcon(AppTheme.icon("emoji_emotions"));attach.setIcon(AppTheme.icon("attach_file"));
        for(JButton control:new JButton[]{emoji,attach}){control.setPreferredSize(new Dimension(44,44));control.putClientProperty("JButton.buttonType","toolBarButton");}
        translations.add(()->{emoji.setToolTipText(strings.text("emoji"));emoji.getAccessibleContext().setAccessibleName(strings.text("emoji"));attach.setToolTipText(strings.text("attachments"));attach.getAccessibleContext().setAccessibleName(strings.text("attachments"));});
        capsule.add(emoji,BorderLayout.LINE_START);capsule.add(attach,BorderLayout.LINE_END);input.add(capsule,BorderLayout.CENTER);
        JPanel sendHolder=new JPanel(new BorderLayout());sendHolder.setOpaque(false);sendHolder.add(send,BorderLayout.SOUTH);input.add(sendHolder,BorderLayout.LINE_END);
        emoji.addActionListener(e -> {
            String target = selected;
            openEmoji(composer, () -> Objects.equals(target, selected) && composer.isEnabled());
        });
        composer.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "send");
        composer.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "insert-break");
        composer.getActionMap().put("send", new AbstractAction() { public void actionPerformed(ActionEvent e) { sendMessage(); } });
        composer.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { change(); } public void removeUpdate(DocumentEvent e) { change(); } public void changedUpdate(DocumentEvent e) { change(); }
            private void change() { composer.setRows(Math.max(1,Math.min(4,composer.getLineCount()))); composer.getParent().getParent().getParent().revalidate(); if (!loadingDraft) draftTimer.restart(); if (state != null) renderState(); }
        });
        JPanel attachments=new JPanel(new FlowLayout(FlowLayout.LEADING,8,0));attachments.setOpaque(false);
        translations.add(()->{sendFile.setText(strings.text("sendFile"));sendPhoto.setText(strings.text("sendPhoto"));sendFile.setToolTipText(strings.text("attachmentHintV2"));sendPhoto.setToolTipText(strings.text("attachmentHintV2"));sendFile.getAccessibleContext().setAccessibleName(strings.text("sendFile"));sendPhoto.getAccessibleContext().setAccessibleName(strings.text("sendPhoto"));});
        sendFile.addActionListener(e->chooseAttachment(false));sendPhoto.addActionListener(e->chooseAttachment(true));sendFile.setIcon(AppTheme.icon("description"));sendPhoto.setIcon(AppTheme.icon("photo"));attachments.add(sendPhoto);attachments.add(sendFile);
        JPopupMenu attachmentMenu=new JPopupMenu();attachmentMenu.add(attachments);JLabel capacity=label("attachmentHintV2");capacity.setBorder(BorderFactory.createEmptyBorder(8,12,8,12));capacity.setForeground(AppTheme.muted);attachmentMenu.add(capacity);attach.addActionListener(e->attachmentMenu.show(attach,Math.min(0,attach.getWidth()-attachmentMenu.getPreferredSize().width),-attachmentMenu.getPreferredSize().height));
        sendFile.addActionListener(e->attachmentMenu.setVisible(false));sendPhoto.addActionListener(e->attachmentMenu.setVisible(false));
        ((javax.swing.text.AbstractDocument)composer.getDocument()).setDocumentFilter(new DraftDocumentFilter(()->notice(UiText.of("draftEditTooLarge",TextLimits.DRAFT_BYTES))));
        composerNotice.setForeground(AppTheme.muted);JPanel composerArea=new JPanel(new BorderLayout());composerArea.setOpaque(false);composerArea.add(input,BorderLayout.CENTER);composerArea.add(composerNotice,BorderLayout.SOUTH);
        chat.add(composerArea, BorderLayout.SOUTH);
        history.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        history.addListSelectionListener(e -> { if (!e.getValueIsAdjusting() && !updatingSelection) select(history.getSelectedValue()); });
        JPanel conversations = padded(new BorderLayout(0,16));
        search.putClientProperty("JTextField.placeholderText", strings.text("searchChats")); search.putClientProperty("JTextField.leadingIcon", AppTheme.icon("search"));
        search.setPreferredSize(new Dimension(220,48)); translations.add(() -> { search.putClientProperty("JTextField.placeholderText",strings.text("searchChats")); search.getAccessibleContext().setAccessibleName(strings.text("searchChats")); });
        search.getDocument().addDocumentListener(new DocumentListener() { public void insertUpdate(DocumentEvent e) { refreshHistory(); } public void removeUpdate(DocumentEvent e) { refreshHistory(); } public void changedUpdate(DocumentEvent e) { refreshHistory(); } });
        conversations.add(search,BorderLayout.NORTH); JScrollPane historyScroll=AppTheme.scroll(history); conversations.add(historyScroll,BorderLayout.CENTER);
        JButton newChat=button("newChat", this::showDevices); newChat.setIcon(AppTheme.icon("add")); AppTheme.primary(newChat); newChat.setPreferredSize(new Dimension(150,48)); conversations.add(newChat,BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, conversations, chat); split.setDividerLocation(310); split.setResizeWeight(0.28); split.setBorder(BorderFactory.createEmptyBorder());
        JPanel page = new JPanel(new BorderLayout()); page.add(split); tab(page, "chats");
    }
    private void openEmoji(JTextArea input, java.util.function.BooleanSupplier current) {
        if (emojiPicker != null && emojiPicker.isDisplayable()) { emojiPicker.toFront(); return; }
        try {
            EmojiPicker picker = new EmojiPicker(this, strings, store.setting("emojiRecent", ""),
                    value -> handle(client.setting("emojiRecent", value), "emojiRecentFailed"),
                    value -> { if (current.getAsBoolean()) input.replaceSelection(value); });
            emojiPicker = picker;
            picker.addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent event) {
                    emojiPicker = null;
                    if (current.getAsBoolean()) input.requestFocusInWindow();
                }
            });
            picker.setVisible(true);
        } catch (IOException failure) { notice("emojiLoadFailed"); }
    }

    private void buildPublicMesh() {
        JPanel page = padded(new BorderLayout(10, 12));
        JPanel header = new JPanel(new BorderLayout(0, 5));
        header.add(label("nearby"), BorderLayout.NORTH);
        header.add(note("meshPublic"));
        header.add(meshStatus, BorderLayout.SOUTH);
        page.add(header, BorderLayout.NORTH);
        meshHistory.setEditable(false);
        meshHistory.setLineWrap(true);
        meshHistory.setWrapStyleWord(true);
        meshHistory.setMargin(new Insets(12, 12, 12, 12));
        meshHistory.setName("mesh.history");
        meshScroll = AppTheme.scroll(meshHistory);
        page.add(meshScroll);
        JPanel footer = new JPanel(new BorderLayout(8, 0));
        meshInput.setLineWrap(true);
        meshInput.setWrapStyleWord(true);
        meshInput.setName("mesh.input");
        translations.add(() -> meshInput.getAccessibleContext().setAccessibleName(strings.text("meshInput")));
        footer.add(AppTheme.scroll(meshInput));
        footer.add(button("emoji", () -> openEmoji(meshInput, () -> tabs.getSelectedIndex() == 1)), BorderLayout.LINE_START);
        meshSend = button("send", this::sendMesh);
        AppTheme.primary(meshSend);
        footer.add(meshSend, BorderLayout.LINE_END);
        meshInput.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "sendMesh");
        meshInput.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "insert-break");
        meshInput.getActionMap().put("sendMesh", new AbstractAction() {
            public void actionPerformed(ActionEvent event) { sendMesh(); }
        });
        meshInput.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent event) { updateMeshSend(); }
            public void removeUpdate(DocumentEvent event) { updateMeshSend(); }
            public void changedUpdate(DocumentEvent event) { updateMeshSend(); }
        });
        page.add(footer, BorderLayout.SOUTH);
        tab(page, "nearby");
        updateMeshSend();
    }

    private void updateMeshSend() {
        meshSend.setEnabled(!meshSending && mesh.running() && PublicMesh.canSend(meshInput.getText(), nicknameValue));
    }

    private void sendMesh() {
        if (!meshSend.isEnabled()) return;
        String draft = meshInput.getText();
        meshSending = true;
        updateMeshSend();
        mesh.send(draft, nicknameValue).whenComplete((accepted, error) -> SwingUtilities.invokeLater(() -> {
            meshSending = false;
            if (Boolean.TRUE.equals(accepted) && draft.equals(meshInput.getText())) meshInput.setText("");
            if (!Boolean.TRUE.equals(accepted)) notice("meshSendFailed");
            updateMeshSend();
        }));
    }

    private void renderMesh() {
        if (shuttingDown || tabs.getSelectedIndex() != 1) return;
        PublicMesh.Snapshot state = mesh.snapshot();
        meshStatus.setText(strings.text(state.running() ? "meshLooking" : state.starting() ? "meshStarting" : "meshOff")
                + " · " + strings.text("deviceCount", state.neighbors()));
        updateMeshSend();
        if (meshRendered.equals(state.messages()) && Objects.equals(meshLocale, strings.locale())) return;
        meshRendered = state.messages();
        meshLocale = strings.locale();
        JScrollBar bar = meshScroll.getVerticalScrollBar();
        int offset = bar.getValue();
        boolean follow = bar.getMaximum() - bar.getVisibleAmount() - offset < 25;
        var text = new StringBuilder();
        var zone = java.time.ZoneId.systemDefault();
        java.time.LocalDate previousDay = null;
        for (PublicMesh.Message message : meshRendered) {
            Date timestamp = new Date(message.time());
            var day = timestamp.toInstant().atZone(zone).toLocalDate();
            if (!day.equals(previousDay)) {
                text.append(strings.text("messageDate", timestamp)).append("\n\n");
                previousDay = day;
            }
            text.append(message.own() ? strings.text("meshMe") : message.nickname())
                    .append("  ").append(strings.text("messageTime", timestamp));
            if (message.own()) text.append(" · ").append(strings.text(message.status()));
            text.append('\n').append(message.body()).append("\n\n");
        }
        meshHistory.setText(text.toString());
        SwingUtilities.invokeLater(() -> bar.setValue(follow ? bar.getMaximum() : offset));
    }

    private void buildNearby() {
        JPanel page = padded(new BorderLayout(12, 12));
        JTabbedPane transports=new JTabbedPane();
        JPanel lan=padded(new BorderLayout(12,12)); JPanel controls=new JPanel(new BorderLayout(8,12));
        controls.add(note("nearbyHint"),BorderLayout.NORTH); JPanel buttons=new JPanel(new FlowLayout(FlowLayout.LEADING,8,0));
        buttons.add(button("direct",this::direct)); buttons.add(button("lanDiagnostics",this::copyDiagnostics)); controls.add(buttons,BorderLayout.CENTER);
        addresses.setEditable(false); addresses.setLineWrap(true); addresses.setWrapStyleWord(true); addresses.setMargin(new Insets(12,12,12,12));
        translations.add(() -> addresses.getAccessibleContext().setAccessibleName(strings.text("myAddress"))); controls.add(new JScrollPane(addresses),BorderLayout.SOUTH); lan.add(controls,BorderLayout.NORTH);
        nearby.setSelectionMode(ListSelectionModel.SINGLE_SELECTION); lan.add(AppTheme.scroll(nearby));
        JButton connect=button("connect", () -> { var peer=nearby.getSelectedValue(); if(peer!=null) connect(peer.endpoint(),peer.id()); }); AppTheme.primary(connect); lan.add(connect,BorderLayout.SOUTH);
        JPanel bt=padded(new BorderLayout(12,12)); JPanel btTop=new JPanel(new BorderLayout(8,12)); btTop.add(note(DesktopPlatform.key("bluetoothHint")),BorderLayout.NORTH);
        JPanel btButtons=new JPanel(new FlowLayout(FlowLayout.LEADING,8,0)); bluetoothScan.addActionListener(e -> scanBluetooth());
        btButtons.add(bluetoothScan); btButtons.add(button(DesktopPlatform.key("bluetoothSettings"),this::openBluetoothSettings)); btTop.add(btButtons,BorderLayout.CENTER);
        bluetoothStatus.setEditable(false); bluetoothStatus.setOpaque(false); bluetoothStatus.setLineWrap(true); bluetoothStatus.setWrapStyleWord(true); bluetoothStatus.setRows(3); btTop.add(bluetoothStatus,BorderLayout.SOUTH); bt.add(btTop,BorderLayout.NORTH);
        bluetoothDevices.setSelectionMode(ListSelectionModel.SINGLE_SELECTION); bluetoothDevices.setCellRenderer(new DefaultListCellRenderer() {
            public Component getListCellRendererComponent(JList<?> list,Object value,int index,boolean selected,boolean focused) {
                super.getListCellRendererComponent(list,value,index,selected,focused); putClientProperty("html.disable",true); var d=(DesktopBluetooth.Device)value;
                setText(strings.text("bluetoothDeviceDescription", d.name(), d.address(), strings.text(d.paired()?"paired":"discovered"))); setBorder(BorderFactory.createEmptyBorder(16,12,16,12)); return this;
            }
        }); bt.add(AppTheme.scroll(bluetoothDevices));
        JButton btConnect=button("connect", () -> { var device=bluetoothDevices.getSelectedValue(); if(device!=null) connect("bluetooth:"+device.address(),null); }); AppTheme.primary(btConnect); bt.add(btConnect,BorderLayout.SOUTH);
        transports.addTab("",AppTheme.icon("wifi_tethering"),lan); transports.addTab("",AppTheme.icon("bluetooth"),bt);
        translations.add(() -> { transports.setTitleAt(0,strings.text("lan")); transports.setTitleAt(1,strings.text("bluetooth")); refreshBluetoothText(); });
        page.add(transports);
        devicesDialog = new JDialog(this, false);
        devicesDialog.setDefaultCloseOperation(HIDE_ON_CLOSE);
        devicesDialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { if (scanning) stopBluetoothScan(); }
        });
        devicesDialog.setContentPane(page);
        devicesDialog.setSize(700, 500);
        translations.add(() -> devicesDialog.setTitle(strings.text("findNearby")));
        refreshBluetoothStatus();
    }
    private void buildSettings(Path path) throws IOException {
        JPanel page=new JPanel(new BorderLayout()); ResponsiveColumn content=new ResponsiveColumn();
        content.add(section("deviceSection")); nickname.setText(nicknameValue);
        JButton editAvatar=new JButton();editAvatar.setName("avatar.edit");editAvatar.setLayout(new BorderLayout());ownAvatar.setPreferredSize(new Dimension(56,56));editAvatar.add(ownAvatar);editAvatar.setPreferredSize(new Dimension(72,64));editAvatar.addActionListener(e->openAvatarEditor());translations.add(()->{editAvatar.setToolTipText(strings.text("avatarChange"));editAvatar.getAccessibleContext().setAccessibleName(strings.text("avatarChange"));ownAvatar.getAccessibleContext().setAccessibleName(strings.text("avatar"));});content.add(settingRow("avatar",editAvatar,button("avatarChange",this::openAvatarEditor)));
        content.add(settingRow("nickname",nickname,button("save",this::saveNickname)));
        content.add(section("appearanceSection"));
        translations.add(() -> {
            DefaultComboBoxModel<LanguageOption> model = new DefaultComboBoxModel<>();
            model.addElement(new LanguageOption(LanguageRegistry.SYSTEM, strings.text("systemLanguage")));
            for (var language : LanguageRegistry.languages()) model.addElement(new LanguageOption(language.tag, language.nativeName));
            languages.setModel(model);
            for (int i = 0; i < model.getSize(); i++) if (model.getElementAt(i).tag().equals(strings.selection())) languages.setSelectedIndex(i);
        });
        content.add(settingRow("language",languages,null)); languages.addActionListener(e -> {
            if (translating || !languages.isEnabled() || !(languages.getSelectedItem() instanceof LanguageOption language)) return;
            String previous = strings.selection();
            languages.setEnabled(false);
            client.setting("language", language.tag()).whenComplete((ignored, failure) -> SwingUtilities.invokeLater(() -> {
                if (failure == null) strings.language(language.tag());
                else strings.language(previous);
                translate(); languages.setEnabled(true);
                if (failure != null) notice("settingsSaveFailed");
            }));
        });
        JComboBox<String> sizes=new JComboBox<>();
        translations.add(() -> { sizes.setModel(new DefaultComboBoxModel<>(new String[]{strings.text("normal"),strings.text("large"),strings.text("largest")})); sizes.setSelectedIndex(fontScale==1?0:fontScale==1.25f?1:2); });
        content.add(settingRow("fontSize",sizes,null));
        sizes.addActionListener(e -> { if(translating||sizes.getSelectedIndex()<0)return; fontScale=new float[]{1,1.25f,1.5f}[sizes.getSelectedIndex()]; scaleFonts(getContentPane(),fontScale); if(securityDialog!=null)scaleFonts(securityDialog.getContentPane(),fontScale); transcript.scale(fontScale); renderedMessages=null; renderMessages(); handle(client.setting("textSize",Integer.toString(sizes.getSelectedIndex())),"storageFailure"); });
        fontScale=new float[]{1,1.25f,1.5f}[Math.max(0,Math.min(2,Integer.parseInt(store.setting("textSize","0"))))];
        JComboBox<String> themes=new JComboBox<>(); translations.add(() -> { themes.setModel(new DefaultComboBoxModel<>(new String[]{strings.text("lightTheme"),strings.text("darkTheme")})); themes.setSelectedIndex(AppTheme.dark?1:0); });
        content.add(settingRow("theme",themes,null));
        themes.addActionListener(e -> { if(translating)return; boolean dark=themes.getSelectedIndex()==1; if(dark==AppTheme.dark)return; AppTheme.install(dark); SwingUtilities.updateComponentTreeUI(this); styleNavigation(); AppTheme.refreshPrimary(getContentPane()); refreshThemeColors(); if(securityDialog!=null)securityDialog.refreshTheme(); renderedMessages=null; renderMessages(); handle(client.setting("theme",dark?"dark":"light"),"storageFailure"); repaint(); });
        JCheckBox receipts=new JCheckBox();receipts.setOpaque(false);receipts.setSelected(client.readReceiptsEnabled());translations.add(()->receipts.setText(strings.text("readReceipts")));
        receipts.addActionListener(e->{readVisibility.clear();receipts.setEnabled(false);client.setReadReceiptsEnabled(receipts.isSelected()).whenComplete((v,error)->SwingUtilities.invokeLater(()->{receipts.setEnabled(true);receipts.setSelected(client.readReceiptsEnabled());if(error!=null)notice("settingsSaveFailed");}));});content.add(receipts);content.add(note("readReceiptsSummary",translations));
        content.add(section("connectionsSection")); content.add(settingAction("trustedDevices",this::manageTrust));
        content.add(settingAction("attachmentQuota",()->{long[] choices={16,32,64,128};String[] labels=new String[choices.length];String current="";for(int i=0;i<choices.length;i++){labels[i]=strings.text("attachmentQuotaGiB",choices[i]);if(client.attachmentQuota()==choices[i]*1024*1024*1024)current=labels[i];}Object result=JOptionPane.showInputDialog(this,strings.text("attachmentQuota"),strings.text("attachmentQuota"),JOptionPane.PLAIN_MESSAGE,null,labels,current);for(int i=0;i<labels.length;i++)if(labels[i].equals(result)){handle(client.attachmentQuota(choices[i]*1024*1024*1024),"attachmentQuotaInUse");break;}}));
        content.add(section("dataLocation")); JTextArea data=new JTextArea(path.toString()); data.setEditable(false); data.setLineWrap(true); data.setWrapStyleWord(false); data.setOpaque(false); data.setBorder(BorderFactory.createEmptyBorder(0,4,0,4)); translations.add(() -> data.getAccessibleContext().setAccessibleName(strings.text("dataLocation"))); content.add(data);
        content.add(note("dataSummary")); content.add(settingAction("openData", () -> { try { Desktop.getDesktop().open(path.toFile()); } catch(Exception e) { notice("openDataFailed"); } }));
        content.add(section("appSection")); content.add(settingAction("help", () -> information("help",DesktopPlatform.key("helpBody")))); content.add(settingAction("about", () -> information("about",DesktopPlatform.key("aboutBody"))));
        content.add(note(DesktopPlatform.key("version"), translations, LanguageRegistry.VERSION)); page.add(AppTheme.scroll(content)); tab(page,"settings");
    }
    private JLabel section(String key) { JLabel heading=label(key); heading.setFont(heading.getFont().deriveFont(Font.BOLD,14f)); heading.putClientProperty("wozai.muted",true); heading.setForeground(AppTheme.muted); heading.setBorder(BorderFactory.createEmptyBorder(16,4,2,0)); return heading; }
    private JPanel settingRow(String key,JComponent control,JButton action) {
        JLabel name=label(key); name.setLabelFor(control); JPanel row=new JPanel(new BorderLayout(16,0)) {
            public Dimension getPreferredSize() { int height=Math.max(44,Math.max(name.getFontMetrics(name.getFont()).getHeight(),control.getPreferredSize().height)+8); return new Dimension(500,height); }
            public void doLayout() { FontMetrics metrics=name.getFontMetrics(name.getFont()); name.setPreferredSize(new Dimension(Math.max(150,metrics.stringWidth(name.getText())+8),metrics.getHeight())); super.doLayout(); }
        };
        row.add(name,BorderLayout.LINE_START); JPanel value=new JPanel(new BorderLayout(8,0)); value.add(control); if(action!=null) { action.setPreferredSize(new Dimension(Math.max(80,action.getPreferredSize().width),44)); value.add(action,BorderLayout.LINE_END); } row.add(value);
        control.getAccessibleContext().setAccessibleName(strings.text(key)); translations.add(() -> control.getAccessibleContext().setAccessibleName(strings.text(key))); return row;
    }
    private JButton settingAction(String key,Runnable action) { JButton control=button(key,action); control.setHorizontalAlignment(SwingConstants.LEADING); control.setMargin(new Insets(12,16,12,16)); return control; }
    private ComponentOrientation orientation() { return strings.rtl() ? ComponentOrientation.RIGHT_TO_LEFT : ComponentOrientation.LEFT_TO_RIGHT; }
    private void registerDialog(JDialog dialog, List<Runnable> targets, String titleKey) {
        targets.add(() -> dialog.setTitle(strings.text(titleKey)));
        dialogTranslations.put(dialog, targets);
        dialog.addWindowListener(new WindowAdapter() { public void windowClosed(WindowEvent e) { dialogTranslations.remove(dialog); } });
        targets.forEach(Runnable::run); dialog.applyComponentOrientation(orientation());
    }
    private void information(String titleKey, String bodyKey) {
        JDialog dialog = informationDialogs.get(titleKey);
        if (dialog == null) {
            dialog = new JDialog(this, false); dialog.setDefaultCloseOperation(HIDE_ON_CLOSE); informationDialogs.put(titleKey, dialog);
            List<Runnable> targets = new ArrayList<>();
            JDialog info = dialog; ResponsiveColumn content = new ResponsiveColumn();
            content.add(note(bodyKey, targets, LanguageRegistry.VERSION));
            JPanel root = padded(new BorderLayout(0, 16)); root.add(AppTheme.scroll(content));
            JPanel footer = new JPanel(new FlowLayout(FlowLayout.TRAILING)); footer.add(button("gotIt", () -> info.setVisible(false), targets)); root.add(footer, BorderLayout.SOUTH);
            dialog.add(root); dialog.setSize(600, 500); dialog.setMinimumSize(new Dimension(400, 320)); registerDialog(dialog, targets, titleKey);
        }
        SwingUtilities.updateComponentTreeUI(dialog); scaleFonts(dialog.getContentPane(), fontScale); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
    }
    private int options(String titleKey, JComponent content, List<Runnable> targets, String... optionKeys) {
        JDialog dialog = new JDialog(this, true); dialog.setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        int[] result = {-1}; JPanel body = padded(new BorderLayout(8, 16)); body.add(content);
        JPanel choices = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        for (int i = 0; i < optionKeys.length; i++) {
            int choice = i;
            choices.add(button(optionKeys[i], () -> { result[0] = choice; dialog.dispose(); }, targets));
        }
        body.add(choices, BorderLayout.SOUTH); dialog.add(body); registerDialog(dialog, targets, titleKey);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack(); scaleFonts(dialog.getContentPane(), fontScale); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
        return result[0];
    }
    private void scaleFonts(Component component, float scale) {
        // These are logical font sizes. Java2D applies monitor DPI; this factor
        // comes only from the user's independent Standard/Large/Largest choice.
        if (component.getFont() != null) { Font original = baseFonts.computeIfAbsent(component, Component::getFont); component.setFont(original.deriveFont(original.getSize2D() * scale)); }
        if (component instanceof Container container) for (Component child : container.getComponents()) scaleFonts(child, scale);
        revalidate(); repaint();
    }
    void writeTextDiagnostics(Path file) throws IOException { TextRenderingDiagnostics.write(this, file, fontScale); Files.writeString(file,"\nlanguage.selection="+strings.selection()+"\nlanguage.effective="+LanguageRegistry.resolve(strings.selection(),strings.locale()).tag+"\n",java.nio.file.StandardOpenOption.APPEND); }
    private Map<JScrollPane, Point> scrollPositions() {
        Map<JScrollPane, Point> positions = new IdentityHashMap<>();
        captureScroll(this, positions);
        for (Window window : getOwnedWindows()) captureScroll(window, positions);
        return positions;
    }
    private static void captureScroll(Component component, Map<JScrollPane, Point> positions) {
        if (component instanceof JScrollPane scroll) positions.put(scroll, scroll.getViewport().getViewPosition());
        if (component instanceof Container container) for (Component child : container.getComponents()) captureScroll(child, positions);
    }
    private void refreshSystemLanguage() { if (!shuttingDown && strings.refreshSystemLanguage()) translate(); }
    private void translate() {
        Map<JScrollPane, Point> positions = scrollPositions();
        JComponent.setDefaultLocale(DesktopLocale.swingLocale(strings.locale()));
        for (Window child : getOwnedWindows()) if (child instanceof EmojiPicker picker) picker.translate();
        setTitle(strings.text("app")); translating = true;
        try {
            translations.forEach(Runnable::run);
            dialogTranslations.forEach((dialog, targets) -> { targets.forEach(Runnable::run); dialog.applyComponentOrientation(orientation()); });
        } finally { translating = false; }
        applyComponentOrientation(orientation()); renderedMessages = null;
        feedback.setText(strings.text(feedbackText));
        updateRequestText(); refreshHistory(); nearby.repaint(); bluetoothDevices.repaint();
        if (state != null) renderState(); else { status.setText(strings.text("idle")); addresses.setText(strings.text("notListening")); chatTitle.setText(strings.text("selectChat")); }
        if (selected != null) renderMessages();
        renderMesh();
        revalidate(); repaint();
        SwingUtilities.invokeLater(() -> positions.forEach((scroll, position) -> scroll.getViewport().setViewPosition(position)));
    }
    public void changed(DesktopClient.State state) { SwingUtilities.invokeLater(() -> {
        if (shuttingDown) return; this.state = state;
        refreshHistory();
        client.summaries().whenComplete((values,error) -> SwingUtilities.invokeLater(() -> { if(error==null && this.state==state) { summaries.clear(); summaries.putAll(values); refreshHistory(); } }));
        if (selected == null && state.peer() != null && state.phase().equals("ready")) select(state.peer());
        if (requestDialog != null && !state.phase().equals("consent")) { requestDialog.dispose(); requestDialog = null; }
        renderState(); renderMessages();
    }); }
    private void renderState() {
        boolean encrypted = state.peer()!=null && state.phase().equals("ready") && client.endToEndEncrypted(state.peer().id());
        String dataPath=strings.text(state.transport().equals("lan")&&state.phase().equals("ready")?"lanPathUnconfirmed":state.transport().isEmpty()?state.phase():state.transport());
        status.setText(encrypted ? strings.text("encryptedVia",dataPath) : state.transport().isEmpty() ? strings.text(state.phase()) : strings.text("connectionStatus", dataPath, strings.text(state.phase())));
        status.setToolTipText(state.phase().equals("ready")?strings.text(state.transport().equals("lan")?"pathDetailsLan":"pathDetailsBluetooth"):null);
        if(encrypted)status.setText(status.getText()+" · "+strings.text(client.identityVerified(state.peer().id())?"identityVerified":"identityUnverified"));
        if(securityDialog!=null&&securityDialog.isDisplayable())securityDialog.refresh();
        addresses.setText(state.listening() == null ? strings.text("notListening") : state.listening().endpoints().isEmpty() ? strings.text("noAddress") : String.join("\n", state.listening().endpoints()));
        DesktopStore.Peer peer = selectedPeer(); chatTitle.setText(peer == null ? strings.text("selectChat") : peer.name());
        refreshAvatarViews();
        int limit=client.textLimit(),bytes=TextLimits.utf8Bytes(composer.getText());
        boolean ready = selected != null && state.peer() != null && selected.equals(state.peer().id()) && state.phase().equals("ready");
        boolean reconnect = peer != null && !peer.publicKey().isEmpty() && state.phase().equals("idle") && !preferredEndpoint(peer).isBlank();
        send.setEnabled(!privateSending && (ready || reconnect) && TextLimits.canSend(composer.getText(), limit));
        String notice=bytes>limit?strings.text("messageTooLong"):bytes<0?strings.text("messageIncomplete"):"";
        composerNotice.setText(notice);composerNotice.setVisible(!notice.isEmpty());
        boolean fileReady=selected!=null&&state.peer()!=null&&selected.equals(state.peer().id())&&state.phase().equals("ready");sendFile.setEnabled(fileReady);sendPhoto.setEnabled(fileReady);attach.setEnabled(fileReady);emoji.setEnabled(selected!=null);
        composer.setEnabled(selected != null); refreshBluetoothText();
    }
    private DesktopStore.Peer selectedPeer() { if (state != null) for (var peer : state.history()) if (peer.id().equals(selected)) return peer; return null; }
    private void refreshAvatarViews(){
        if(shuttingDown)return;String localRoot=identity.signer().publicKey();ownAvatar.set(localRoot,avatars.image(localRoot),avatars.model(localRoot));DesktopStore.Peer peer=selectedPeer();String remote=peer==null?"":peer.publicKey();chatAvatar.set(remote,avatars.image(remote),avatars.model(remote));history.repaint();for(JList<DesktopStore.Peer> list:avatarLists)list.repaint();
        for(var entry:detailAvatars.entrySet()){DesktopStore.Peer current=state==null?null:state.history().stream().filter(p->p.id().equals(entry.getKey())).findFirst().orElse(null);String root=current==null?"":current.publicKey();entry.getValue().set(root,avatars.image(root),avatars.model(root));Runnable text=detailTextRefresh.get(entry.getKey());if(text!=null)text.run();}
    }
    public void avatarChanged(String root){avatarsChanged(root);}
    void avatarsChanged(String root){
        if(!SwingUtilities.isEventDispatchThread()){SwingUtilities.invokeLater(()->avatarsChanged(root));return;}if(shuttingDown)return;avatars.invalidate(root);if(avatarDialog!=null&&root.equals(identity.signer().publicKey()))avatarDialog.profileChanged();refreshAvatarViews();
    }
    private void openAvatarEditor(){
        if(shuttingDown)return;if(avatarDialog!=null&&avatarDialog.isDisplayable()){avatarDialog.toFront();return;}long token=++avatarEditorGeneration;
        client.localAvatar().whenComplete((snapshot,error)->SwingUtilities.invokeLater(()->{
            if(shuttingDown||token!=avatarEditorGeneration)return;if(error!=null||snapshot==null){notice("avatarSaveFailed");return;}
            AvatarDialog dialog=new AvatarDialog(this,strings,identity.signer().publicKey(),snapshot,new AvatarDialog.Committer(){public CompletableFuture<AvatarSnapshot> save(long revision,byte[] png){return client.saveAvatar(revision,png);}public CompletableFuture<AvatarSnapshot> reset(long revision){return client.resetAvatar(revision);}},saved->{avatars.invalidate(identity.signer().publicKey());refreshAvatarViews();notice(saved.profile().avatarHash.isEmpty()?"avatarResetDone":"avatarSaved");});
            avatarDialog=dialog;dialogTranslations.put(dialog,List.of(dialog::translate));dialog.addWindowListener(new WindowAdapter(){public void windowClosed(WindowEvent event){dialogTranslations.remove(dialog);if(avatarDialog==dialog)avatarDialog=null;}});scaleFonts(dialog.getContentPane(),fontScale);dialog.setVisible(true);SwingUtilities.invokeLater(dialog::chooseImage);
        }));
    }
    private void peerDetails(){
        DesktopStore.Peer peer=selectedPeer();if(peer==null)return;JDialog existing=avatarDetails.get(peer.id());if(existing!=null&&existing.isDisplayable()){existing.toFront();return;}List<Runnable> targets=new ArrayList<>();JDialog dialog=new JDialog(this,false);avatarDetails.put(peer.id(),dialog);dialog.setDefaultCloseOperation(DISPOSE_ON_CLOSE);AppTheme.Avatar avatar=new AppTheme.Avatar(peer.publicKey(),avatars.image(peer.publicKey()),avatars.model(peer.publicKey()));avatar.setPreferredSize(new Dimension(96,96));avatar.setName("avatar.details");detailAvatars.put(peer.id(),avatar);
        JPanel body=padded(new BorderLayout(16,16));body.add(avatar,BorderLayout.LINE_START);JTextArea details=new JTextArea();details.setEditable(false);details.setLineWrap(true);details.setWrapStyleWord(true);details.setOpaque(false);Runnable text=()->{DesktopStore.Peer current=state==null?peer:state.history().stream().filter(p->p.id().equals(peer.id())).findFirst().orElse(peer);details.setText(strings.text("requestDetails",current.name(),current.publicKey().isEmpty()?strings.text("identityUnverified"):fingerprint(current.publicKey())));avatar.getAccessibleContext().setAccessibleName(strings.text("avatar"));};targets.add(text);detailTextRefresh.put(peer.id(),text);body.add(details);JPanel actions=new JPanel(new FlowLayout(FlowLayout.TRAILING));actions.add(button("gotIt",dialog::dispose,targets));body.add(actions,BorderLayout.SOUTH);dialog.add(body);dialog.addWindowListener(new WindowAdapter(){public void windowClosed(WindowEvent event){if(avatarDetails.get(peer.id())==dialog){avatarDetails.remove(peer.id());detailAvatars.remove(peer.id());detailTextRefresh.remove(peer.id());}}});registerDialog(dialog,targets,"avatarDetails");dialog.setSize(480,240);dialog.setMinimumSize(new Dimension(350,200));scaleFonts(dialog.getContentPane(),fontScale);dialog.setLocationRelativeTo(this);dialog.setVisible(true);
    }
    private void openVerification(){
        DesktopStore.Peer peer=selectedPeer();if(peer==null)return;long revision=conversationGeneration;
        client.verification(peer.id()).whenComplete((snapshot,error)->SwingUtilities.invokeLater(()->{
            if(shuttingDown||revision!=conversationGeneration||!peer.id().equals(selected))return;
            if(error!=null){notice("error");return;}if(snapshot==null){notice("verificationConnectFirst");return;}
            if(securityDialog!=null)securityDialog.dispose();
            SecurityDialog dialog=new SecurityDialog(this,client,snapshot,strings,peer.name());securityDialog=dialog;
            dialogTranslations.put(dialog,List.of(dialog::translate));
            dialog.addWindowListener(new WindowAdapter(){public void windowClosed(WindowEvent e){dialogTranslations.remove(dialog);if(securityDialog==dialog)securityDialog=null;}});
            scaleFonts(dialog.getContentPane(),fontScale);dialog.setVisible(true);
        }));
    }
    private void select(DesktopStore.Peer peer) {
        saveDraft(); draftTimer.stop(); selected = peer == null ? null : peer.id(); conversationGeneration++; renderedMessages = null;
        loadingDraft = true; composer.setText(""); loadingDraft = false;
        if (selected != null) {
            String id = selected; long generation = conversationGeneration;
            client.draft(id).whenComplete((text, error) -> SwingUtilities.invokeLater(() -> {
                if (error != null) notice("storageFailure");
                else if (id.equals(selected) && generation == conversationGeneration && composer.getText().isEmpty()) {
                    loadingDraft = true; composer.setText(text); loadingDraft = false;
                }
            }));
        }
        if (state != null) {
            updatingSelection = true;
            for (int i = 0; i < historyModel.size(); i++) if (historyModel.get(i).id().equals(selected)) history.setSelectedIndex(i);
            updatingSelection = false; renderState();
        }
        renderMessages();
    }
    private void saveDraft() { if (selected != null && !loadingDraft) handle(client.draft(selected, composer.getText()), "storageFailure"); }
    private void renderMessages() {
        if (selected == null) { transcript.render(List.of(),strings); return; }
        String id=selected; long generation=conversationGeneration;
        client.messages(id).whenComplete((messages,error) -> SwingUtilities.invokeLater(() -> {
            if(error!=null) { notice("storageFailure"); return; } if(!id.equals(selected)||generation!=conversationGeneration)return;
            renderTranscript(id,messages);
        }));
    }
    public void attachmentProgress(String peer) { SwingUtilities.invokeLater(() -> {
        if(shuttingDown || !peer.equals(selected))return;
        if(renderedMessages==null)renderMessages(); else renderTranscript(peer,renderedMessages);
    }); }
    private void renderTranscript(String peer,List<DesktopStore.Message> history) {
        List<DesktopStore.Message> messages=client.liveMessages(peer,history);
        List<TransferProgress> progress=messages.stream().map(message->message.attachment()==null?TransferProgress.UNKNOWN:client.transferProgress(peer,message.attachment())).toList();
        List<AttachmentBatchQueue.RetryState> retryStates=messages.stream().map(message->retryState(peer,message)).toList();
        List<Boolean> retryBatches=messages.stream().map(message->client.hasRetryableBatch(peer,message.id())).toList();
        List<TransferPath> paths=messages.stream().map(message->client.attachmentTransferPath(peer,message.attachment())).toList();
        if(messages.equals(renderedMessages)&&progress.equals(renderedProgress)&&retryStates.equals(renderedRetryStates)&&retryBatches.equals(renderedRetryBatches)&&paths.equals(renderedPaths))return;
        renderedMessages=messages; renderedProgress=progress;renderedRetryStates=retryStates;renderedRetryBatches=retryBatches;renderedPaths=paths;
        transcript.path(message->client.attachmentTransferPath(peer,message.attachment()));
        transcript.actions((message,action)->attachmentAction(peer,message,action));transcript.progress(message->message.attachment()==null?TransferProgress.UNKNOWN:client.transferProgress(peer,message.attachment()));transcript.retryState(message->retryState(peer,message));transcript.retryableBatch(message->client.hasRetryableBatch(peer,message.id()));transcript.scale(fontScale);transcript.render(messages,strings);
    }
    private void chooseAttachment(boolean photo){
        String peer=selected;if(peer==null)return;
        client.verification(peer).whenComplete((expected,error)->SwingUtilities.invokeLater(()->{
            if(shuttingDown||expected==null||error!=null||!peer.equals(selected)){notice("notConnected");return;}
            JFileChooser chooser=new JFileChooser();chooser.setMultiSelectionEnabled(true);chooser.setDialogTitle(strings.text(photo?"sendPhoto":"sendFile"));
            if(photo){chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter(strings.text("sendPhoto"),"jpg","jpeg","png","gif","webp","bmp","heic","heif","avif"));chooser.setAcceptAllFileFilterUsed(false);}
            if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
            List<Path> paths=Arrays.stream(chooser.getSelectedFiles()).map(java.io.File::toPath).toList();
            if(paths.size()>AttachmentBatchQueue.MAX_PENDING){notice(UiText.of("attachmentBatchLimit",AttachmentBatchQueue.MAX_PENDING));return;}
            if(!paths.isEmpty())new AttachmentSelectionDialog(this,strings,paths,result->handle(client.sendAttachments(expected,result),"attachmentFailed")).setVisible(true);
        }));
    }

    private void attachmentAction(String peer,DesktopStore.Message message,String action){
        var record=message.attachment();if(record==null)return;
        if(action.equals("retry")||action.equals("retryBatch")||action.equals("reselect")){retryAttachment(peer,message,action);return;}
        if(action.equals("accept")||action.equals("reject")||action.equals("cancel")||action.equals("pause")||action.equals("resume")){handle(client.attachmentAction(peer,message.id(),message.outgoing(),action),"attachmentFailed");return;}
        if(action.equals("folder")){
            handle(client.attachmentLocation(peer,record).thenAcceptAsync(path->{
                try {
                    Desktop desktop=Desktop.getDesktop();
                    if(desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR))desktop.browseFileDirectory(path.toFile());
                    else desktop.open(path.getParent().toFile());
                } catch(IOException e){throw new java.util.concurrent.CompletionException(e);}
            },attachmentWorker),"attachmentFailed");return;
        }
        if(action.equals("preview")){
            String key=peer+":"+message.id()+":"+message.outgoing();var cached=thumbnails.get(key);if(cached!=null){SwingUtilities.invokeLater(()->{if(peer.equals(selected))transcript.thumbnail(message.id(),message.outgoing(),cached);});return;}
            if(failedThumbnails.contains(key)){SwingUtilities.invokeLater(()->{if(peer.equals(selected))transcript.thumbnail(message.id(),message.outgoing(),null);});return;}
            if(!loadingThumbnails.add(key))return;
            client.attachmentPath(peer,record).thenApplyAsync(path->{try{return AttachmentImages.read(path);}catch(IOException e){return null;}},attachmentWorker).whenComplete((image,error)->SwingUtilities.invokeLater(()->{
                loadingThumbnails.remove(key);if(shuttingDown)return;if(image==null){failedThumbnails.add(key);while(failedThumbnails.size()>16)failedThumbnails.remove(failedThumbnails.iterator().next());if(peer.equals(selected))transcript.thumbnail(message.id(),message.outgoing(),null);return;}thumbnails.put(key,image);while(thumbnails.size()>12)thumbnails.remove(thumbnails.keySet().iterator().next());if(peer.equals(selected))transcript.thumbnail(message.id(),message.outgoing(),image);
            }));return;
        }
        if(action.equals("view")){
            if(photoViewer!=null)photoViewer.dispose();
            PhotoViewer viewer=new PhotoViewer(this,strings,record.info.name,()->attachmentAction(peer,message,"save"));photoViewer=viewer;dialogTranslations.put(viewer,List.of(viewer::translate));viewer.addWindowListener(new WindowAdapter(){public void windowClosed(WindowEvent e){dialogTranslations.remove(viewer);if(photoViewer==viewer)photoViewer=null;}});scaleFonts(viewer.getContentPane(),fontScale);viewer.setVisible(true);
            client.attachmentPath(peer,record).thenApplyAsync(path->{try{return viewer.active()?AttachmentImages.read(path,2048):null;}catch(IOException e){return null;}},attachmentWorker).whenComplete((image,error)->SwingUtilities.invokeLater(()->viewer.image(image,strings)));return;
        }
        if(!action.equals("save")&&!action.equals("open"))return;
        if(!action.equals("save")&&!record.info.canOpenExternally())action="save";
        Path destination=null;
        if(action.equals("save")){JFileChooser chooser=new JFileChooser();chooser.setSelectedFile(new java.io.File(AttachmentInfo.safeName(record.info.name)));if(chooser.showSaveDialog(this)!=JFileChooser.APPROVE_OPTION)return;destination=chooser.getSelectedFile().toPath();if(Files.exists(destination)&&JOptionPane.showConfirmDialog(this,strings.text("attachmentOverwrite"),strings.text("attachmentSaveAs"),JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION)return;}
        Path target=destination;
        if(target!=null){handle(client.exportAttachment(peer,record,target),"attachmentFailed");return;}
        handle(client.attachmentOpenPath(peer,record).thenAcceptAsync(path->{try{Desktop.getDesktop().open(path.toFile());}catch(IOException e){throw new java.util.concurrent.CompletionException(e);}},attachmentWorker),"attachmentFailed");
    }
    private AttachmentBatchQueue.RetryState retryState(String peer,DesktopStore.Message message){
        return pendingRetries.contains(peer+":"+message.id())?AttachmentBatchQueue.RetryState.RETRYING:client.retryState(peer,message.id());
    }
    private boolean retryViewCurrent(String peer,long generation){return !shuttingDown&&peer.equals(selected)&&generation==conversationGeneration;}
    private void refreshRetries(String peer){if(!shuttingDown&&peer.equals(selected)){renderedMessages=null;renderMessages();}}
    private void retryAttachment(String peer,DesktopStore.Message message,String action){
        AttachmentRecord record=message.attachment();if(!peer.equals(selected)||record==null||!message.outgoing()||!record.outgoing||record.info.version!=2||!record.state.equals("failed"))return;
        String key=peer+":"+message.id();if(pendingRetries.contains(key))return;
        List<String> keys=new ArrayList<>();keys.add(key);
        if(action.equals("retryBatch")){
            List<AttachmentBatchQueue.Item> items=client.batchItems(peer);String batch=items.stream().filter(item->item.info().id.equals(message.id())).map(AttachmentBatchQueue.Item::batchId).findFirst().orElse(null);
            if(batch!=null)for(AttachmentBatchQueue.Item item:items)if(item.batchId().equals(batch)&&item.state().equals("failed")){String itemKey=peer+":"+item.info().id;if(!keys.contains(itemKey))keys.add(itemKey);}
        }
        if(keys.stream().anyMatch(pendingRetries::contains))return;
        pendingRetries.addAll(keys);refreshRetries(peer);long generation=conversationGeneration;
        client.verification(peer).whenComplete((expected,error)->SwingUtilities.invokeLater(()->{
            if(!retryViewCurrent(peer,generation)){pendingRetries.removeAll(keys);refreshRetries(peer);return;}
            if(error!=null||expected==null){pendingRetries.removeAll(keys);refreshRetries(peer);notice("notConnected");return;}
            if(action.equals("reselect")){chooseRetryReplacement(peer,message,expected,generation,keys);return;}
            if(action.equals("retryBatch")){
                client.retryFailedBatch(expected,message.id()).whenComplete((result,failure)->SwingUtilities.invokeLater(()->{
                    pendingRetries.removeAll(keys);refreshRetries(peer);if(!retryViewCurrent(peer,generation))return;
                    if(failure!=null){notice(errorText(failure,"attachmentFailed"));return;}
                    if(!result.unavailableIds().isEmpty())notice(UiText.of("attachmentRetryPartial",result.queuedIds().size(),result.unavailableIds().size()));
                    else notice(result.queuedIds().isEmpty()?"attachmentRetryNone":"attachmentRetryQueued");
                }));return;
            }
            client.retryAttachment(expected,message.id()).whenComplete((id,failure)->SwingUtilities.invokeLater(()->{
                if(!retryViewCurrent(peer,generation)){pendingRetries.removeAll(keys);refreshRetries(peer);return;}
                if(failure!=null&&retrySourceUnavailable(failure)){notice("attachmentRetrySelectAgain");chooseRetryReplacement(peer,message,expected,generation,keys);return;}
                pendingRetries.removeAll(keys);refreshRetries(peer);if(failure!=null)notice(errorText(failure,"attachmentFailed"));else notice("attachmentRetryQueued");
            }));
        }));
    }
    private static boolean retrySourceUnavailable(Throwable error){
        for(Throwable cause=error;cause!=null;cause=cause.getCause())if(cause instanceof AttachmentBatchQueue.RetrySourceUnavailableException)return true;
        return false;
    }
    private void chooseRetryReplacement(String peer,DesktopStore.Message message,IdentityVerification expected,long generation,List<String> keys){
        if(!retryViewCurrent(peer,generation)||!client.verificationCurrent(expected)){pendingRetries.removeAll(keys);refreshRetries(peer);return;}
        notice("attachmentRetrySelectAgain");JFileChooser chooser=new JFileChooser();chooser.setMultiSelectionEnabled(false);chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);chooser.setDialogTitle(strings.text("attachmentReselect"));chooser.setApproveButtonText(strings.text("attachmentRetry"));
        if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION){pendingRetries.removeAll(keys);refreshRetries(peer);return;}
        java.io.File file=chooser.getSelectedFile();
        if(!retryViewCurrent(peer,generation)){pendingRetries.removeAll(keys);refreshRetries(peer);return;}
        if(file==null||chooser.getSelectedFiles().length>1||!client.verificationCurrent(expected)){pendingRetries.removeAll(keys);refreshRetries(peer);notice("notConnected");return;}
        client.retryAttachmentWithSelection(expected,message.id(),file.toPath()).whenComplete((id,failure)->SwingUtilities.invokeLater(()->{
            pendingRetries.removeAll(keys);refreshRetries(peer);if(!retryViewCurrent(peer,generation))return;if(failure!=null)notice(errorText(failure,"attachmentFailed"));else notice("attachmentRetryQueued");
        }));
    }
    private void sendMessage() {
        if (!send.isEnabled()) { notice(TextLimits.canSend(composer.getText(),client.textLimit())?"notConnected":"invalidMessage"); return; }
        String text = composer.getText(), id = selected;
        try { ProtocolV4.encode(new Frame(Frame.TEXT, UUID.randomUUID().toString(), text, System.currentTimeMillis()),client.textLimit()); }
        catch (IOException e) { notice("invalidMessage"); return; }
        privateSending = true; send.setEnabled(false);
        DesktopStore.Peer peer = selectedPeer();
        client.sendWhenReady(id, text, peer == null ? "" : preferredEndpoint(peer)).whenComplete((sent, error) -> SwingUtilities.invokeLater(() -> {
            privateSending = false;
            if (error != null) notice(errorText(error, "connectFailed"));
            else if (Boolean.TRUE.equals(sent) && id.equals(selected) && composer.getText().equals(text)) {
                loadingDraft = true; composer.setText(""); loadingDraft = false; saveDraft();
            } else if (!Boolean.TRUE.equals(sent)) notice("notConnected");
            if (state != null) renderState();
        }));
    }
    private boolean confirm(String key) {
        DesktopStore.Peer peer = selectedPeer(); if (peer == null) return false;
        List<Runnable> targets = new ArrayList<>(); JTextArea text = note(key, targets, peer.name()); text.setColumns(38);
        return options("app", text, targets, "yes", "cancel") == 0;
    }
    void startNetworking() {
        if (!DesktopIdentity.windows()) mesh.start();
        client.listen().whenComplete((value, error) -> SwingUtilities.invokeLater(() -> {
            if (error != null) notice("listenFailed");
            else if (!shuttingDown) startDiscovery(value.port());
        }));
        client.listenBluetooth().whenComplete((value, error) -> refreshBluetoothStatus());
    }

    private void showDevices() {
        if (state == null || !state.bluetoothListening()) client.listenBluetooth().whenComplete((value, error) -> refreshBluetoothStatus());
        else refreshBluetoothStatus();
        if (!devicesDialog.isVisible()) devicesDialog.setLocationRelativeTo(this);
        devicesDialog.setVisible(true);
    }

    private void startDiscovery(int port) {
        discovery.start(identity.id(), nicknameValue, port, new LanDiscovery.Listener() {
            public void found(LanDiscovery.Nearby peer) { SwingUtilities.invokeLater(() -> { if (state == null || state.listening() == null || shuttingDown) return; if (discovered.size() < 128 || discovered.containsKey(peer.service())) { discovered.put(peer.service(), peer); refreshNearby(); } }); }
            public void lost(String service) { SwingUtilities.invokeLater(() -> { discovered.remove(service); refreshNearby(); }); }
            public void failed() { notice("discoveryFailed"); }
            public void networkChanged() { handle(client.refresh(), "error"); }
        });
    }
    private void copyDiagnostics() {
        try {
            String report = client.transferDiagnostics(selected) + discovery.diagnostics();
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(report), null);
            notice("diagnosticsCopied");
        } catch (RuntimeException unavailable) { notice("error"); }
    }
    private void refreshNearby() {
        nearbyModel.clear(); for (var peer : discovered.values()) nearbyModel.addElement(peer);
        nearby.getAccessibleContext().setAccessibleDescription(strings.text("deviceCount", nearbyModel.size()));
        if (state != null) renderState();
    }
    private void connect(String endpoint, String id) {
        if (state != null && !state.phase().equals("idle")) { notice("busy"); return; }
        try { if(endpoint.startsWith("bluetooth:")) DesktopBluetooth.normalizeAddress(endpoint.substring(10)); else LocalEndpoint.parse(endpoint); }
        catch (IllegalArgumentException e) { notice(errorText(e, "endpointHint")); return; }
        handle(client.connect(endpoint, id), "connectFailed"); devicesDialog.setVisible(false); tabs.setSelectedIndex(0);
    }
    private String preferredEndpoint(DesktopStore.Peer peer) {
        return discovered.values().stream().filter(candidate -> candidate.id().equals(peer.id()))
                .map(LanDiscovery.Nearby::endpoint).findFirst().orElse(peer.endpoint());
    }
    private void reconnect() {
        DesktopStore.Peer peer = selectedPeer(); if (peer == null) return;
        String endpoint = preferredEndpoint(peer);
        if (endpoint.isEmpty()) directFor(peer.id()); else connect(endpoint, peer.id());
    }
    private void direct() { directFor(null); }
    private void directFor(String id) {
        List<Runnable> targets = new ArrayList<>(); JTextField field = new JTextField(28);
        JPanel content = new JPanel(new BorderLayout(8, 8)); JLabel label = plainLabel(""); label.setLabelFor(field);
        targets.add(() -> { label.setText(strings.text("endpoint")); field.getAccessibleContext().setAccessibleName(strings.text("endpoint")); });
        content.add(label, BorderLayout.NORTH); content.add(field, BorderLayout.CENTER);
        JTextArea hint = note("endpointHint", targets); hint.setColumns(32); content.add(hint, BorderLayout.SOUTH);
        if (options("direct", content, targets, "reconnect", "cancel") == 0) connect(field.getText(), id);
    }
    private void saveNickname() {
        String value = nickname.getText().trim();
        try { Protocol.write(OutputStream.nullOutputStream(), new Frame(Frame.HELLO, identity.id(), value, System.currentTimeMillis())); }
        catch (IOException e) { notice("invalidNickname"); return; }
        client.setting("nickname", value).whenComplete((ignored, error) -> SwingUtilities.invokeLater(() -> {
            if (error != null) notice("storageFailure"); else { nicknameValue = value; if (state != null && state.listening() != null) startDiscovery(state.listening().port()); notice("saved"); }
        }));
    }
    public void request(DesktopClient.Request request) { SwingUtilities.invokeLater(() -> {
        if (shuttingDown) return;
        JDialog dialog = new JDialog(this, strings.text("requestTitle"), false); requestDialog = dialog; pendingRequest = request; requestChoices.clear();
        JPanel body = padded(new BorderLayout(12, 12)); JTextArea description = new JTextArea(strings.text("requestDetails", request.peer().name(), fingerprint(request.publicKey())));
        description.setEditable(false); description.setLineWrap(true); description.setWrapStyleWord(true); description.setColumns(40); description.setRows(5); body.add(description, BorderLayout.CENTER);
        description.getAccessibleContext().setAccessibleName(strings.text("requestTitle"));
        requestDescription = description;
        JPanel choices = new JPanel(new FlowLayout());
        for (int i = 0; i < 3; i++) {
            int choice = i; JButton option = new JButton(strings.text(new String[]{"remember", "once", "reject"}[i]));
            option.addActionListener(e -> { dialog.dispose(); requestDialog = null; if (choice == 2) handle(client.reject(request), "error"); else handle(client.approve(request, choice == 0), "error"); }); choices.add(option); requestChoices.add(option);
        }
        body.add(choices, BorderLayout.SOUTH); dialog.add(body); dialog.pack(); dialog.setLocationRelativeTo(this);
        dialog.addWindowListener(new WindowAdapter() { public void windowClosing(WindowEvent e) { handle(client.reject(request), "error"); requestDialog = null; } });
        dialog.applyComponentOrientation(orientation()); dialog.setVisible(true); dialog.toFront();
    }); }
    private void updateRequestText() {
        if (requestDialog == null || pendingRequest == null) return;
        requestDialog.setTitle(strings.text("requestTitle"));
        requestDescription.getAccessibleContext().setAccessibleName(strings.text("requestTitle"));
        requestDescription.setText(strings.text("requestDetails", pendingRequest.peer().name(), fingerprint(pendingRequest.publicKey())));
        requestDialog.applyComponentOrientation(orientation());
        for (int i = 0; i < requestChoices.size(); i++) requestChoices.get(i).setText(strings.text(new String[]{"remember", "once", "reject"}[i]));
        requestDialog.pack();
    }
    private static String fingerprint(String key) {
        try { return HexFormat.ofDelimiter(":").formatHex(MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(key)), 0, 16); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    private void notice(String key) { notice(UiText.of(key)); }
    public void notice(UiText text) { SwingUtilities.invokeLater(() -> {
        if (shuttingDown) return;
        feedbackText = text; feedback.setText(strings.text(text)); feedback.setVisible(true); revalidate();
        if (Set.of("storageFailure", "identityChanged", "invalidNickname", "invalidMessage").contains(text.key)) {
            List<Runnable> targets = new ArrayList<>(); JTextArea message = note(text.key, targets, text.arguments); message.setColumns(40);
            options("app", message, targets, "gotIt");
        }
    }); }
    private static UiText errorText(Throwable error, String fallback) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof LocalizedIOException localized) return localized.text;
            if (cause instanceof LocalizedIllegalArgumentException localized) return localized.text;
        }
        return UiText.of(fallback);
    }
    private void handle(CompletableFuture<?> future, String errorKey) { future.whenComplete((value, error) -> { if (error != null) notice(errorText(error, errorKey)); }); }
    private void shutdown() {
        if (shuttingDown) return; saveDraft(); shuttingDown = true;readVisibilityTimer.stop();readVisibility.clear();avatarEditorGeneration++;avatars.close();if(avatarDialog!=null)avatarDialog.dispose(); stopBluetoothScan(); draftTimer.stop(); localeTimer.stop(); setEnabled(false);
        new Thread(() -> {
            mesh.close(); attachmentWorker.shutdownNow();bluetoothWorker.shutdownNow(); discovery.close(); client.close(); try { store.close(); } catch (IOException ignored) { }
            SwingUtilities.invokeLater(() -> { for (Window window : getOwnedWindows()) window.dispose(); dispose(); });
        }, "wozai-shutdown").start();
    }
    private void refreshHistory() {
        if(state==null)return; updatingSelection=true; historyModel.clear(); String query=search.getText().strip().toLowerCase(strings.locale());
        state.history().stream().filter(p -> p.name().toLowerCase(strings.locale()).contains(query)).sorted(Comparator.comparingLong((DesktopStore.Peer p) -> summaries.containsKey(p.id())?summaries.get(p.id()).time():0).reversed()).forEach(p -> { historyModel.addElement(p); if(p.id().equals(selected))history.setSelectedIndex(historyModel.size()-1); });
        updatingSelection=false; history.repaint();
    }
    private final class HistoryRenderer implements ListCellRenderer<DesktopStore.Peer> {
        public Component getListCellRendererComponent(JList<? extends DesktopStore.Peer> list,DesktopStore.Peer peer,int index,boolean selectedRow,boolean focused) {
            JPanel row=new JPanel(new BorderLayout(12,6)) {
                protected void paintComponent(Graphics g) { g.setColor(AppTheme.background); g.fillRect(0,0,getWidth(),getHeight()); if(selectedRow) { Graphics2D p=(Graphics2D)g.create(); p.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON); p.setColor(AppTheme.tonal); p.fillRoundRect(0,0,getWidth(),getHeight(),24,24); p.dispose(); } }
            }; row.setOpaque(false); row.setBorder(BorderFactory.createEmptyBorder(14,12,14,12)); row.add(new AppTheme.Avatar(peer.publicKey(),avatars.image(peer.publicKey()),avatars.model(peer.publicKey())),BorderLayout.LINE_START);
            JPanel text=new JPanel(new BorderLayout(8,8)); text.setOpaque(false); JLabel name=plainLabel(peer.name()); name.setFont(name.getFont().deriveFont(Font.BOLD,16f*fontScale)); text.add(name,BorderLayout.NORTH);
            var message=summaries.get(peer.id()); boolean active=state!=null && state.peer()!=null && peer.id().equals(state.peer().id()) && state.phase().equals("ready");
            String summary=message==null?strings.text("noMessages"):message.body().replace('\n',' '); JLabel detail=plainLabel(active ? strings.text("conversationSummary", strings.text(state.transport()), strings.text("ready"), summary) : summary); detail.setForeground(AppTheme.muted); detail.setFont(detail.getFont().deriveFont(13f*fontScale)); text.add(detail,BorderLayout.CENTER); row.add(text);
            if(message!=null) { JLabel time=plainLabel(strings.text("messageTime", new Date(message.time()))); time.setForeground(AppTheme.muted); time.setFont(time.getFont().deriveFont(12f*fontScale)); row.add(time,BorderLayout.LINE_END); }
            row.getAccessibleContext().setAccessibleName(strings.text("peerSummary", peer.name(), summary)); row.applyComponentOrientation(orientation()); return row;
        }
    }
    private void refreshBluetoothText() {
        bluetoothScan.setText(strings.text(scanning?"stopSearch":"searchBluetooth"));
        bluetoothDevices.getAccessibleContext().setAccessibleName(strings.text("bluetoothDevices"));
        bluetoothDevices.getAccessibleContext().setAccessibleDescription(strings.text("deviceCount", bluetoothModel.size()));
        bluetoothStatus.setText(strings.text(bluetoothText));
        bluetoothStatus.getAccessibleContext().setAccessibleName(strings.text("bluetooth"));
        bluetoothStatus.getAccessibleContext().setAccessibleDescription(strings.text(bluetoothText));
    }
    private void refreshBluetoothStatus() {
        java.util.concurrent.CompletableFuture.supplyAsync(DesktopBluetooth::status).whenComplete((value,error) -> SwingUtilities.invokeLater(() -> {
            if (shuttingDown || scanning) return; bluetoothText = UiText.of(error == null && value.available() ? "bluetoothAvailable" : DesktopPlatform.key("bluetoothUnavailable")); refreshBluetoothText();
        }));
    }
    private void scanBluetooth() {
        if(scanning) { stopBluetoothScan(); return; }
        final DesktopBluetooth.Inquiry inquiry;
        try { inquiry = inquiryFactory.open(); }
        catch (IOException e) { notice("bluetoothFailed"); refreshBluetoothStatus(); return; }
        bluetoothInquiry = inquiry;
        scanning=true; long scan=++scanGeneration; bluetoothText = UiText.of("searchingBluetooth"); refreshBluetoothText();
        java.util.concurrent.CompletableFuture.supplyAsync(() -> { try (inquiry) { return inquiry.scan(10); } catch(IOException e) { throw new java.util.concurrent.CompletionException(e); } },bluetoothWorker).whenComplete((devices,error) -> SwingUtilities.invokeLater(() -> {
            if(shuttingDown||scan!=scanGeneration)return; bluetoothInquiry=null; scanning=false; refreshBluetoothText(); bluetoothModel.clear();
            if(error!=null) { notice("bluetoothFailed"); refreshBluetoothStatus(); } else { devices.forEach(bluetoothModel::addElement); bluetoothText = UiText.of(devices.isEmpty()?"noBluetoothDevices":"bluetoothSearchDone"); refreshBluetoothText(); }
        }));
    }
    private void stopBluetoothScan() {
        ++scanGeneration; scanning=false;
        DesktopBluetooth.Inquiry inquiry=bluetoothInquiry; bluetoothInquiry=null;
        if(inquiry!=null) try { inquiry.close(); } catch(IOException e) { if(!shuttingDown)notice("bluetoothFailed"); }
        bluetoothText=UiText.of("bluetoothSearchDone"); refreshBluetoothText();
    }
    private void openBluetoothSettings() { try { DesktopPlatform.openBluetoothSettings(); } catch(IOException e) { notice(DesktopPlatform.key("bluetoothSettingsUnavailable")); } }
    private void manageTrust() {
        if (state == null) return;
        List<Runnable> targets = new ArrayList<>(); DefaultListModel<DesktopStore.Peer> model = new DefaultListModel<>();
        state.history().stream().filter(p -> !p.publicKey().isEmpty()).forEach(model::addElement);
        JList<DesktopStore.Peer> devices = new JList<>(model);devices.setCellRenderer((list,peer,index,selected,focused)->{JPanel row=new JPanel(new BorderLayout(12,0));row.setBackground(selected?list.getSelectionBackground():list.getBackground());row.setBorder(BorderFactory.createEmptyBorder(10,8,10,8));row.add(new AppTheme.Avatar(peer.publicKey(),avatars.image(peer.publicKey()),avatars.model(peer.publicKey())),BorderLayout.LINE_START);row.add(plainLabel(peer.toString()));return row;});devices.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);avatarLists.add(devices);
        targets.add(() -> { devices.getAccessibleContext().setAccessibleName(strings.text("trustedDevices")); devices.getAccessibleContext().setAccessibleDescription(strings.text("deviceCount", model.size())); devices.repaint(); });
        JPanel body = padded(new BorderLayout(8, 12)); body.add(note("trustHint", targets), BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(devices); scroll.setPreferredSize(new Dimension(450, 220)); body.add(scroll);
        JDialog dialog = new JDialog(this, false); dialog.setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter(){public void windowClosed(WindowEvent event){avatarLists.remove(devices);}});
        JButton revoke = button("revoke", () -> {
            var peer = devices.getSelectedValue(); if (peer == null) return;
            select(peer); if (confirm("revokeConfirm")) {
                handle(client.revoke(peer.id()), "storageFailure"); model.removeElement(peer);
                devices.getAccessibleContext().setAccessibleDescription(strings.text("deviceCount", model.size()));
            }
        }, targets);
        body.add(revoke, BorderLayout.SOUTH); dialog.add(body); registerDialog(dialog, targets, "trustedDevices");
        dialog.pack(); scaleFonts(dialog.getContentPane(), fontScale); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
    }

    private void styleNavigation() {
        tabs.setUI(new com.formdev.flatlaf.ui.FlatTabbedPaneUI() {
            protected void paintTabBackground(Graphics g,int placement,int index,int x,int y,int width,int height,boolean selected) {
                if(!selected && index!=getRolloverTab())return;
                Graphics2D p=(Graphics2D)g.create(); p.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON); p.setColor(selected?AppTheme.tonal:AppTheme.surface); p.fillRoundRect(x+6,y+6,width-12,height-12,32,32); p.dispose();
            }
            protected void paintTabSelection(Graphics g,int placement,int index,int x,int y,int width,int height) { }
        });
    }

    private void refreshThemeColors() {
        composer.setBackground(AppTheme.surface); composer.setForeground(AppTheme.ink); status.setForeground(AppTheme.muted);
        feedback.setBackground(AppTheme.tonal); feedback.setForeground(AppTheme.accent);
    }

}
