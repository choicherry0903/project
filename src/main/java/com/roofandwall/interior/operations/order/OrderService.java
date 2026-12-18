package com.roofandwall.interior.operations.order;

import com.roofandwall.interior.finance.material.MaterialCostService;
import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.operations.order.PurchaseOrder.Event;
import com.roofandwall.interior.operations.order.PurchaseOrder.Item;
import com.roofandwall.interior.operations.order.PurchaseOrder.Material;
import com.roofandwall.interior.operations.order.PurchaseOrder.Source;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;

import static com.roofandwall.interior.operations.order.PurchaseOrder.DISPLAY;

@Service
@Transactional(readOnly = true)
public class OrderService {
    private final JdbcClient jdbc;
    private final OperationsSite sites;
    private final Clock clock;
    private final MaterialCostService costs;

    public OrderService(JdbcClient jdbc, OperationsSite sites, Clock clock, MaterialCostService costs) {
        this.jdbc = jdbc;
        this.sites = sites;
        this.clock = clock;
        this.costs = costs;
    }

    private static Material material(ResultSet r) throws SQLException {
        return new Material(r.getLong("material_id"), r.getString("category"), r.getString("name"),
                r.getString("unit"), r.getString("brand"), r.getString("product_code"), r.getString("color"),
                r.getString("material_size"), r.getLong("selling_price"));
    }

    public List<Material> catalog(long company) {
        return jdbc.sql("""
                SELECT id AS material_id, category, name, unit, brand, product_code, color, material_size, selling_price
                FROM interior_cms.materials WHERE company_id=:company AND active ORDER BY category,name,id
                """).param("company", company).query((r,n) -> material(r)).list();
    }

    public List<Source> sources(long company, long project) {
        return jdbc.sql("""
                SELECT i.id, i.name, i.category, i.unit, i.quantity, i.quantity_missing, e.id AS estimate_id,
                       e.revision, e.confirmed_at
                FROM interior_cms.estimate_items i
                JOIN interior_cms.estimates e ON e.company_id=i.company_id AND e.id=i.estimate_id
                JOIN interior_cms.construction_projects p ON p.company_id=e.company_id AND p.id=e.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
                WHERE e.company_id=:company AND e.project_id=:project AND NOT e.archived AND NOT c.archived
                ORDER BY e.revision DESC, i.id
                """).param("company", company).param("project", project)
                .query((r,n) -> new Source(r.getLong("id"), r.getLong("estimate_id"), r.getInt("revision"),
                        r.getString("category"), r.getString("name"), r.getString("unit"),
                        r.getBoolean("quantity_missing") ? "" : PurchaseOrder.value(r.getBigDecimal("quantity")),
                        r.getObject("confirmed_at") != null)).list();
    }

    private static final String SCOPE = """
            FROM interior_cms.purchase_orders o
            JOIN interior_cms.construction_projects p ON p.company_id=o.company_id AND p.id=o.project_id
            JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
            """;
    private static final String FILTER = """
             WHERE o.company_id=:company AND o.project_id=:project AND NOT c.archived
            """;
    private static final String RETURNED = """
            COALESCE((SELECT SUM(rt.quantity) FROM interior_cms.purchase_order_returns rt
                WHERE rt.company_id=o.company_id AND rt.purchase_order_id=o.id AND rt.item_id=i.id),0)
            """;
    private static final String ALL_EVENTS = """
            (SELECT id, company_id, purchase_order_id, item_id, created_at, created_by, event_type, quantity, note
             FROM interior_cms.purchase_order_events
             UNION ALL
             SELECT id, company_id, purchase_order_id, item_id, created_at, created_by, 'RETURN', quantity, reason
             FROM interior_cms.purchase_order_returns)
            """;

    public List<PurchaseOrder> orders(long company, long project) {
        return read(company, project, null);
    }

