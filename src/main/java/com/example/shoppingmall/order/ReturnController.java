package com.example.shoppingmall.order;

import com.example.shoppingmall.auth.MemberService;
import com.example.shoppingmall.product.ProductService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigInteger;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@RestController
public class ReturnController {
    public record ReturnRequest(@Positive long productId, @NotBlank @Size(max = 500) String reason) {}
    public record Decision(@NotNull Boolean approved) {}
    public record ReturnRow(long orderItemId, long orderId, long productId, String productName,
                            int quantity, String status, String reason, long refundAmount) {}
    public record ReturnPage(List<ReturnRow> returns, boolean hasNext) {}
    private record Line(long id, long productId, long value, int quantity) {}
    private static final String RETURNS = """
        SELECT i.id, i.order_id, i.product_id, i.product_name, i.quantity, r.status, r.reason, r.refund_amount
        FROM mall_returns r JOIN mall_order_items i ON i.id = r.order_item_id
        JOIN mall_orders o ON o.id = i.order_id
        """;
    private static final RowMapper<ReturnRow> RETURN = (rs, row) -> new ReturnRow(
        rs.getLong("id"), rs.getLong("order_id"), rs.getLong("product_id"), rs.getString("product_name"),
        rs.getInt("quantity"), rs.getString("status"), rs.getString("reason"), rs.getLong("refund_amount"));
    private final JdbcTemplate sql;
    private final MemberService members;
    private final ProductService products;
    private final OrderRepository orders;

    public ReturnController(JdbcTemplate sql, MemberService members, ProductService products, OrderRepository orders) {
        this.sql = sql;
        this.members = members;
        this.products = products;
        this.orders = orders;
    }

    @GetMapping("/api/returns")
    List<ReturnRow> ownReturns(Authentication auth) {
        return sql.query(RETURNS + " WHERE o.member_id = ? ORDER BY r.requested_at DESC, i.id DESC",
            RETURN, members.current(auth).id());
    }

    @PostMapping("/api/orders/{orderId}/returns")
    @Transactional
    ReturnRow request(Authentication auth, @PathVariable long orderId, @Valid @RequestBody ReturnRequest body) {
        long memberId = members.current(auth).id();
        members.lockEntity(memberId);
        var order = orders.findByIdAndMember_Id(orderId, memberId)
            .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "注文が見つかりません。"));
        if (!order.getStatus().equals("PAID") || order.getShippingStatus() != OrderEntity.ShippingStatus.DELIVERED)
            throw new ResponseStatusException(CONFLICT, "配達済みの商品だけ返品できます。");

        long itemId = sql.query("SELECT id FROM mall_order_items WHERE order_id = ? AND product_id = ?",
            (rs, row) -> rs.getLong("id"), orderId, body.productId()).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "注文明細が見つかりません。"));
        var existing = sql.query(RETURNS + " WHERE i.id = ?", RETURN, itemId);
        if (!existing.isEmpty()) return existing.getFirst();
        sql.update("INSERT INTO mall_returns (order_item_id, status, reason) VALUES (?, 'REQUESTED', ?)",
            itemId, body.reason().strip());
        return read(itemId);
    }

    @GetMapping("/api/admin/returns")
    ReturnPage requests(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "REQUESTED") String status) {
        if (page < 0 || !Set.of("REQUESTED", "APPROVED", "REJECTED").contains(status))
            throw new ResponseStatusException(BAD_REQUEST, "検索条件をご確認ください。");
        var rows = sql.query(RETURNS + """
             WHERE r.status = ? ORDER BY r.requested_at DESC, i.id DESC OFFSET ? ROWS FETCH NEXT 31 ROWS ONLY
            """, RETURN, status, (long) page * 30);
        return new ReturnPage(rows.subList(0, Math.min(30, rows.size())), rows.size() > 30);
    }

    @PutMapping("/api/admin/returns/{itemId}")
    @Transactional
    ReturnRow decide(@PathVariable long itemId, @Valid @RequestBody Decision decision) {
        var current = read(itemId);
        long memberId = orders.findMemberId(current.orderId()).orElseThrow();
        var member = members.lockEntity(memberId);
        current = read(itemId);
        String next = decision.approved() ? "APPROVED" : "REJECTED";
        if (current.status().equals(next)) return current;
        if (!current.status().equals("REQUESTED"))
            throw new ResponseStatusException(CONFLICT, "処理済みの返品申請です。");

        long refund = 0;
        long restored = 0;
        long revoked = 0;
        if (decision.approved()) {
            var order = orders.findByIdAndMember_Id(current.orderId(), memberId).orElseThrow();
            var lines = sql.query("""
                SELECT id, product_id, unit_price, quantity FROM mall_order_items WHERE order_id = ? ORDER BY id
                """, (rs, row) -> new Line(rs.getLong("id"), rs.getLong("product_id"),
                    rs.getLong("unit_price") * rs.getInt("quantity"), rs.getInt("quantity")), current.orderId());
            long before = 0;
            for (var line : lines) {
                long after = before + line.value();
                if (line.id() == itemId) {
                    long paidAndPoints = order.getAmountPaid() + order.getPointsUsed();
                    long netBefore = apportioned(paidAndPoints, before, order.getSubtotal());
                    long netAfter = apportioned(paidAndPoints, after, order.getSubtotal());
                    if (paidAndPoints > 0) {
                        refund = share(order.getAmountPaid(), netBefore, netAfter, paidAndPoints);
                        restored = netAfter - netBefore - refund;
                    }
                    revoked = share(order.getPointsEarned(), before, after, order.getSubtotal());
                    var product = products.lockEntity(line.productId());
                    products.changeStock(product,Math.addExact(product.getStock(), line.quantity()),"RETURN",order.getId());
                    break;
                }
                before = after;
            }
            // Older approvals can differ by one yen or point from the current allocation.
            var previouslySettled = sql.queryForObject("""
                SELECT COALESCE(SUM(r.refund_amount), 0), COALESCE(SUM(r.restored_points), 0)
                FROM mall_returns r JOIN mall_order_items i ON i.id = r.order_item_id
                WHERE i.order_id = ? AND r.status = 'APPROVED'
                """, (rs, row) -> new long[] {rs.getLong(1), rs.getLong(2)}, current.orderId());
            refund = Math.min(refund, Math.max(0, order.getAmountPaid() - previouslySettled[0]));
            restored = Math.min(restored, Math.max(0, order.getPointsUsed() - previouslySettled[1]));
            member.setPoints(member.getPoints() + restored - revoked);
        }
        sql.update("""
            UPDATE mall_returns SET status = ?, resolved_at = CURRENT_TIMESTAMP, refund_amount = ?,
                restored_points = ?, revoked_points = ?, balance_after = ? WHERE order_item_id = ?
            """, next, refund, restored, revoked, decision.approved() ? member.getPoints() : null, itemId);
        return read(itemId);
    }

    // Adjacent lines share a rounding boundary, so returning every line reconciles exactly.
    private static long share(long total, long before, long after, long subtotal) {
        return apportioned(total, after, subtotal) - apportioned(total, before, subtotal);
    }

    private static long apportioned(long total, long prefix, long subtotal) {
        return BigInteger.valueOf(total).multiply(BigInteger.valueOf(prefix))
            .divide(BigInteger.valueOf(subtotal)).longValueExact();
    }

    private ReturnRow read(long itemId) {
        return sql.query(RETURNS + " WHERE i.id = ?", RETURN, itemId).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "返品申請が見つかりません。"));
    }
}
