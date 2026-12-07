package com.example.shoppingmall.support;

import com.example.shoppingmall.auth.MemberService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.support.SqlCharacterValue;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class SupportController {
    enum Kind { INQUIRY, CHAT }
    public record Create(@NotNull Kind kind, @NotBlank @Size(max = 120) String subject,
                         @NotBlank @Size(max = 2000) String message) {}
    public record Reply(@NotBlank @Size(max = 2000) String message) {}
    public record Faq(String question, String answer) {}
    public record ThreadSummary(long id, Kind kind, String subject, String memberName, boolean awaitingReply) {}
    public record Message(long id, boolean fromAdmin, String message, LocalDateTime createdAt) {}

    private static final RowMapper<Message> MESSAGE_ROW = (rs, row) -> new Message(
        rs.getLong("id"), rs.getBoolean("from_admin"), rs.getString("body"),
        rs.getTimestamp("created_at").toLocalDateTime());
    private final NamedParameterJdbcTemplate sql;
    private final MemberService members;

    public SupportController(NamedParameterJdbcTemplate sql, MemberService members) {
        this.sql = sql;
        this.members = members;
    }

    @GetMapping("/api/support/faq")
    public List<Faq> faq() {
        return List.of(
            new Faq("注文の配送状況はどこで確認できますか？", "ログイン後、「注文履歴」から配送状況を確認できます。"),
            new Faq("注文をキャンセルできますか？", "発送前の注文は「注文履歴」からキャンセルできます。"),
            new Faq("返品の手続きはどうすればよいですか？", "配達済みの注文は「注文履歴」から対象商品を選んで返品を申請できます。"),
            new Faq("支払いは実際に請求されますか？", "このストアはテスト決済を使用しているため、実際の請求は発生しません。")
        );
    }

    @GetMapping("/api/support/threads")
    public List<ThreadSummary> mine(Authentication auth, @RequestParam(defaultValue = "0") int page) {
        return threads(members.current(auth).id(), page);
    }

    @GetMapping("/api/admin/support/threads")
    public List<ThreadSummary> inbox(@RequestParam(defaultValue = "0") int page) {
        return threads(0, page);
    }

    private List<ThreadSummary> threads(long memberId, int page) {
        if (page < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ページ番号をご確認ください。");
        String filter = memberId == 0 ? "" : " WHERE t.member_id = :memberId";
        return sql.query("""
            SELECT t.id, t.kind, t.subject, m.name, latest.from_admin
            FROM mall_support_threads t JOIN mall_members m ON m.id = t.member_id
            JOIN mall_support_messages latest ON latest.id =
                (SELECT MAX(msg.id) FROM mall_support_messages msg WHERE msg.thread_id = t.id)
            """ + filter + " ORDER BY latest.id DESC OFFSET :offset ROWS FETCH NEXT 30 ROWS ONLY",
            Map.of("memberId", memberId, "offset", 30L * page), (rs, row) -> new ThreadSummary(
                rs.getLong("id"), Kind.valueOf(rs.getString("kind")), rs.getString("subject"), rs.getString("name"), !rs.getBoolean("from_admin")));
    }

    @Transactional
    @PostMapping("/api/support/threads")
    @ResponseStatus(HttpStatus.CREATED)
    public ThreadSummary create(Authentication auth, @Valid @RequestBody Create body) {
        var member = members.current(auth);
        String subject = body.subject().strip();
        var key = new GeneratedKeyHolder();
        sql.update("INSERT INTO mall_support_threads (member_id, kind, subject) VALUES (:memberId, :kind, :subject)",
            new MapSqlParameterSource(
                Map.of("memberId", member.id(), "kind", body.kind().name(), "subject", subject)),
            key, new String[]{"ID"});
        long id = Objects.requireNonNull(key.getKey()).longValue();
        insertMessage(id, false, body.message());
        return new ThreadSummary(id, body.kind(), subject, member.name(), true);
    }

    @GetMapping("/api/support/threads/{id}/messages")
    public List<Message> read(Authentication auth, @PathVariable long id, @RequestParam(defaultValue = "0") long after) {
        return messages(id, members.current(auth).id(), after);
    }

    @GetMapping("/api/admin/support/threads/{id}/messages")
    public List<Message> adminRead(@PathVariable long id, @RequestParam(defaultValue = "0") long after) {
        return messages(id, 0, after);
    }

    private List<Message> messages(long id, long memberId, long after) {
        if (after < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "メッセージ番号をご確認ください。");
        requireThread(id, memberId, false);
        return sql.query("""
            SELECT id, from_admin, body, created_at FROM mall_support_messages
            WHERE thread_id = :id AND id > :after ORDER BY id FETCH FIRST 100 ROWS ONLY
            """, Map.of("id", id, "after", after), MESSAGE_ROW);
    }

    @Transactional
    @PostMapping("/api/support/threads/{id}/messages")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reply(Authentication auth, @PathVariable long id, @Valid @RequestBody Reply body) {
        requireThread(id, members.current(auth).id(), true);
        insertMessage(id, false, body.message());
    }

    @Transactional
    @PostMapping("/api/admin/support/threads/{id}/messages")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void adminReply(@PathVariable long id, @Valid @RequestBody Reply body) {
        requireThread(id, 0, true);
        insertMessage(id, true, body.message());
    }

    private void requireThread(long id, long memberId, boolean lock) {
        String owner = memberId == 0 ? "" : " AND member_id = :memberId";
        if (sql.queryForList("SELECT id FROM mall_support_threads WHERE id = :id" + owner + (lock ? " FOR UPDATE" : ""),
                Map.of("id", id, "memberId", memberId), Long.class).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "お問い合わせが見つかりません。");
        }
    }

    private void insertMessage(long id, boolean fromAdmin, String message) {
        sql.update("""
            INSERT INTO mall_support_messages (thread_id, from_admin, body)
            VALUES (:id, :fromAdmin, :body)
            """, new MapSqlParameterSource(Map.of("id", id, "fromAdmin", fromAdmin ? 1 : 0))
                .addValue("body", new SqlCharacterValue(message.strip()), Types.CLOB));
    }
}
