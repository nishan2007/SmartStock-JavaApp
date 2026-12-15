package services;

import ui.helpers.NfcBadgePromptController;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;

public final class ManagerApprovalService {
    private ManagerApprovalService() {
    }

    public static ApprovalResult requestApproval(Component parent, String requiredPermission, String actionLabel, String reasonPrompt) {
        return requestApproval(parent, requiredPermission, actionLabel, reasonPrompt, null, null);
    }

    /** Held by one register draft or one open record workspace. */
    public static final class OverrideContext {
        private final String workflow;
        private String target;
        private LanApiClient.TransactionOverride grant;

        public OverrideContext(String workflow) {
            this(workflow, UUID.randomUUID().toString());
        }

        public OverrideContext(String workflow, String target) {
            this.workflow = workflow;
            this.target = target;
        }

        public boolean active() {
            return grant != null && java.time.Instant.parse(grant.activeUntil()).isAfter(java.time.Instant.now());
        }

        public UUID id() {
            return grant == null ? null : grant.id();
        }

        public String target() {
            return target;
        }

        public boolean accepts(String token) {
            if (token == null || token.isBlank()) return false;
            return !token.startsWith("REMOTE_OVERRIDE:")
                    || (active() && token.startsWith("REMOTE_OVERRIDE:" + grant.id() + ":"));
        }

        public void movedTo(String savedTarget) {
            target = savedTarget;
        }

        public void end() throws Exception {
            if (grant == null) return;
            LanApiClient.endOverrideCode(grant.id());
            grant = null;
        }

        public void endInBackground() {
            UUID previous = id();
            grant = null;
            if (previous != null) ui.helpers.UiTaskRunner.supplyAsync(() -> {
                LanApiClient.endOverrideCode(previous);
                return null;
            });
        }

        private ApprovalResult approve(String permission, String reason) {
            if (!active() || !grant.permissions().contains(permission)) return null;
            String detail = reason == null || reason.isBlank() ? grant.reason() : reason;
            return new ApprovalResult(0, grant.issuerName(), detail, "REMOTE_OVERRIDE:" + grant.id() + ":" + target);
        }

        public ApprovalResult enter(Component parent, String permission, String reason) {
            String code = JOptionPane.showInputDialog(parent, "Enter the code from Deckers.",
                    "Enter Override Code", JOptionPane.PLAIN_MESSAGE);
            if (code == null || code.isBlank()) return null;
            try {
                var attached = ui.helpers.ResponsiveTask.await(parent, "Attaching override code…",
                        () -> LanApiClient.attachOverrideCode(code.trim(), workflow, target, permission));
                if (attached == null) return null;
                grant = attached;
                ApprovalResult approval = approve(permission, reason);
                if (approval == null) throw new IllegalStateException("This override does not cover the requested action.");
                return approval;
            } catch (Exception failure) {
                throw new IllegalStateException(failure.getMessage(), failure);
            }
        }
    }

    public static ApprovalResult requestApproval(Component parent, OverrideContext override, String permission,
                                                  String action, String prompt) {
        return requestApprovalDialog(parent, permission, action, prompt, null, null, null, override);
    }

    public static ApprovalResult requestApproval(Component parent, OverrideContext override, String permission,
                                                  String action, String prompt, String resourceLabel, String resourceIdentity) {
        return requestApprovalDialog(parent, permission, action, prompt, resourceLabel, resourceIdentity, null, override);
    }

    public static ApprovalResult requestApprovalWithReason(Component parent, OverrideContext override,
                                                           String permission, String action, String reason) {
        return requestApprovalDialog(parent, permission, action, null, null, null, reason, override);
    }

    public static ApprovalResult requestApproval(Component parent, String requiredPermission,
                                                  String actionLabel, String reasonPrompt,
                                                  String resourceLabel, String resourceIdentity) {
        return requestApprovalDialog(parent,requiredPermission,actionLabel,reasonPrompt,resourceLabel,resourceIdentity,null,null);
    }

    public static ApprovalResult requestApprovalWithReason(Component parent,String permission,String action,String reason) {
        return requestApprovalDialog(parent,permission,action,null,null,null,reason,null);
    }

