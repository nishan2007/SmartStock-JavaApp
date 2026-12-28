package ui.components;

import services.ItemCustomerAccess.*;
import services.LanApiClient;
import ui.helpers.UiTaskRunner;

import java.awt.*;
import services.ItemCustomerAccess.Choice;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** Load account names only when editing access. A null change preserves a saved rule. */
public final class CustomerAccessButton extends JButton {
    private final String kind;
    private long id;
    private Rule change;
    private int generation;

    public CustomerAccessButton(String kind) {
        this.kind=kind;
        reset(null);
        addActionListener(e -> open(this));
    }

    public void reset(Number target) {
        id=target==null?0:target.longValue();
        generation++;
        change=null;
        setEnabled(true);
        setText(id==0?"Everyone…":"View or change access…");
    }

    public Rule change() { return change; }

    public void open(Component owner) {
        int request=++generation;
        long target=id;
        setEnabled(false);
        UiTaskRunner.submit(owner instanceof Window window ? window : SwingUtilities.getWindowAncestor(owner),"item-access."+kind+"."+target,()->LanApiClient.editAccess(kind,target),editor->{
            if(request!=generation) return;
            setEnabled(true);
            choose(owner,editor);
        },failure->{
            if(request!=generation) return;
            setEnabled(true);
            JOptionPane.showMessageDialog(owner,failure.getMessage(),"Customer access",JOptionPane.ERROR_MESSAGE);
        });
    }

    private void choose(Component owner,Editor editor) {
        Rule initial=change==null?editor.rule():change;
        Set<Integer> accounts=new HashSet<>(initial.accounts()), types=new HashSet<>(initial.types());
        var panel=new JPanel(new BorderLayout(6,8));
        var mode=new JComboBox<>(new String[]{"Everyone","Selected customers and customer types"});
        mode.setSelectedIndex(initial.restricted()?1:0);
        var tabs=new JTabbedPane();
        tabs.addTab("Customers",choices(editor.accounts(),accounts));
        tabs.addTab("Customer types",choices(editor.types(),types));
        panel.add(mode,BorderLayout.NORTH);
        panel.add(tabs);
        tabs.setVisible(initial.restricted());
        panel.setPreferredSize(new Dimension(395,320));
        mode.addActionListener(e->tabs.setVisible(mode.getSelectedIndex()==1));
        while(JOptionPane.showConfirmDialog(owner,panel,"Customer access",JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION) {
            boolean restricted=mode.getSelectedIndex()==1;
            if(restricted && accounts.isEmpty() && types.isEmpty()) {
                JOptionPane.showMessageDialog(owner,"Select at least one customer or customer type.");
                continue;
            }
            change=restricted?new Rule(true,Set.copyOf(accounts),Set.copyOf(types)):new Rule(false,Set.of(),Set.of());
            setText(restricted?accounts.size()+" customers, "+types.size()+" types…":"Everyone…");
            return;
        }
    }

    private static JPanel choices(List<Choice> options,Set<Integer> selected) {
        var panel=new JPanel(new BorderLayout(4,5));
        var search=new JTextField();
        var model=new DefaultListModel<Choice>();
        var list=new JList<>(model);
        list.setCellRenderer((view,value,index,highlight,focus)->{
            var box=new JCheckBox(value.name(),selected.contains(value.id()));
            box.setOpaque(true);
            box.setBackground(highlight?view.getSelectionBackground():view.getBackground());
            box.setForeground(highlight?view.getSelectionForeground():view.getForeground());
            return box;
        });
        Runnable toggle=()->{
            var choice=list.getSelectedValue();
            if(choice==null) return;
            if(!selected.add(choice.id())) selected.remove(choice.id());
            list.repaint();
        };
        list.addMouseListener(new java.awt.event.MouseAdapter(){
            @Override public void mousePressed(java.awt.event.MouseEvent e) {
                int i=list.locationToIndex(e.getPoint());
                if(i>=0 && list.getCellBounds(i,i).contains(e.getPoint())) {list.setSelectedIndex(i);toggle.run();}
            }
        });
        list.getInputMap().put(KeyStroke.getKeyStroke("SPACE"),"toggle");
        list.getActionMap().put("toggle",new AbstractAction(){
            @Override public void actionPerformed(java.awt.event.ActionEvent e){toggle.run();}
        });
        model.addAll(options);
        search.getDocument().addDocumentListener(new DocumentListener(){
            private void refresh(){
                String q=search.getText().strip().toLowerCase(Locale.ROOT);
                model.clear();
                model.addAll(options.stream().filter(o->o.name().toLowerCase(Locale.ROOT).contains(q)).toList());
            }
            public void insertUpdate(DocumentEvent e){refresh();}
            public void removeUpdate(DocumentEvent e){refresh();}
            public void changedUpdate(DocumentEvent e){refresh();}
        });
        var bar=new JPanel(new BorderLayout(6,0));
        bar.add(new JLabel("Search"),BorderLayout.WEST);
        bar.add(search);
        panel.add(bar,BorderLayout.NORTH);
        panel.add(new JScrollPane(list));
        return panel;
    }
}