    private List<PurchaseOrder> read(long company, long project, Long target) {
        // 5단계 DB에서는 반품 테이블을 참조하지 않는다.
        boolean finance = costs.ready();
        String where = FILTER + (target == null ? "" : " AND o.id=:target");
        var query = jdbc.sql("""
                SELECT o.*, staff.display_name AS author, i.id AS item_id, i.version AS item_version,
                       i.material_id, i.required_quantity, i.quantity, i.received_quantity, i.unit_cost,
                       i.estimate_item_id, e.id AS estimate_id, e.revision, source.name AS source_name,
                       m.category, m.name, m.unit, m.brand, m.product_code, m.color, m.material_size, m.selling_price,
                """ + (finance ? RETURNED : "0") + " AS returned_quantity " + SCOPE + """
                LEFT JOIN interior_cms.staff_accounts staff ON staff.company_id=o.company_id AND staff.id=o.created_by
                LEFT JOIN interior_cms.purchase_order_items i ON i.company_id=o.company_id AND i.purchase_order_id=o.id
                LEFT JOIN interior_cms.materials m ON m.company_id=i.company_id AND m.id=i.material_id
                LEFT JOIN interior_cms.estimate_items source ON source.company_id=i.company_id AND source.id=i.estimate_item_id
                LEFT JOIN interior_cms.estimates e ON e.company_id=o.company_id AND e.project_id=o.project_id
                     AND e.id=source.estimate_id AND NOT e.archived
                """ + where + " ORDER BY o.id DESC, i.id").param("company",company).param("project",project);
        if (target != null) query.param("target",target);
        var today = LocalDate.now(clock);
        var orders = new LinkedHashMap<Long,PurchaseOrder>();
        query.query(r -> {
            long id = r.getLong("id");
            if (!orders.containsKey(id)) {
                String status = r.getString("status");
                var expected = r.getObject("expected_date",LocalDate.class);
                boolean late = expected.isBefore(today) && ("ORDERED".equals(status) || "PARTIAL".equals(status));
                orders.put(id,new PurchaseOrder(id,r.getLong("version"),r.getString("supplier_name"),expected,status,
                        r.getString("memo"),r.getString("cancel_reason"),r.getString("author"),
                        DISPLAY.format(r.getObject("created_at",OffsetDateTime.class)),
                        r.getString("request_key") != null && r.getObject("created_by") != null,late,
                        new ArrayList<>(),new ArrayList<>()));
            }
            if (r.getObject("item_id") != null) {
                Long estimate = r.getObject("estimate_id",Long.class);
                orders.get(id).items().add(new Item(r.getLong("item_id"),r.getLong("item_version"),material(r),
                        r.getBigDecimal("required_quantity"),r.getBigDecimal("quantity"),r.getBigDecimal("received_quantity"),
                        r.getBigDecimal("returned_quantity"),r.getLong("unit_cost"),
                        r.getObject("estimate_item_id",Long.class),estimate,r.getInt("revision"),
                        estimate == null ? null : r.getString("source_name")));
            }
        });
        if (target == null && !orders.isEmpty()) {
            var events = finance ? ALL_EVENTS : "interior_cms.purchase_order_events";
            jdbc.sql("""
                    SELECT v.*, staff.display_name, m.name
                    """ + SCOPE + " JOIN " + events + """
                     v ON v.company_id=o.company_id AND v.purchase_order_id=o.id
                    LEFT JOIN interior_cms.staff_accounts staff ON staff.company_id=v.company_id AND staff.id=v.created_by
                    LEFT JOIN interior_cms.purchase_order_items i ON i.company_id=o.company_id
                        AND i.purchase_order_id=o.id AND i.id=v.item_id
                    LEFT JOIN interior_cms.materials m ON m.company_id=i.company_id AND m.id=i.material_id
                    """ + FILTER + " ORDER BY v.created_at DESC, v.id DESC").param("company",company).param("project",project)
                    .query(r -> {
                        var order = orders.get(r.getLong("purchase_order_id"));
                        var qty = r.getBigDecimal("quantity");
                        if (order != null) order.events().add(new Event(r.getObject("item_id",Long.class),
                                r.getString("name"),r.getString("event_type"),qty == null ? null : PurchaseOrder.value(qty),
                                r.getString("note"),r.getString("display_name"),
                                DISPLAY.format(r.getObject("created_at",OffsetDateTime.class))));
                    });
        }
        return List.copyOf(orders.values());
    }

    @Transactional
    public long registerMaterial(long company, long project, long staff, OrderForm.Material form) {
        sites.lock(company,project);
        if (!OrderForm.validKey(form.getRequestKey())) throw new IllegalArgumentException("자재 등록 화면을 다시 열어 주세요.");
        form.validate();
        long price = OrderForm.money(form.getSellingPrice(), "판매 단가");
        return insertMaterial(company,staff,form,price,form.getRequestKey());
    }

