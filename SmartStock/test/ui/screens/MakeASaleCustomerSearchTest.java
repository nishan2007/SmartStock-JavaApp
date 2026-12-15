package ui.screens;

import org.junit.jupiter.api.Test;
import services.LanApiClient;
import services.LanJson;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MakeASaleCustomerSearchTest {
    private static MakeASale.CustomerAccountOption customer(String json) {
        return new MakeASale.CustomerAccountOption(LanJson.create().fromJson(json, LanApiClient.CustomerAccount.class));
    }

    @Test void findsMainAndAdditionalNumbersInCommonFormats() {
        var customer = customer("""
                {"customerId":1,"customerName":"Test Customer","accountNumber":"CA-100",
                 "phone":"+5927058194","additionalPhone1":"(622) 9461","additionalPhone2":"+1 (212) 555-0100"}
                """);
        var other = customer("""
                {"customerId":2,"customerName":"Other Customer","phone":"+5926000000"}
                """);
        var accounts = List.of(other, customer);

        for (String query : List.of("7058194", "705-8194", "+592 705 8194", "005927058194", "7058",
                "6229461", "+592 622-9461", "+1 (212) 555-0100", "2125550100")) {
            assertEquals(List.of(customer), MakeASale.matchingCustomerAccounts(accounts, query), query);
        }
        assertEquals(List.of(), MakeASale.matchingCustomerAccounts(accounts, "7058x"));
        assertEquals(List.of(), MakeASale.matchingCustomerAccounts(accounts, "+"));
    }

    @Test void preservesNameAndAccountNumberSearchForAccountsWithoutPhones() {
        var customer = customer("""
                {"customerId":1,"customerName":"Test Customer","accountNumber":"CA-100"}
                """);
        var accounts = List.of(customer);
        assertEquals(accounts, MakeASale.matchingCustomerAccounts(accounts, "test cust"));
        assertEquals(accounts, MakeASale.matchingCustomerAccounts(accounts, "ca-100"));
        assertEquals(accounts, MakeASale.matchingCustomerAccounts(accounts, ""));
        assertEquals(List.of(), MakeASale.matchingCustomerAccounts(accounts, "7058194"));
    }

    @Test void findsTheStoreExpenseAccountWithoutTypingTheStoreName() {
        var expense = new MakeASale.CustomerAccountOption(new LanApiClient.StoreExpenseAccount(1, "Deckers Skeldon Expense"));
        var customer = customer("""
                {"customerId":1,"customerName":"Deckers Skeldon","accountNumber":"CA-100"}
                """);
        var accounts = List.of(expense, customer);

        for (String query : List.of("Deckers Expense", "deckers exp", "expense", "Deckers Skeldon Expense", " Deckers Expense ")) {
            assertEquals(List.of(expense), MakeASale.matchingCustomerAccounts(accounts, query), query);
        }
        assertEquals("Deckers Skeldon Expense", expense.toString());
        assertEquals(List.of(), MakeASale.matchingCustomerAccounts(accounts, "Deckers Other Expense"));
        assertEquals(List.of(), MakeASale.matchingCustomerAccounts(List.of(customer), "Deckers Expense"));
    }
}
