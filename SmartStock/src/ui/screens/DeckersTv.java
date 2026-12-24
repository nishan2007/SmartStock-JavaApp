package ui.screens;

import managers.PermissionManager;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;

public final class DeckersTv extends JDialog {
    private final DeckersTvPanel editor;

    public static void startPlayback(boolean dedicated) {
        DeckersTvPlayer.start(dedicated ? DeckersTvPlayer.Mode.DEDICATED : DeckersTvPlayer.Mode.NORMAL);
    }

    public static void stopPlayback() { DeckersTvPlayer.stop(); }
    public static boolean owns(Window window) { return DeckersTvPlayer.owns(window); }
    public static boolean coversMainScreen() { return DeckersTvPlayer.coversMain(); }

    public static void openExtendedPlayer() {
        DeckersTvPlayer.start(DeckersTvPlayer.Mode.EXTENDED_ONLY);
        JFrame frame = new JFrame("Deckers TV");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        JPanel body = new JPanel(new BorderLayout(12, 12));
        body.setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));
        body.add(DeckersSwing.totalLabel("Deckers TV", true), BorderLayout.NORTH);
        body.add(new JLabel("Manage extended screens from Inventory → Deckers TV on another computer."));
        JPanel footer = new JPanel(new BorderLayout(12, 0));
        JLabel status = DeckersSwing.metaLabel("Checking displays…");
        footer.add(status);
        footer.add(identifyButton(), BorderLayout.EAST);
        body.add(footer, BorderLayout.SOUTH);
        frame.setContentPane(body);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        Timer refresh = new Timer(1000, e -> status.setText(DeckersTvPlayer.localStatus()));
        refresh.start();
        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent event) { refresh.stop(); }
        });
    }

    static JButton identifyButton() {
        JButton identify = DeckersTvUi.button("Identify screens", DeckersPalette.PURPLE);
        identify.setToolTipText("Show output names on this computer's extended screens for five seconds");
        identify.setIcon(DeckersTvUi.Control.IDENTIFY);
        identify.addActionListener(e -> {
            if (!DeckersTvPlayer.identify()) {
                JOptionPane.showMessageDialog(identify, "No free extended displays on this computer.");
            }
        });
        return identify;
    }

    public static void open(JFrame owner) {
        new DeckersTv(owner).setVisible(true);
    }

    private DeckersTv(JFrame owner) {
        super(owner, "Deckers TV", true);
        boolean editable = PermissionManager.hasPermission("EDIT_ITEM")
                || PermissionManager.hasPermission("COMPANY_PREFERENCES")
                || PermissionManager.hasPermission("COMPANY_CUSTOMIZATION");
        editor = new DeckersTvPanel(editable, this::dispose, null);
        setContentPane(editor);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { editor.requestClose(); }
        });
        getRootPane().registerKeyboardAction(e -> editor.escape(), KeyStroke.getKeyStroke("ESCAPE"),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        GraphicsConfiguration config = owner.getGraphicsConfiguration();
        var area = config.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(config);
        int w = Math.min(1340, area.width - insets.left - insets.right - 24);
        int h = Math.min(850, area.height - insets.top - insets.bottom - 24);
        setMinimumSize(new Dimension(Math.min(900, w), Math.min(540, h)));
        setSize(w, h);
        setLocationRelativeTo(owner);
        editor.load(false);
    }

    @Override public void dispose() {
        if (editor != null) editor.stop();
        super.dispose();
    }
}