    private long insertMaterial(long company, long staff, OrderForm.Material item, long sellingPrice, String key) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO interior_cms.materials
                    (company_id,created_at,updated_at,category,name,unit,brand,product_code,color,
                     material_size,selling_price,active,created_by,request_key)
                VALUES (:company,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:category,:name,:unit,:brand,:code,
                        :color,:size,:price,TRUE,:staff,:key)
                """).param("company",company).param("category",item.getCategory()).param("name",item.getName())
                .param("unit",item.getUnit()).param("brand",item.getBrand()).param("code",item.getProductCode())
                .param("color",item.getColor()).param("size",item.getMaterialSize()).param("price",sellingPrice)
                .param("staff",staff).param("key",key).update(keys,"id");
        return keys.getKey().longValue();
    }

    private record Identity(String category, String name, String unit) {}

    @Transactional
    public long order(long company, long project, long staff, OrderForm form) {
        var lines = form.validate();
        sites.lock(company,project);
        // 1회 전송 키는 자재를 만들기 전에 검사한다. 같은 키의 다른 내용도 조용히 버리지 않는다.
        if (jdbc.sql("SELECT COUNT(*) FROM interior_cms.purchase_orders WHERE company_id=:company AND request_key=:key")
                .param("company",company).param("key",form.getRequestKey()).query(Long.class).single() != 0)
            throw new org.springframework.dao.DuplicateKeyException("이미 처리한 발주 요청입니다.");
        var active = new HashSet<Long>();
        var plain = new HashMap<Identity,Long>();
        for (var material : catalog(company)) {
            active.add(material.id());
            if (material.brand() == null && material.code() == null && material.color() == null && material.size() == null)
                plain.putIfAbsent(new Identity(material.category(),material.name(),material.unit()),material.id());
        }
        var sourceIds = new HashSet<Long>();
        if (lines.stream().anyMatch(line -> line.item().getEstimateItemId() != null))
            sources(company,project).forEach(s -> sourceIds.add(s.id()));
        for (var line : lines) {
            var item = line.item();
            if (item.getMaterialId() != null && !active.contains(item.getMaterialId()))
                throw new IllegalArgumentException("현재 업체에서 사용 중인 자재를 선택해 주세요.");
            if (item.getEstimateItemId() != null && !sourceIds.contains(item.getEstimateItemId()))
                throw new IllegalArgumentException("이 현장에서 조회할 수 있는 견적 품목을 선택해 주세요.");
        }
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO interior_cms.purchase_orders
                    (company_id,created_at,updated_at,project_id,supplier_name,expected_date,status,memo,created_by,request_key)
                VALUES (:company,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:project,:supplier,:expected,'ORDERED',:memo,:staff,:key)
                """).param("company",company).param("project",project).param("supplier",form.getSupplierName())
                .param("expected",form.getExpectedDate()).param("memo",form.getMemo()).param("staff",staff)
                .param("key",form.getRequestKey()).update(keys,"id");
        long id = keys.getKey().longValue();
        for (var line : lines) {
            var item = line.item();
            // 구매 단가와 판매 단가는 별개다. 상세 규격이 없는 동일한 자재만 재사용한다.
            long material = item.getMaterialId() != null ? item.getMaterialId() : plain.computeIfAbsent(
                    new Identity(item.getCategory(),item.getName(),item.getUnit()),
                    ignored -> insertMaterial(company,staff,item,0,UUID.randomUUID().toString()));
            jdbc.sql("""
                    INSERT INTO interior_cms.purchase_order_items
                        (company_id,created_at,updated_at,purchase_order_id,material_id,required_quantity,
                         quantity,received_quantity,unit_cost,estimate_item_id)
                    VALUES (:company,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:id,:material,:required,:qty,0,:price,:source)
                    """).param("company",company).param("id",id).param("material",material)
                    .param("required",line.required()).param("qty",line.ordered()).param("price",line.cost())
                    .param("source",item.getEstimateItemId()).update();
        }
        return id;
    }

    private PurchaseOrder lock(long company, long project, long id, long version) {
        sites.lock(company,project);
        jdbc.sql("""
                SELECT id FROM interior_cms.purchase_orders
                WHERE company_id=:company AND project_id=:project AND id=:id FOR UPDATE
                """).param("company",company).param("project",project).param("id",id).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var order = read(company,project,id).getFirst();
        if (order.version() != version) throw conflict();
        return order;
    }

    @Transactional
    public void receive(long company, long project, long staff, long id, long version,
                        Long itemId, String quantity, boolean complete, String note) {
        var order = lock(company,project,id,version);
        if (!order.editable()) throw conflict();
        OrderForm.text(note,"입고 메모",500,false);
        if (complete && (itemId != null || quantity != null && !quantity.isBlank()))
            throw new IllegalArgumentException("전체 입고와 품목별 입고는 따로 처리해 주세요.");
        if (!complete && order.items().stream().noneMatch(i -> Objects.equals(i.id(),itemId)))
            throw new IllegalArgumentException("해당 발주의 품목을 확인해 주세요.");
        boolean finished = true;
        for (var item : order.items()) {
            if (item.remaining().signum() == 0) {
                if (Objects.equals(item.id(),itemId)) throw conflict();
                continue;
            }
            if (!complete && !Objects.equals(item.id(),itemId)) {
                finished = false;
                continue;
            }
            var added = complete ? item.remaining() : OrderForm.units(quantity,"입고 수량");
            int comparison = added.compareTo(item.remaining());
            if (comparison > 0) throw new IllegalArgumentException("미입고 수량보다 많이 입고할 수 없습니다.");
            if (comparison < 0) finished = false;
            costs.sync(company,project,staff,order,item,item.received().add(added));
            int changed = jdbc.sql("""
                    UPDATE interior_cms.purchase_order_items SET received_quantity=received_quantity+:qty,
                        version=version+1,updated_at=CURRENT_TIMESTAMP
                    WHERE company_id=:company AND purchase_order_id=:orderId AND id=:item AND version=:version
                      AND received_quantity+:qty<=quantity
                    """).param("company",company).param("orderId",id).param("item",item.id())
                    .param("version",item.version()).param("qty",added).update();
            if (changed != 1) throw conflict();
            event(company,staff,id,item.id(),"RECEIVE",added,note);
        }
        update(company,project,order,finished ? "RECEIVED" : "PARTIAL",null);
    }

    @Transactional
    public void returnItem(long company, long project, long staff, long id, long version,
                           long itemId, String quantity, String reason) {
        costs.requireReturnAccess(company,staff);
        var order = lock(company,project,id,version);
        if (!order.returnable()) throw conflict();
        var item = order.items().stream().filter(i -> i.id() == itemId).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("해당 발주의 품목을 확인해 주세요."));
        OrderForm.text(reason,"반품 사유",500,true);
        var returned = OrderForm.units(quantity,"반품 수량");
        if (returned.compareTo(item.received()) > 0)
            throw new IllegalArgumentException("현재 입고 수량보다 많이 반품할 수 없습니다.");
        var net = item.received().subtract(returned);
        costs.sync(company,project,staff,order,item,net);
        int changed = jdbc.sql("""
                UPDATE interior_cms.purchase_order_items SET received_quantity=:net,
                    version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND purchase_order_id=:orderId AND id=:item
                  AND version=:version AND received_quantity=:received
                """).param("company",company).param("orderId",id).param("item",itemId)
                .param("version",item.version()).param("net",net).param("received",item.received()).update();
        if (changed != 1) throw conflict();
        jdbc.sql("""
                INSERT INTO interior_cms.purchase_order_returns
                    (company_id,purchase_order_id,item_id,created_by,quantity,reason)
                VALUES (:company,:orderId,:item,:staff,:qty,:reason)
                """).param("company",company).param("orderId",id).param("item",itemId).param("staff",staff)
                .param("qty",returned).param("reason",reason).update();
        // 교환·재발주는 별도 발주로 남긴다. 종결된 발주 및 취소 사유는 그대로 보존한다.
        update(company,project,order,order.status(),order.reason());
    }

    @Transactional
    public void cancel(long company, long project, long staff, long id, long version, String reason) {
        var order = lock(company,project,id,version);
        if (!order.editable()) throw conflict();
        OrderForm.text(reason,"취소 사유",500,true);
        update(company,project,order,"CANCELLED",reason);
        event(company,staff,id,null,"CANCEL",null,reason);
    }

    private void update(long company, long project, PurchaseOrder order, String status, String reason) {
        int changed = jdbc.sql("""
                UPDATE interior_cms.purchase_orders SET status=:status,cancel_reason=:reason,
                    version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                  AND status=:previous
                """).param("company",company).param("project",project).param("id",order.id())
                .param("version",order.version()).param("status",status).param("previous",order.status())
                .param("reason",reason).update();
        if (changed != 1) throw conflict();
    }

    private void event(long company, long staff, long order, Long item, String type, BigDecimal quantity, String note) {
        jdbc.sql("""
                INSERT INTO interior_cms.purchase_order_events
                    (company_id,purchase_order_id,item_id,created_by,event_type,quantity,note)
                VALUES (:company,:orderId,:item,:staff,:type,:qty,:note)
                """).param("company",company).param("orderId",order).param("item",item).param("staff",staff)
                .param("type",type).param("qty",quantity).param("note",note == null || note.isBlank() ? null : note).update();
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("이미 처리된 발주이거나 다른 화면에서 변경했습니다.");
    }
}
