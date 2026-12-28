package ui.helpers;

import java.awt.Window;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JOptionPane;
import services.ItemCustomerAccess.Filter;
import services.LanApiClient;

/** One per draft. Ignore late responses, including a response for the pre-resume customer. */
public final class SaleItemAccess {
    private Integer customer;
    private boolean started,loading;
    private int generation;
    private volatile Filter current;

    public Filter current(){return current;}
    public boolean product(long id){var f=current;return f!=null && f.product(id);}

    public void load(Window owner,Integer id,boolean restore,Consumer<Boolean> ready) {
        boolean changed=started && !Objects.equals(id,customer);
        if(!restore && !changed && started && (loading || current!=null)) return;
        customer=id;
        started=true;
        loading=true;
        current=null;
        int request=++generation;
        UiTaskRunner.submit(owner,"sale-access-"+request,()->LanApiClient.itemAccess(id),result->{
            if(request!=generation)return;
            loading=false;
            current=result;
            ready.accept(changed && !restore);
        },failure->{
            if(request!=generation)return;
            loading=false;
            if(JOptionPane.showConfirmDialog(owner,"Could not load customer access. Retry?\n"+failure.getMessage(),
                    "Item access",JOptionPane.YES_NO_OPTION)==JOptionPane.YES_OPTION)
                load(owner,id,true,ignored->ready.accept(changed && !restore));
        });
    }
}
