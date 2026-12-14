package com.example.shoppingmall.order;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

@RestController
public class SalesController {
    public record Day(LocalDate date, long orders, long paid, long refunds) {}
    public record TopProduct(long productId, String name, long quantity) {}
    public record Sales(List<Day> days, List<TopProduct> topProducts, long previousNet) {}
    private final NamedParameterJdbcTemplate sql;

    public SalesController(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @GetMapping("/api/admin/sales")
    Sales sales(@RequestParam(defaultValue = "30") int days) {
        if (days < 1 || days > 90) throw new ResponseStatusException(BAD_REQUEST, "集計期間をご確認ください。");
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(days - 1L);
        var range = Map.of("start", Timestamp.valueOf(start.atStartOfDay()),
            "end", Timestamp.valueOf(today.plusDays(1).atStartOfDay()));
        var activity = sql.query("""
            SELECT day_key, SUM(order_count) AS orders, SUM(paid) AS paid, SUM(refund) AS refunded
            FROM (
                SELECT TRUNC(created_at) day_key, 1 order_count, amount_paid paid, 0 refund
                FROM mall_orders WHERE created_at >= :start AND created_at < :end
                UNION ALL
                SELECT TRUNC(cancelled_at), 0, 0, amount_paid
                FROM mall_orders WHERE cancelled_at >= :start AND cancelled_at < :end AND status = 'CANCELLED'
                UNION ALL
                SELECT TRUNC(resolved_at), 0, 0, refund_amount
                FROM mall_returns WHERE resolved_at >= :start AND resolved_at < :end AND status = 'APPROVED'
            ) events GROUP BY day_key ORDER BY day_key DESC
            """, Map.of("start",Timestamp.valueOf(start.minusDays(days).atStartOfDay()),"end",range.get("end")), (rs, row) -> new Day(rs.getDate("day_key").toLocalDate(), rs.getLong("orders"),
                rs.getLong("paid"), rs.getLong("refunded"))).stream()
                .collect(Collectors.toMap(Day::date, Function.identity()));
        var daily = new ArrayList<Day>();
        for (LocalDate date = today; !date.isBefore(start); date = date.minusDays(1))
            daily.add(activity.getOrDefault(date, new Day(date, 0, 0, 0)));

        var top = sql.query("""
            SELECT p.id, p.name, SUM(i.quantity) AS quantity
            FROM mall_order_items i JOIN mall_products p ON p.id = i.product_id
            JOIN mall_orders o ON o.id = i.order_id
            WHERE o.created_at >= :start AND o.created_at < :end AND o.status = 'PAID'
              AND NOT EXISTS (SELECT 1 FROM mall_returns r WHERE r.order_item_id = i.id AND r.status = 'APPROVED')
            GROUP BY p.id, p.name ORDER BY quantity DESC, p.id FETCH FIRST 5 ROWS ONLY
            """, range, (rs, row) -> new TopProduct(rs.getLong("id"), rs.getString("name"), rs.getLong("quantity")));
        long previousNet = activity.values().stream().filter(d -> d.date().isBefore(start))
            .mapToLong(d -> d.paid()-d.refunds()).sum();
        return new Sales(daily, top, previousNet);
    }
}
