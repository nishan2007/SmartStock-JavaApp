package ui.screens.customorders;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import javax.swing.*;
import java.lang.reflect.Field;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class CustomerPhoneLookupTest {
    private static <T> T edt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }

    private static void waitFor(Callable<Boolean> ready) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!edt(ready)) {
            if (System.nanoTime() > until) fail("Timed out awaiting phone lookup");
            Thread.sleep(20);
        }
    }

    @Test void unresolvedNumbersBlockConfirmationAndOldResultsCannotReplaceNewOnes() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var panel = edt(() -> new CustomerInfoPanel(phone -> {
            if (phone.equals("7058194")) {
                started.countDown();
                release.await(5,TimeUnit.SECONDS);
                finished.countDown();
                return JsonParser.parseString("{\"reserved\":false,\"customers\":[]}").getAsJsonObject();
            }
            return JsonParser.parseString("{\"reserved\":true,\"customers\":[]}").getAsJsonObject();
        }));
        JTextField phone = (JTextField)field(panel,"phoneField");
        edt(() -> {
            phone.setText("7058194");
            assertThrows(IllegalArgumentException.class,panel::requireResolvedPhone);
            return null;
        });
        assertTrue(started.await(5,TimeUnit.SECONDS));
        edt(() -> {phone.setText("7058195");return null;});
        waitFor(() -> ((JPanel)field(panel,"phoneMatches")).isVisible());
        release.countDown();
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        var settled = new CountDownLatch(1);
        edt(() -> {
            var timer = new Timer(150,e -> settled.countDown());
            timer.setRepeats(false);
            timer.start();
            return null;
        });
        assertTrue(settled.await(5,TimeUnit.SECONDS));
        edt(() -> {
            assertTrue(assertThrows(IllegalArgumentException.class,panel::requireResolvedPhone).getMessage().contains("Reserved"));
            phone.setText("7058194");
            return null;
        });
        waitFor(() -> field(panel,"phoneIssue")==null);
        edt(() -> {panel.requireResolvedPhone();return null;});
    }
    private static Object field(Object target,String name)throws Exception{Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
    @Test void phoneTypingShowsExplicitSelectionAndRetainsCustomerDiscounts()throws Exception {
        var reference=new java.util.concurrent.atomic.AtomicReference<CustomerInfoPanel>();
        var lookup=new CountDownLatch(1);
        SwingUtilities.invokeAndWait(()->{var panel=new CustomerInfoPanel(phone->{lookup.countDown();return JsonParser.parseString("""
          {"reserved":true,"customers":[{"customerId":42,"name":"Existing customer","phone":"+5927058194","accountNumber":"CA-42","email":"customer@example.com","active":true,"customOrderDiscountEnabled":true,"customOrderDiscountPercent":10,"customOrderDepositExempt":true}]}
          """).getAsJsonObject();});reference.set(panel);try{((JTextField)field(panel,"phoneField")).setText("7058194");}catch(Exception e){throw new RuntimeException(e);}});
        assertTrue(lookup.await(5,TimeUnit.SECONDS));
        var selected=new CountDownLatch(1);var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
        SwingUtilities.invokeAndWait(()->{Timer timer=new Timer(30,null);timer.addActionListener(event->{try{var panel=reference.get();JPanel matches=(JPanel)field(panel,"phoneMatches");if(matches.getComponentCount()==0)return;timer.stop();assertNull(panel.getSelectedCustomer());((JButton)matches.getComponent(0)).doClick();assertEquals(42,panel.getSelectedCustomer().customerId());assertEquals("Existing customer",panel.getCustomerName());assertTrue(panel.applyCustomerDiscount());assertTrue(panel.getSelectedCustomer().customOrderDepositExempt());selected.countDown();}catch(Throwable e){failure.set(e);timer.stop();selected.countDown();}});timer.start();});
        assertTrue(selected.await(5,TimeUnit.SECONDS));if(failure.get()!=null)throw new AssertionError(failure.get());
    }
}
