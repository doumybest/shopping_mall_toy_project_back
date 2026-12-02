package com.example.shoppingmall;

import com.example.shoppingmall.auth.MemberService;
import com.example.shoppingmall.event.EventService;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("イベント・画像・クーポン")
class EventUnitTest {
    private final JdbcTemplate sql = mock(JdbcTemplate.class);
    private final MemberService members = mock(MemberService.class);
    private final EventService service = new EventService(sql, members);
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Test
    @DisplayName("正常系｜掲載期間とPNG画像が有効なバナーを登録する")
    void saveValidBanner() throws Exception {
        // 前提
        var input = new EventService.EventInput(" 冬の特集 ", " 特集説明 ", START, START.plusDays(1),
            100, true, "data:image/png;base64,iVBORw0KGgo=");

        // 操作
        service.save(null, input);

        // 期待結果
        var statement = mock(java.sql.PreparedStatement.class);
        var connection = mock(java.sql.Connection.class);
        when(connection.prepareStatement(contains("INSERT INTO mall_events"))).thenReturn(statement);
        var insert = org.mockito.ArgumentCaptor.forClass(PreparedStatementCreator.class);
        verify(sql).update(insert.capture());
        insert.getValue().createPreparedStatement(connection);
        verify(statement).setString(1, "冬の特集");
        verify(statement).setLong(5, 100);
        verify(statement).setClob(eq(7), any(java.io.Reader.class), anyLong());
    }

    @Test
    @DisplayName("境界値｜開始日時と終了日時が同じイベントを登録しない")
    void denyEqualDates() throws Exception {
        // 前提
        var input = new EventService.EventInput("冬の特集", "説明", START, START, 0, true);

        // 操作
        var error = catchThrowable(() -> service.save(null, input));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
        verifyNoInteractions(sql);
    }

    @Test
    @DisplayName("異常系｜画像形式とヘッダーが一致しないファイルを拒否する")
    void denyIncorrectImageHeader() throws Exception {
        // 前提
        var input = new EventService.EventInput("冬の特集", "説明", START, START.plusDays(1),
            0, true, "data:image/jpeg;base64,iVBORw0KGgo=");

        // 操作
        var error = catchThrowable(() -> service.save(null, input));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
        verifyNoInteractions(sql);
    }

    @Test
    @DisplayName("境界値｜公開イベントを論理削除し、再削除は404にする")
    void deleteEventOnce() throws Exception {
        // 前提
        when(sql.update(contains("UPDATE mall_events"), any(LocalDateTime.class), eq(8L))).thenReturn(1, 0);

        // 操作
        service.delete(8L);
        var error = catchThrowable(() -> service.delete(8L));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(404));
    }

    @Test
    @DisplayName("正常系｜有効なクーポンを会員に登録する")
    void claimAvailableCoupon() throws Exception {
        // 前提
        when(sql.queryForObject(contains("COUNT"), eq(Integer.class), eq(1L), eq(8L))).thenReturn(0);
        when(sql.update(contains("INSERT INTO mall_event_coupons"), eq(1L), eq(8L),
            any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(1);

        // 操作
        service.claim(1L, 8L);

        // 期待結果
        var sequence = inOrder(members, sql);
        sequence.verify(members).lockEntity(1L);
        sequence.verify(sql).queryForObject(contains("COUNT"), eq(Integer.class), eq(1L), eq(8L));
        sequence.verify(sql).update(contains("INSERT INTO mall_event_coupons"), eq(1L), eq(8L),
            any(LocalDateTime.class), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("異常系｜受取済みクーポンを重複発行しない")
    void denyDuplicateCoupon() throws Exception {
        // 前提
        when(sql.queryForObject(contains("COUNT"), eq(Integer.class), eq(1L), eq(8L))).thenReturn(1);

        // 操作
        var error = catchThrowable(() -> service.claim(1L, 8L));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        verify(sql, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("異常系｜利用可能なクーポンがなければ値引きしない")
    void denyUnavailableCoupon() throws Exception {
        // 前提
        when(sql.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<EventService.Coupon>>any(),
            eq(1L), any(LocalDateTime.class), eq(8L))).thenReturn(List.of());

        // 操作
        var error = catchThrowable(() -> service.discount(1L, 8L));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
    }
}
