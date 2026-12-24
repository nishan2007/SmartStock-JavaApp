package ui.screens;

import Receipt.AccountStatementFormatter;
import Receipt.AccountStatementLetter;
import Receipt.NativeEscPosTransport;
import Receipt.ReceiptPaper;
import managers.CompanyCustomizationManager;
import managers.HardwareSettingsManager;
import services.LanApiClient.CustomerOpenBalance;
import ui.helpers.StoreTimeZoneHelper;
import ui.helpers.UiTaskRunner;
import javax.swing.*;
import javax.print.*;
import java.awt.*;
import java.awt.print.PrinterJob;
import java.time.Instant;
import java.util.List;

final class AccountStatementPreview {
    record Snapshot(String name, String accountNumber, List<CustomerOpenBalance> balances) { }
    private record PreviewData(String receipt, String bill, AccountStatementLetter letter, List<java.awt.image.BufferedImage> pages) { }

    static void open(JFrame owner, Snapshot snapshot) {
        JDialog dialog = new JDialog(owner, "Unpaid Purchases Statement", false);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JTextArea preview = new JTextArea(32, 44);
        preview.setEditable(false);
        preview.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JButton print = new JButton("Print Receipt");
        JComboBox<String> format = new JComboBox<>(new String[]{"Itemized receipt", "Receipt summary", "Letter summary"});
        final PreviewData[] ready = new PreviewData[1];
        CardLayout cards=new CardLayout();
        JPanel content=new JPanel(cards);
        content.add(new JScrollPane(preview),"receipt");
        JPanel letterPages=new JPanel();letterPages.setLayout(new BoxLayout(letterPages,BoxLayout.Y_AXIS));
        letterPages.setBackground(new Color(210,215,220));
        content.add(new JScrollPane(letterPages),"letter");
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(format);
        actions.add(print);
        dialog.add(content, BorderLayout.CENTER);
        dialog.add(actions, BorderLayout.SOUTH);
        print.setEnabled(false);
        format.setEnabled(false);
        format.addActionListener(e -> {
            boolean letter = format.getSelectedIndex() == 2;
            cards.show(content, letter ? "letter" : "receipt");
            print.setText(letter ? "Print Letter Statement" : "Print Receipt");
            preview.setText(format.getSelectedIndex() == 0 ? ready[0].bill() : ready[0].receipt());
            preview.setCaretPosition(0);
        });
        UiTaskRunner.submit(dialog, "account-statement.format", () -> {
            String company=CompanyCustomizationManager.loadReceiptSettings().companyName();
            Instant asOf=Instant.now();var zone=StoreTimeZoneHelper.getStoreZone();
            var document=new AccountStatementLetter(company,snapshot.name(),snapshot.accountNumber(),snapshot.balances(),asOf,zone);
            List<java.awt.image.BufferedImage> images=new java.util.ArrayList<>();
            for(int i=0;i<document.pageCount();i++)images.add(document.renderPage(i,1.1));
            return new PreviewData(AccountStatementFormatter.format(company,snapshot.name(),snapshot.accountNumber(),snapshot.balances(),asOf,zone),
                    AccountStatementFormatter.itemized(company,snapshot.name(),snapshot.accountNumber(),snapshot.balances(),asOf,zone),
                    document,List.copyOf(images));
        }, data -> {
            ready[0]=data;
            format.setEnabled(true);
            preview.setText(data.bill());
            preview.setCaretPosition(0);
            for(var image:data.pages()){
                JLabel page=new JLabel(new ImageIcon(image));page.setAlignmentX(Component.CENTER_ALIGNMENT);
                page.setBorder(BorderFactory.createEmptyBorder(12,12,12,12));letterPages.add(page);
            }
            letterPages.revalidate();letterPages.repaint();
            print.setEnabled(true);
        }, failure -> JOptionPane.showMessageDialog(dialog, failure.getMessage(), "Statement Error", JOptionPane.ERROR_MESSAGE));
        print.addActionListener(e -> {
            if (format.getSelectedIndex() == 2) {
                PrinterJob job=PrinterJob.getPrinterJob();
                job.setJobName("Account statement - "+snapshot.name());
                job.setPrintable(ready[0].letter(),AccountStatementLetter.pageFormat());
                if(job.printDialog()){
                    print.setEnabled(false);
                    UiTaskRunner.submit(dialog,"account-statement.letter-print",()->{job.print();return true;},ignored->{
                        print.setEnabled(true);
                        JOptionPane.showMessageDialog(dialog,"Statement sent to the printer.");
                    },failure->{print.setEnabled(true);JOptionPane.showMessageDialog(dialog,failure.getMessage(),"Print Error",JOptionPane.ERROR_MESSAGE);});
                }
                return;
            }
            print.setEnabled(false);
            String text = preview.getText();
            UiTaskRunner.submit(dialog, "account-statement.print", () -> {
                byte[] bytes = ReceiptPaper.statementJob(text);
                if (NativeEscPosTransport.sendIfEnabled(bytes) == null) {
                    var printer = HardwareSettingsManager.getDefaultReceiptPrinter();
                    PrintService service = printer == null ? PrintServiceLookup.lookupDefaultPrintService()
                            : HardwareSettingsManager.findPrintService(printer.systemName());
                    if (service == null) throw new PrintException("No receipt printer is available. Configure a receipt printer in Hardware Settings.");
                    service.createPrintJob().print(new SimpleDoc(bytes, DocFlavor.BYTE_ARRAY.AUTOSENSE, null), null);
                }
                return true;
            }, ignored -> {
                print.setEnabled(true);
                JOptionPane.showMessageDialog(dialog, "Statement sent to the receipt printer.");
            }, failure -> {
                print.setEnabled(true);
                JOptionPane.showMessageDialog(dialog, failure.getMessage(), "Print Error", JOptionPane.ERROR_MESSAGE);
            });
        });
        Dimension screen=Toolkit.getDefaultToolkit().getScreenSize();
        dialog.setSize(Math.min(840,screen.width-60),Math.min(820,screen.height-80));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }
}
