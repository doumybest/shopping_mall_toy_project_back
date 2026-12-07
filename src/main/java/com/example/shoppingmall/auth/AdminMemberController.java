package com.example.shoppingmall.auth;

import com.example.shoppingmall.order.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/members")
public class AdminMemberController {
    public record MemberRow(long id, String name, String email, String role, String blacklistReason) {}
    public record BlacklistUpdate(@NotNull Boolean blocked, @Size(max = 300) String reason) {}

    private final NamedParameterJdbcTemplate sql;
    private final MemberService members;
    private final OrderService orders;

    public AdminMemberController(NamedParameterJdbcTemplate sql, MemberService members, OrderService orders) {
        this.sql = sql;
        this.members = members;
        this.orders = orders;
    }

    @GetMapping
    public List<MemberRow> list(@RequestParam(defaultValue = "") String search,
                                @RequestParam(defaultValue = "false") boolean blockedOnly,
                                @RequestParam(defaultValue = "0") int page) {
        if (page < 0 || search.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "検索条件をご確認ください。");
        }
        String query = search.strip().toLowerCase(Locale.ROOT);
        String filter = query.isEmpty() ? "" : " AND (INSTR(LOWER(email), :search) > 0 OR INSTR(LOWER(name), :search) > 0)";
        if (blockedOnly) filter += " AND blacklist_reason IS NOT NULL";
        return sql.query("""
            SELECT id, name, email, role, blacklist_reason FROM mall_members WHERE 1 = 1
            """ + filter + " ORDER BY id DESC OFFSET :offset ROWS FETCH NEXT 30 ROWS ONLY",
            Map.of("search", query, "offset", 30L * page), (rs, row) -> new MemberRow(
                rs.getLong("id"), rs.getString("name"), rs.getString("email"), rs.getString("role"),
                rs.getString("blacklist_reason")));
    }

    public record Purchase(long id, String status, String createdAt, long amountPaid, List<OrderService.Line> items) {}
    @GetMapping("/{id}/orders")
    public List<Purchase> purchaseHistory(@PathVariable long id, @RequestParam(defaultValue="0") int page) {
        members.byId(id);
        return orders.orderPage(id,page).stream().map(o -> new Purchase(o.id(),o.status(),o.createdAt(),o.amountPaid(),o.items())).toList();
    }

    @Transactional
    @PutMapping("/{id}/blacklist")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void blacklist(@PathVariable long id, @Valid @RequestBody BlacklistUpdate body) {
        MemberEntity member = members.lockEntity(id);
        if (!"MEMBER".equals(member.getRole())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "管理者の購入制限は変更できません。");
        }
        if (body.blocked() && (body.reason() == null || body.reason().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "購入制限の理由を入力してください。");
        }
        member.setBlacklistReason(body.blocked() ? body.reason().strip() : null);
    }
}
