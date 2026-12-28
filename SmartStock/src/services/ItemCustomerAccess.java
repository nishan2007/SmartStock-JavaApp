package services;

import com.google.gson.JsonObject;
import java.sql.*;
import java.util.*;

/** Server-owned customer eligibility. Registers receive denied IDs, never other customers' grants. */
public final class ItemCustomerAccess {
    private ItemCustomerAccess() {}
    public record Rule(boolean restricted, Set<Integer> accounts, Set<Integer> types) {}
    public record Choice(int id, String name) {
        @Override public String toString() { return name; }
    }
    public record Editor(Rule rule, List<Choice> accounts, List<Choice> types) {}
    public record Filter(Set<Long> products, Set<Long> items, Set<Long> variants, Set<Long> hiddenGroups) {
        public boolean product(long id) {
            if (id <= -1_000_000_000L) return !variants.contains(-id-1_000_000_000L);
            return id < 0 ? !items.contains(-id) : !products.contains(id);
        }
        public boolean custom(Long item, Long variant) {
            return variant != null ? !variants.contains(variant) : item == null || !items.contains(item);
        }
        public boolean visible(long item, boolean group) {
            return group ? !hiddenGroups.contains(item) : !items.contains(item);
        }
        public boolean quick(CustomOrderQuickPicks.Quote quote) {
            return quote == null || quote.parts().stream().allMatch(p -> product(p.productId()));
        }
        public boolean line(Integer product, Long item, Long variant, CustomOrderQuickPicks.Quote quote) {
            return (product == null || product(product)) && custom(item,variant) && quick(quote);
        }
    }
    static Filter filter(Connection c, Integer customer) throws SQLException {
        Set<Long> products=new HashSet<>(), items=new HashSet<>(), variants=new HashSet<>(), hidden=new HashSet<>();
        try (var ps=c.prepareStatement("""
                SELECT r.product_id,r.custom_item_id,r.custom_variant_id
                FROM item_customer_rules r
                WHERE NOT EXISTS (
                    SELECT 1 FROM customer_accounts a WHERE a.customer_id=? AND a.is_active AND a.internal_expense_location_id IS NULL AND
                    (EXISTS (SELECT 1 FROM item_customer_accounts g
                             WHERE g.rule_id=r.rule_id AND g.customer_id=a.customer_id)
                     OR EXISTS (SELECT 1 FROM item_customer_types t JOIN customer_types ct USING(customer_type_id)
                                WHERE t.rule_id=r.rule_id AND ct.is_active AND t.customer_type_id=a.customer_type_id)))
                """)) {
            ps.setObject(1,customer,Types.INTEGER);
            try(var rs=ps.executeQuery()) {
                while(rs.next()) {
                    if(rs.getObject(1)!=null) products.add(rs.getLong(1));
                    else if(rs.getObject(2)!=null) items.add(rs.getLong(2));
                    else variants.add(rs.getLong(3));
                }
            }
        }
        if(!variants.isEmpty()) {
            try(var ps=c.prepareStatement("""
                    SELECT custom_item_id FROM custom_order_item_variants WHERE is_active
                    GROUP BY custom_item_id HAVING bool_and(custom_variant_id=ANY(?))
                    """)) {
                ps.setArray(1,c.createArrayOf("bigint",variants.toArray()));
                try(var rs=ps.executeQuery()){while(rs.next()) hidden.add(rs.getLong(1));}
            }
        }
        return new Filter(products,items,variants,hidden);
    }

    static void checkLines(Connection c, Integer customer, List<ServerCustomOrderDataService.OrderLineRequest> lines)
            throws SQLException {
        var access=filter(c,customer);
        Set<Long> items=new HashSet<>();
        for(var line:lines) {
            if (!access.line(line.inventoryProductId(),line.customItemId(),line.customVariantId(),line.quickPick()))
                throw denied(line.itemName());
            if(line.customItemId()!=null) items.add(line.customItemId());
            else if(line.customVariantId()!=null) throw denied(line.itemName());
        }
        if(items.isEmpty()) return;
        // Never let an omitted or unrelated variant select the parent's access rule.
        Map<Long,Set<Long>> variants=new HashMap<>();
        try(var ps=c.prepareStatement("""
                SELECT i.custom_item_id, v.custom_variant_id FROM custom_order_items i
                LEFT JOIN custom_order_item_variants v ON v.custom_item_id=i.custom_item_id AND v.is_active
                WHERE i.has_variants AND i.custom_item_id=ANY(?)
                """)) {
            ps.setArray(1,c.createArrayOf("bigint",items.toArray()));
            try(var rs=ps.executeQuery()) {
                while(rs.next()) {
                    var ids=variants.computeIfAbsent(rs.getLong(1),ignored->new HashSet<>());
                    if(rs.getObject(2)!=null) ids.add(rs.getLong(2));
                }
            }
        }
        for(var line:lines) {
            var ids=variants.get(line.customItemId());
            if(ids==null ? line.customVariantId()!=null : !ids.contains(line.customVariantId()))
                throw denied(line.itemName());
        }
    }

