package ui.helpers;

import com.google.gson.*;
import services.BalanceSheetService;
import java.awt.*;
import java.awt.event.*;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.*;
import javax.swing.event.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.text.JTextComponent;

/** Captures raw Swing form values without posting incomplete accounting entries. */
public final class BalanceSheetDraftTracker implements AutoCloseable {
    private final JFrame owner;
    private final Supplier<JsonObject> range;
    private final JLabel status=new JLabel("History: connecting…");
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"balance-sheet-draft-history");t.setDaemon(true);return t;});
    private final Deque<JsonObject> pending=new ArrayDeque<>();
    private final Map<String, DraftRedirect> redirects = new HashMap<>();
    private volatile JsonObject workspace;
    private volatile Exception failure;
    private Form active,last;
    private Form persistent;
    private Supplier<JsonObject> readSharedFields;
    private Consumer<JsonObject> restoreSharedFields;
    private JsonObject sharedBaseline = new JsonObject();
    private boolean restoring;
    private boolean dialogOpen;
    private final javax.swing.Timer poll;
    private boolean polling;
    private record DraftRedirect(String formId, long firstRevision) {}
    private static final class Form {
        String id=UUID.randomUUID().toString();
        final String kind;
        final Object component;
        final List<Runnable> detach=new ArrayList<>();
        final IdentityHashMap<Object,String> rowIds=new IdentityHashMap<>();
        final javax.swing.Timer debounce,maximum;
        Map<String, ? extends Component> fields = Map.of();
        String editor = "swing";
        String lastCapture;
        long revision;
        String workspaceId;
        boolean persistent;
        Form(String kind,Object component,Runnable capture){this.kind=kind;this.component=component;debounce=new javax.swing.Timer(500,e->capture.run());debounce.setRepeats(false);maximum=new javax.swing.Timer(2000,e->capture.run());maximum.setRepeats(false);}
    }
    public BalanceSheetDraftTracker(JFrame owner,Supplier<JsonObject> range,java.util.function.Consumer<JsonObject> refresh) {
        this.owner=owner;this.range=range;
        poll=new javax.swing.Timer(2000,e->{
            if(polling||dialogOpen||workspace==null||!owner.isShowing())return;
            polling = true;
            JsonObject opened = workspace;
            JsonObject request = new JsonObject();
            request.add("workspaceId", opened.get("workspaceId"));
            worker.submit(() -> {
                try {
                    drain();
                    JsonObject updated = BalanceSheetService.workspace("POLL", request);
                    SwingUtilities.invokeLater(() -> {
                        if (workspace != opened) return;
                        long previousRevision = opened.get("revision").getAsLong();
                        long updatedRevision = updated.get("revision").getAsLong();
                        if (updatedRevision < previousRevision) return;
                        workspace = updated;
                        if (updatedRevision > previousRevision) {
                            refresh.accept(updated);
                        }
                        applySharedFields(updated);
                        setStatus("Saved");
                    });
                } catch (Exception ex) {
                    failure = ex;
                    SwingUtilities.invokeLater(() -> {
                        if (workspace == opened) setStatus("Disconnected · Unsaved input retained");
                    });
                } finally {
                    SwingUtilities.invokeLater(() -> polling = false);
                }
            });
        });poll.start();
        owner.addWindowListener(new WindowAdapter(){@Override public void windowClosed(WindowEvent e){close();}});
    }
    public JLabel statusLabel(){return status;}
    public Set<String> openDraftKinds() {
        Set<String> kinds = new LinkedHashSet<>();
        if (workspace == null || persistent == null) return kinds;
        for (JsonElement value : workspace.getAsJsonArray("drafts")) {
            JsonObject content = value.getAsJsonObject().getAsJsonObject("content");
            if (new JsonPrimitive("editing").equals(content.get("status")) && content.has("kind")) {
                kinds.add(content.get("kind").getAsString());
            }
        }
        return kinds;
    }
    public void setWorkspace(JsonObject value){workspace=value;setStatus("Saved");}
    public JsonObject openWorkspace(JsonObject selected) throws Exception {
        drain();
        return BalanceSheetService.workspace("OPEN", selected);
    }
    public void watchSharedFields(Supplier<JsonObject> read, Consumer<JsonObject> restore, Component... components){
        pauseSharedFields();
        readSharedFields = read;
        restoreSharedFields = restore;
        Form form = new Form("SHARED_SHEET", components, this::captureCashChecks);
        form.persistent = true;
        form.id = workspace.get("workspaceId").getAsString();
        form.workspaceId = form.id;
        persistent = form;
        JsonObject initial = workspace.has("sharedFields") ? workspace.getAsJsonObject("sharedFields").deepCopy() : new JsonObject();
        synchronized (pending) {
            for (JsonObject event : pending) {
                if (!form.id.equals(event.get("formId").getAsString())) continue;
                var patch = event.getAsJsonObject("content").getAsJsonObject("values");
                patch.entrySet().forEach(field -> initial.add(field.getKey(), field.getValue()));
            }
        }
        restoreFields(initial);
        for (Component component : components) attach(component, form);
    }
    public void pauseSharedFields() {
        if (persistent == null) return;
        captureCashChecks();
        persistent.detach.forEach(Runnable::run);
        for (Component component : (Component[]) persistent.component) {
            if (component instanceof JTable table && table.isEditing()) table.getCellEditor().cancelCellEditing();
        }
        persistent = null;
    }
    private void applySharedFields(JsonObject updated) {
        if (persistent == null || !persistent.workspaceId.equals(updated.get("workspaceId").getAsString())
                || persistent.debounce.isRunning() || persistent.maximum.isRunning()) return;
        synchronized (pending) {
            if (pending.stream().anyMatch(event -> persistent.id.equals(event.get("formId").getAsString()))) return;
        }
        if (!updatingTableCell(persistent)) {
            JsonObject fields = updated.getAsJsonObject("sharedFields");
            restoreFields(fields == null ? new JsonObject() : fields);
        }
    }
    private void restoreFields(JsonObject fields) {
        restoring = true;
        try {
            restoreSharedFields.accept(fields);
            sharedBaseline = readSharedFields.get();
        } finally {
            restoring = false;
        }
    }
    private static boolean updatingTableCell(Form form) {
        for (Component component : (Component[]) form.component) {
            if (component instanceof JTable table && table.isEditing()) return true;
        }
        return false;
    }
    public void captureCashChecks(){if(persistent!=null)capture(persistent,"LEAVE","editing");}
    public boolean isDialogOpen(){return dialogOpen;}
    public void showHistory(){
        if(workspace==null)return;
        JDialog dialog=new JDialog(owner,"Balance Sheet History",true);
        JPanel panel=new JPanel(new BorderLayout(10,10));panel.setBorder(BorderFactory.createEmptyBorder(14,14,14,14));
        JTextField employee=new JTextField(16),date=new JTextField(10);JComboBox<String> action=new JComboBox<>(new String[]{"","INPUT","ADD","REMOVE","CLEAR","CANCEL","COMMIT","SUBMIT","REVISE","SYSTEM_REFRESH"});
        JPanel filters=new JPanel(new FlowLayout(FlowLayout.LEFT));JButton apply=new JButton("Apply filters"),more=new JButton("Older events"),compare=new JButton("Compare selected");
        filters.add(new JLabel("Employee"));filters.add(employee);filters.add(new JLabel("Date (yyyy-MM-dd)"));filters.add(date);filters.add(action);filters.add(apply);
        DefaultListModel<JsonObject> model=new DefaultListModel<>();JList<JsonObject> events=new JList<>(model);events.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        events.setCellRenderer(new DefaultListCellRenderer(){@Override public Component getListCellRendererComponent(JList<?> list,Object value,int index,boolean selected,boolean focus){
            JsonObject row=(JsonObject)value;return super.getListCellRendererComponent(list,"Revision "+row.get("revision")+" · "+row.get("eventType").getAsString()+" · "+row.get("employee").getAsString()+" · Received "+row.get("receivedAt").getAsString(),index,selected,focus);
        }});
        JTextArea snapshot=new JTextArea();snapshot.setEditable(false);snapshot.setLineWrap(true);snapshot.setWrapStyleWord(true);
        JSplitPane split=new JSplitPane(JSplitPane.VERTICAL_SPLIT,new JScrollPane(events),new JScrollPane(snapshot));split.setResizeWeight(.4);
        JPanel buttons=new JPanel(new FlowLayout(FlowLayout.RIGHT));JButton inspect=new JButton("Open snapshot");buttons.add(more);buttons.add(inspect);buttons.add(compare);
        String workspaceId=workspace.get("workspaceId").getAsString();final long[] cursor={Long.MAX_VALUE};
        java.util.function.Consumer<Boolean> load=older->{
            JsonObject request=new JsonObject();request.addProperty("workspaceId",workspaceId);request.addProperty("employee",employee.getText().trim());request.addProperty("date",date.getText().trim());request.addProperty("eventType",Objects.toString(action.getSelectedItem(),""));if(older)request.addProperty("before",cursor[0]);
            JsonObject result=await("Loading balance sheet history…",()->BalanceSheetService.workspace("HISTORY",request));if(result==null)return;
            if(!older)model.clear();for(var row:result.getAsJsonArray("events")){model.addElement(row.getAsJsonObject());cursor[0]=row.getAsJsonObject().get("eventId").getAsLong();}more.setEnabled(result.get("hasMore").getAsBoolean());
        };
        inspect.addActionListener(e->{JsonObject row=events.getSelectedValue();if(row==null)return;JsonObject request=new JsonObject();request.addProperty("workspaceId",workspaceId);request.add("eventId",row.get("eventId"));JsonObject result=await("Opening snapshot…",()->BalanceSheetService.workspace("EVENT",request));if(result!=null)snapshot.setText(new GsonBuilder().setPrettyPrinting().create().toJson(result));snapshot.setCaretPosition(0);});
        compare.addActionListener(e->{List<JsonObject> rows=events.getSelectedValuesList();if(rows.size()!=2){snapshot.setText("Select two history events to compare.");return;}
            JsonObject result=await("Comparing snapshots…",()->{JsonObject pair=new JsonObject();for(int i=0;i<2;i++){JsonObject request=new JsonObject();request.addProperty("workspaceId",workspaceId);request.add("eventId",rows.get(i).get("eventId"));pair.add(i==0?"selected":"compared",BalanceSheetService.workspace("EVENT",request).get("after"));}return pair;});
            if(result!=null){StringBuilder changes=new StringBuilder();diff(result.get("compared"),result.get("selected"),"sheet",changes);snapshot.setText(changes.length()==0?"No changes":changes.toString());snapshot.setCaretPosition(0);}
        });
        apply.addActionListener(e->load.accept(false));more.addActionListener(e->load.accept(true));panel.add(filters,BorderLayout.NORTH);panel.add(split,BorderLayout.CENTER);panel.add(buttons,BorderLayout.SOUTH);dialog.setContentPane(panel);dialog.setSize(1000,720);dialog.setLocationRelativeTo(owner);load.accept(false);dialog.setVisible(true);
    }
    private static void diff(JsonElement before,JsonElement after,String path,StringBuilder out){
        if(Objects.equals(before,after))return;
        if(before!=null&&after!=null&&before.isJsonObject()&&after.isJsonObject()){Set<String> keys=new TreeSet<>(before.getAsJsonObject().keySet());keys.addAll(after.getAsJsonObject().keySet());for(String key:keys)diff(before.getAsJsonObject().get(key),after.getAsJsonObject().get(key),path+" / "+key,out);return;}
        out.append(path).append("\nBefore: ").append(before==null?"Absent":before).append("\nAfter: ").append(after==null?"Removed":after).append("\n\n");
    }
    private void setStatus(String value){SwingUtilities.invokeLater(()->status.setText("History: "+value));}
    public int confirm(Component parent,Object message,String title,int option,int type) {
        if(!(message instanceof Component))return JOptionPane.showConfirmDialog(parent,message,title,option,type);
        return confirmEntry(parent, (Component) message, title, title, Map.of(), option, type);
    }
    public int confirmEntry(Component parent, Component message, String title, String kind,
                            Map<String, ? extends Component> fields, int option, int type) {
        return confirmEntry(parent, message, title, kind, fields, option, type, range.get());
    }

    /** History can be opened while a different period's draft is on screen. */
    public JsonObject confirmRevision(Component parent, Component message, BalanceSheetService.EditContext edit) {
        String title = "Edit Latest Submitted Balance Sheet";
        JsonObject previous = workspace;
        try {
            int choice = confirmEntry(parent, message, title, title, Map.of(), JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE, edit.workspaceRange());
            return choice == JOptionPane.OK_OPTION ? workspace : null;
        } finally {
            workspace = previous;
        }
    }

    private int confirmEntry(Component parent, Component message, String title, String kind,
                             Map<String, ? extends Component> fields, int option, int type, JsonObject selected) {
        captureCashChecks();
        JsonObject opened=await("Opening captured balance sheet entry…",()->openWorkspace(selected));
        if(opened==null)return JOptionPane.CANCEL_OPTION;workspace=opened;
        final Form[] holder=new Form[1];Form form=new Form(kind,message,()->capture(holder[0],"INPUT","editing"));holder[0]=form;
        form.fields=fields;
        if (!fields.isEmpty()) form.editor="web";
        form.workspaceId=opened.get("workspaceId").getAsString();
        JsonObject previous = selectDraft(opened, form, title);
        if (previous == null) return JOptionPane.CANCEL_OPTION;
        if (previous.has("formId")) {
            form.id=previous.get("formId").getAsString();
            form.revision=previous.get("revision").getAsLong();
            JsonObject previousContent=previous.getAsJsonObject("content");
            JsonObject values=previousContent.getAsJsonObject("values");
            if (form.fields.isEmpty() || !new JsonPrimitive(form.kind).equals(previousContent.get("kind"))) restore(message,"form",values);
            else form.fields.forEach((name, component)->restore(component,name,values));
        }
        dialogOpen=true;
        active=form;
        attach((Component)message,form);capture(form,"ADD","editing");
        try {
            Object[] options = {"Save", "Keep draft", "Discard draft"};
            int result=JOptionPane.showOptionDialog(parent,message,title,option,type,null,options,options[0]);
            capture(form,result==2?"CANCEL":"LEAVE",result==2?"cancelled":"editing");
            Boolean saved=await("Saving input history…",()->{drain();return true;});
            if(saved==null){JOptionPane.showMessageDialog(owner,"The input history could not be saved. This accounting change was not posted; captured input remains queued in this window.","Balance Sheet",JOptionPane.WARNING_MESSAGE);return JOptionPane.CANCEL_OPTION;}
            last=result==0?form:null;
            return result==0?JOptionPane.OK_OPTION:JOptionPane.CANCEL_OPTION;
        }finally{form.debounce.stop();form.maximum.stop();form.detach.forEach(Runnable::run);active=null;dialogOpen=false;}
    }

    private JsonObject selectDraft(JsonObject opened, Form form, String title) {
        List<JsonObject> matches = new ArrayList<>();
        // A revision's editable rows are specific to the selected submission and revision.
        if (!form.kind.equals("Edit Latest Submitted Balance Sheet")) {
            for (JsonElement value : opened.getAsJsonArray("drafts")) {
                JsonObject draft = value.getAsJsonObject();
                JsonObject content = draft.getAsJsonObject("content");
                boolean compatibleKind = new JsonPrimitive(form.kind).equals(content.get("kind"))
                        || !content.has("editor") && new JsonPrimitive(title).equals(content.get("kind"));
                if (compatibleKind
                        && new JsonPrimitive("editing").equals(content.get("status"))
                        && content.has("values") && content.get("values").isJsonObject()
                        && (!content.has("editor") || new JsonPrimitive(form.editor).equals(content.get("editor")))) matches.add(draft);
            }
        }
        if (matches.isEmpty()) return new JsonObject();
        if (matches.size() == 1) return matches.get(0);
        List<String> options = new ArrayList<>();
        for (JsonObject draft : matches) {
            JsonObject values = draft.getAsJsonObject("content").getAsJsonObject("values");
            String summary = values.entrySet().stream().map(Map.Entry::getValue).filter(JsonElement::isJsonPrimitive)
                    .map(JsonElement::getAsString).filter(value->!value.isBlank()).limit(3)
                    .collect(java.util.stream.Collectors.joining(" · "));
            options.add("Draft " + (options.size() + 1) + (summary.isEmpty() ? "" : " — " + summary));
        }
        options.add("Start a new entry");
        Object selection=JOptionPane.showInputDialog(owner,"Choose a draft to resume.","Balance Sheet",
                JOptionPane.PLAIN_MESSAGE,null,options.toArray(),options.get(0));
        if (selection==null) return null;
        int index=options.indexOf(selection);
        return index==matches.size()?new JsonObject():matches.get(index);
    }
    public int confirm(Component parent,Object message,String title,int option){return confirm(parent,message,title,option,JOptionPane.QUESTION_MESSAGE);}
    private <T>T await(String message,Callable<T> task){
        try{return ResponsiveTask.await(owner,message,task);}
        catch(Exception ex){failure=ex;setStatus("Unsaved · "+ex.getMessage());JOptionPane.showMessageDialog(owner,ex.getMessage(),"Input history unavailable",JOptionPane.WARNING_MESSAGE);return null;}
    }
    /** Called on the accounting worker immediately before one financial operation. */
    public void prepareMutation()throws Exception {
        prepareMutation(true, workspace);
    }
    public void prepareRevision(JsonObject selected) throws Exception {
        if (last == null || !last.workspaceId.equals(selected.get("workspaceId").getAsString()))
            throw new IllegalStateException("Reopen the submitted balance sheet before saving.");
        prepareMutation(true, selected);
    }
    public void prepareSheetSubmission() throws Exception {
        prepareMutation(false, workspace);
    }
    private void prepareMutation(boolean includeEntry, JsonObject selected) throws Exception {
        drain();if(failure!=null)throw failure;
        if(selected==null)throw new IllegalStateException("Open the current Balance Sheet before saving.");
        JsonObject context=new JsonObject();context.addProperty("workspaceId",selected.get("workspaceId").getAsString());context.addProperty("expectedRevision",selected.get("revision").getAsLong());
        if (includeEntry && last!=null) {
            synchronized (pending) {
                if (redirects.containsKey(last.id)) {
                    last=null;
                    throw new IllegalStateException("Another employee changed this entry. Your input was kept in a separate draft. Reopen it before posting.");
                }
            }
            context.addProperty("formId",last.id);
        }
        last=null;BalanceSheetService.useWorkspaceForNextChange(context);
    }
    private void changed(Form form,String type){
        if(restoring)return;
        if(!"INPUT".equals(type)){capture(form,type,"editing");return;}
        form.debounce.restart();if(!form.maximum.isRunning())form.maximum.start();setStatus("Unsaved");
    }
    private void attach(Component component,Form form){
        if(component instanceof JTextComponent field&&field.isEditable()) {
            DocumentListener listener=new DocumentListener(){private void update(){if(!form.persistent||field.isFocusOwner())changed(form,"INPUT");}public void insertUpdate(DocumentEvent e){update();}public void removeUpdate(DocumentEvent e){update();}public void changedUpdate(DocumentEvent e){update();}};
            field.getDocument().addDocumentListener(listener);form.detach.add(()->field.getDocument().removeDocumentListener(listener));
            FocusListener focus=new FocusAdapter(){@Override public void focusLost(FocusEvent e){capture(form,"LEAVE","editing");}};field.addFocusListener(focus);form.detach.add(()->field.removeFocusListener(focus));
        }
        if(component instanceof JComboBox<?> box){ActionListener listener=e->changed(form,"INPUT");box.addActionListener(listener);form.detach.add(()->box.removeActionListener(listener));}
        if(component instanceof JTable table) {
            TableModelListener listener=e->{if(!form.persistent||e.getType()==TableModelEvent.UPDATE&&e.getColumn()==1&&(table.isEditing()||table.isFocusOwner()))changed(form,e.getType()==TableModelEvent.DELETE?"REMOVE":e.getType()==TableModelEvent.INSERT?"ADD":"INPUT");};table.getModel().addTableModelListener(listener);form.detach.add(()->table.getModel().removeTableModelListener(listener));
            List<Runnable> editorListeners = new ArrayList<>();
            java.beans.PropertyChangeListener editor=e->{
                if (!"tableCellEditor".equals(e.getPropertyName())) return;
                editorListeners.forEach(Runnable::run);
                editorListeners.clear();
                if (table.isEditing() && table.getEditorComponent()!=null) {
                    int first = form.detach.size();
                    attach(table.getEditorComponent(), form);
                    editorListeners.addAll(form.detach.subList(first, form.detach.size()));
                    form.detach.subList(first, form.detach.size()).clear();
                }
            };
            table.addPropertyChangeListener(editor);
            form.detach.add(()->{table.removePropertyChangeListener(editor);editorListeners.forEach(Runnable::run);});
        }
        if(component instanceof Container container)for(Component child:container.getComponents())attach(child,form);
    }
    private void capture(Form form,String type,String status){
        if(form==null||restoring)return;form.debounce.stop();form.maximum.stop();
        JsonObject values=new JsonObject();
        if (form.persistent) {
            JsonObject current = readSharedFields.get();
            for (var field : current.entrySet()) {
                if (!Objects.equals(field.getValue(), sharedBaseline.get(field.getKey()))) values.add(field.getKey(), field.getValue());
            }
            if (values.size() == 0) return;
            sharedBaseline = current;
        } else if (!form.fields.isEmpty()) {
            form.fields.forEach((name, component)->collect(component,name,values,form));
        } else collect((Component)form.component,"form",values,form);
        JsonObject content=new JsonObject();content.addProperty("kind",form.kind);content.addProperty("status",status);content.add("values",values);
        if (!form.persistent) {
            if (!form.kind.equals("Edit Latest Submitted Balance Sheet")) content.addProperty("editor", form.editor);
            String serialized = content.toString();
            if (("INPUT".equals(type) || "LEAVE".equals(type)) && serialized.equals(form.lastCapture)) return;
            form.lastCapture = serialized;
        }
        JsonObject event=new JsonObject();event.addProperty("workspaceId",form.workspaceId);event.addProperty("formId",form.id);event.addProperty("formRevision",form.revision++);event.addProperty("eventKey",UUID.randomUUID().toString());event.addProperty("eventType",type);event.addProperty("capturedAt",Instant.now().toString());event.add("content",content);
        synchronized(pending){redirectCapture(event);pending.add(event);}setStatus("Unsaved");worker.submit(()->{try{drain();}catch(Exception ex){failure=ex;setStatus("Disconnected · Unsaved input retained");}});
    }

    private void redirectCapture(JsonObject event) {
        DraftRedirect redirect;
        while ((redirect=redirects.get(event.get("formId").getAsString())) != null) {
            event.addProperty("formId", redirect.formId());
            event.addProperty("formRevision", event.get("formRevision").getAsLong() - redirect.firstRevision());
            event.addProperty("eventKey", UUID.randomUUID().toString());
        }
    }
    private static void collect(Component c,String path,JsonObject out,Form form){
        if(c instanceof ui.components.VendorSelector vendor){out.addProperty(path,vendor.getSelectedVendorName());return;}
        if(c instanceof JTextComponent field&&field.isEditable()){out.addProperty(path,field.getText());return;}
        if(c instanceof JComboBox<?> box){out.addProperty(path,Objects.toString(box.isEditable()?box.getEditor().getItem():box.getSelectedItem(),""));return;}
        if(c instanceof JTable table){JsonArray rows=new JsonArray();for(int r=0;r<table.getModel().getRowCount();r++){JsonObject row=new JsonObject();Object key=table.getModel() instanceof DefaultTableModel m?m.getDataVector().get(r):Integer.valueOf(r);row.addProperty("rowId",form.rowIds.computeIfAbsent(key,k->UUID.randomUUID().toString()));for(int col=0;col<table.getModel().getColumnCount();col++)row.addProperty(table.getModel().getColumnName(col),Objects.toString(table.getModel().getValueAt(r,col),""));if(table.isEditing()&&table.getEditingRow()==r&&table.getEditorComponent() instanceof JTextComponent text)row.addProperty("editing "+table.getColumnName(table.getEditingColumn()),text.getText());rows.add(row);}out.add(path,rows);return;}
        if(c instanceof Container container){int i=0;String label="";for(Component child:container.getComponents()){if(child instanceof JLabel l)label=l.getText();collect(child,path+"."+(i++)+(label.isBlank()?"":" "+label),out,form);}}
    }
    private static void restore(Component component, String path, JsonObject values) {
        JsonElement saved = values.get(path);
        if (saved != null && saved.isJsonPrimitive()) {
            String value = saved.getAsString();
            if (component instanceof JTextComponent field && field.isEditable()) field.setText(value);
            if (component instanceof ui.components.VendorSelector vendor) {
                vendor.setSelectedVendorByName(value);
                return;
            }
            if (component instanceof JComboBox<?> box) {
                if (box.isEditable()) box.setSelectedItem(value);
                else {
                    int matched = -1;
                    for (int i = 0; i < box.getItemCount(); i++) {
                        if (!value.equals(Objects.toString(box.getItemAt(i), ""))) continue;
                        if (matched >= 0) return;
                        matched = i;
                    }
                    if (matched >= 0) box.setSelectedIndex(matched);
                }
            }
        }
        if (component instanceof Container container && !(component instanceof JTable) && !(component instanceof JComboBox<?>)) {
            int index = 0;
            String label = "";
            for (Component child : container.getComponents()) {
                if (child instanceof JLabel text) label = text.getText();
                restore(child, path+"."+(index++)+(label.isBlank()?"":" "+label), values);
            }
        }
    }
    private synchronized void drain()throws Exception {
        while(true){JsonObject next;synchronized(pending){next=pending.peek();}if(next==null){failure=null;return;}
            JsonObject saved;
            try {
                saved=BalanceSheetService.workspace("CAPTURE",next);
            } catch (java.sql.SQLException ex) {
                if (!(ex.getCause() instanceof services.LanApiClient.LanApiException api)
                        || !"BALANCE_SHEET_CONFLICT".equals(api.code())
                        || next.get("workspaceId").equals(next.get("formId"))) throw ex;
                synchronized (pending) {
                    redirects.put(next.get("formId").getAsString(),
                            new DraftRedirect(UUID.randomUUID().toString(), next.get("formRevision").getAsLong()));
                    pending.forEach(this::redirectCapture);
                }
                continue;
            }
            JsonObject opened=workspace;
            if(opened!=null&&opened.get("workspaceId").equals(next.get("workspaceId"))) opened.addProperty("revision",saved.get("revision").getAsLong());
            synchronized(pending){pending.remove();}failure=null;setStatus("Saved");
        }
    }
    @Override public void close(){poll.stop();if(active!=null)capture(active,"LEAVE","editing");pauseSharedFields();worker.shutdown();}
}