    private static ApprovalResult requestApprovalDialog(Component parent,String requiredPermission,String actionLabel,
            String reasonPrompt,String resourceLabel,String resourceIdentity,String fixedReason,OverrideContext override) {
        if (override != null) {
            var attached = override.approve(requiredPermission, fixedReason);
            if (attached != null) return attached;
        }
        JTextField loginField = new JTextField();
        JPasswordField passwordField = new JPasswordField();
        JLabel passwordLabel = new JLabel("Manager Password:");
        JLabel nfcStatusLabel = new JLabel("Checking for NFC reader...");
        JTextArea reasonArea = new JTextArea(3, 28);
        reasonArea.setLineWrap(true);
        reasonArea.setWrapStyleWord(true);

        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weightx = 1;

        gbc.gridx = 0;
        gbc.gridy = 0;
        panel.add(new JLabel("Manager Username / Email / Wallet Badge:"), gbc);
        gbc.gridy = 1;
        panel.add(loginField, gbc);
        gbc.gridy = 2;
        panel.add(passwordLabel, gbc);
        gbc.gridy = 3;
        panel.add(passwordField, gbc);
        gbc.gridy = 4;
        panel.add(nfcStatusLabel, gbc);
        gbc.gridy = 5;
        if (resourceLabel != null && !resourceLabel.isBlank()) {
            panel.add(new JLabel(resourceLabel), gbc);
            gbc.gridy = 6;
        }
        if(fixedReason==null){
            panel.add(new JLabel(reasonPrompt), gbc);
            gbc.gridy++;
            panel.add(new JScrollPane(reasonArea), gbc);
        }

        NfcBadgePromptController nfc = new NfcBadgePromptController(
                loginField, passwordField, passwordLabel, nfcStatusLabel);
        installWalletScanPrompt(loginField, passwordField, passwordLabel, nfcStatusLabel, nfc);
        boolean offerCode = override != null && !override.active();
        int result;
        try {
            nfc.start();
            SwingUtilities.invokeLater(loginField::requestFocusInWindow);
            if (!offerCode) {
                result = JOptionPane.showConfirmDialog(parent, panel, "Manager Approval Required - " + actionLabel,
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            } else {
                Object[] options = {"Approve", "Enter Override Code", "Cancel"};
                result = JOptionPane.showOptionDialog(parent, panel, "Manager Approval Required - " + actionLabel,
                        JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
            }
        } finally {
            nfc.close();
        }
        if (offerCode && result == 1) {
            return override.enter(parent, requiredPermission, fixedReason);
        }
        if (result != JOptionPane.OK_OPTION) {
            return null;
        }

        String loginIdentifier = nfc.identifier();
        String walletCredential = AppleWalletBadgeService.normalizeScannedCredential(loginIdentifier);
        boolean walletBadge = !walletCredential.isEmpty();
        if (walletBadge) loginIdentifier = walletCredential;
        char[] password = passwordField.getPassword();
        String reason = fixedReason!=null ? fixedReason : reasonArea.getText() == null ? "" : reasonArea.getText().trim();
        if (loginIdentifier.isBlank()) {
            throw new IllegalStateException("Manager login is required.");
        }
        boolean badgeIdentifier = BadgeCredentialService.looksLikeGeneratedBadge(
                BadgeCredentialService.normalizeBadge(loginIdentifier));
        if (password.length == 0 && !walletBadge) {
            if (!badgeIdentifier) {
                throw new IllegalStateException("Manager password is required.");
            }
            if (!Boolean.FALSE.equals(nfc.badgePinRequired())) {
                throw new IllegalStateException(nfc.badgePinRequired() == null
                        ? "The badge PIN setting could not be confirmed. Enter the manager employee PIN."
                        : "Manager employee PIN is required.");
            }
        }
        if (reason.isBlank()) {
            throw new IllegalStateException("Override reason is required.");
        }

        if (!LanApiClient.isPaired()) {
            Arrays.fill(password, '\0');
            throw new IllegalStateException("This installation must be paired before manager approval can be used.");
        }
        String approvalResource = resourceIdentity == null || resourceIdentity.isBlank()
                ? actionLabel + "|" + reason
                : RefundApprovalIdentity.withReason(resourceIdentity, reason);
        return verifyAwayFromEdt(parent, loginIdentifier, password, requiredPermission,
                actionLabel, approvalResource, reason);
    }

    static void installWalletScanPrompt(JTextField identifier, JPasswordField secret,
                                       JLabel secretLabel, JLabel status,
                                       NfcBadgePromptController nfc) {
        identifier.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private boolean walletMode;
            private void changed() {
                if (nfc.badgeCaptured()) return;
                boolean wallet = !AppleWalletBadgeService.normalizeScannedCredential(identifier.getText()).isEmpty();
                if (wallet != walletMode) secret.setText("");
                walletMode = wallet;
                secretLabel.setText(wallet ? "Manager Employee PIN (if required):" : "Manager Password:");
                status.setText(wallet
                        ? "Wallet badge scanned. Enter the employee PIN if required and the override reason."
                        : "Scan a manager Wallet QR badge here, tap an NFC badge, or enter credentials.");
            }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { changed(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { changed(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { changed(); }
        });
        identifier.addActionListener(event -> {
            if (!AppleWalletBadgeService.normalizeScannedCredential(identifier.getText()).isEmpty()) {
                secret.requestFocusInWindow();
            }
        });
    }

    private static ApprovalResult verifyAwayFromEdt(Component parent, String loginIdentifier,
                                                     char[] password, String requiredPermission,
                                                     String actionLabel, String approvalResource,
                                                     String reason) {
        if (!SwingUtilities.isEventDispatchThread()) {
            return verify(loginIdentifier, password, requiredPermission, actionLabel, approvalResource, reason);
        }

        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog progress = new JDialog(owner, "Verifying Manager Approval",
                Dialog.ModalityType.APPLICATION_MODAL);
        progress.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        JLabel status = new JLabel("Verifying approval with the SmartStock server...", SwingConstants.CENTER);
        status.setBorder(BorderFactory.createEmptyBorder(18, 24, 12, 24));
        JButton cancel = new JButton("Cancel");
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(cancel);
        progress.add(status, BorderLayout.CENTER);
        progress.add(actions, BorderLayout.SOUTH);
        progress.pack();
        progress.setLocationRelativeTo(parent);

        AtomicReference<ApprovalResult> approval = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        SwingWorker<ApprovalResult, Void> worker = new SwingWorker<>() {
            @Override protected ApprovalResult doInBackground() {
                return verify(loginIdentifier, password, requiredPermission,
                        actionLabel, approvalResource, reason);
            }

            @Override protected void done() {
                try {
                    approval.set(get());
                } catch (CancellationException cancelled) {
                    failure.set(cancelled);
                } catch (Exception ex) {
                    failure.set(ex.getCause() == null ? ex : ex.getCause());
                } finally {
                    progress.dispose();
                }
            }
        };
        cancel.addActionListener(event -> {
            worker.cancel(true);
            progress.dispose();
        });
        worker.execute();
        progress.setVisible(true);

        Throwable problem = failure.get();
        if (problem instanceof CancellationException) return null;
        if (problem != null) {
            if (problem instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException(problem.getMessage(), problem);
        }
        return approval.get();
    }

    private static ApprovalResult verify(String loginIdentifier, char[] password,
                                         String requiredPermission, String actionLabel,
                                         String approvalResource, String reason) {
        try {
            LanApiClient.ApprovalResult approval = LanApiClient.requestManagerApproval(
                    loginIdentifier, password, requiredPermission, actionLabel, approvalResource);
            return new ApprovalResult(approval.approverUserId(), approval.approverName(), reason,
                    approval.approvalToken());
        } catch (Exception ex) {
            throw new IllegalStateException("Manager approval could not be verified by the SmartStock server: "
                    + ex.getMessage(), ex);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    public record ApprovalResult(int approvedByUserId, String approvedByName, String reason,
                                 String lanApprovalToken) {
    }
}