    static final class Denied extends SQLException {
        Denied(String name) { super("Customer access changed or unavailable for "+name+". Remove the item or select an eligible customer.","22023"); }
    }
    static Denied denied(String name) { return new Denied(name); }

    private static String column(String kind) {
        return switch(kind) {
            case "product" -> "product_id";
            case "item" -> "custom_item_id";
            case "variant" -> "custom_variant_id";
            default -> throw new IllegalArgumentException("Unknown item type.");
        };
    }
    static void save(Connection c,String kind,long id,JsonObject data) throws SQLException {
        if(!data.has("customerAccess")) return; // older clients leave the rule untouched
        Rule rule=LanJson.create().fromJson(data.get("customerAccess"),Rule.class);
        if(rule==null || rule.accounts()==null || rule.types()==null ||
           (rule.restricted() && rule.accounts().isEmpty() && rule.types().isEmpty()))
            throw new IllegalArgumentException("Select a customer or customer type.");
        String key=column(kind);
        try(var ps=c.prepareStatement("DELETE FROM item_customer_rules WHERE "+key+"=?")) {
            ps.setLong(1,id);
            ps.executeUpdate();
        }
        if(!rule.restricted()) return;
        try(var ps=c.prepareStatement("INSERT INTO item_customer_rules("+key+") VALUES (?) RETURNING rule_id")) {
            ps.setLong(1,id);
            try(var rs=ps.executeQuery()) {
                rs.next();
                insert(c,rs.getLong(1),rule.accounts(),true);
                insert(c,rs.getLong(1),rule.types(),false);
            }
        }
    }
    private static void insert(Connection c,long rule,Set<Integer> ids,boolean accounts) throws SQLException {
        if(ids.isEmpty()) return;
        try(var ps=c.prepareStatement(accounts
                ? "INSERT INTO item_customer_accounts(rule_id,customer_id) VALUES (?,?)"
                : "INSERT INTO item_customer_types(rule_id,customer_type_id) VALUES (?,?)")) {
            for(int id:ids){ps.setLong(1,rule);ps.setInt(2,id);ps.addBatch();}
            ps.executeBatch();
        }
    }
    static Editor editor(Connection c,String kind,long id) throws SQLException {
        Set<Integer> accounts=new HashSet<>(),types=new HashSet<>();
        boolean restricted=false;
        try(var ps=c.prepareStatement("SELECT rule_id FROM item_customer_rules WHERE "+column(kind)+"=?")) {
            ps.setLong(1,id);
            try(var rs=ps.executeQuery()) {
                if(rs.next()) {
                    restricted=true;
                    readIds(c,rs.getLong(1),accounts,"SELECT customer_id FROM item_customer_accounts WHERE rule_id=?");
                    readIds(c,rs.getLong(1),types,"SELECT customer_type_id FROM item_customer_types WHERE rule_id=?");
                }
            }
        }
        return new Editor(new Rule(restricted,accounts,types),
                choices(c,"SELECT customer_id,name, is_active FROM customer_accounts WHERE internal_expense_location_id IS NULL ORDER BY name"),
                choices(c,"SELECT customer_type_id,name,is_active FROM customer_types ORDER BY name"));
    }
    private static void readIds(Connection c,long id,Set<Integer> ids,String sql)throws SQLException {
        try(var ps=c.prepareStatement(sql)){
            ps.setLong(1,id);
            try(var rs=ps.executeQuery()){while(rs.next()) ids.add(rs.getInt(1));}
        }
    }
    private static List<Choice> choices(Connection c,String sql)throws SQLException {
        List<Choice> result=new ArrayList<>();
        try(var ps=c.prepareStatement(sql);var rs=ps.executeQuery()){
            while(rs.next()) result.add(new Choice(rs.getInt(1),rs.getString(2)+" (#"+rs.getInt(1)+")"+(rs.getBoolean(3)?"":" (inactive)")));
        }
        return result;
    }
}
