package com.example.shoppingmall.order;

import com.example.shoppingmall.auth.MemberService;
import com.example.shoppingmall.product.ProductService;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("管理者売上と返品受付")
class SalesReturnControllerUnitTest {
    private final NamedParameterJdbcTemplate salesSql = mock(NamedParameterJdbcTemplate.class);
    private final SalesController sales = new SalesController(salesSql);
    private final JdbcTemplate returnSql = mock(JdbcTemplate.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final MemberService members = mock(MemberService.class);
    private final ProductService products = mock(ProductService.class);
    private final ReturnController returns = new ReturnController(returnSql, members, products, orders);

    @Test
    @DisplayName("正常系｜注文がない集計日を0件・0円で表示する")
    void fillEmptySalesDays() throws Exception {
        // 前提
        LocalDate today = LocalDate.now();
        var current = new SalesController.Day(today, 2, 8000, 2000);
        var top = new SalesController.TopProduct(1L, "カメラ", 2);
        when(salesSql.query(contains("SUM(order_count)"), anyMap(),
            org.mockito.ArgumentMatchers.<RowMapper<SalesController.Day>>any())).thenReturn(List.of(current));
        when(salesSql.query(contains("FETCH FIRST 5"), anyMap(),
            org.mockito.ArgumentMatchers.<RowMapper<SalesController.TopProduct>>any())).thenReturn(List.of(top));

        // 操作
        var result = sales.sales(2);

        // 期待結果
        assertThat(result.days()).containsExactly(current, new SalesController.Day(today.minusDays(1), 0, 0, 0));
        assertThat(result.topProducts()).containsExactly(top);
    }

    @Test
    @DisplayName("境界値｜90日を超える売上集計を拒否する")
    void denyReportBeyondLimit() throws Exception {
        // 前提
        int days = 91;

        // 操作
        var error = catchThrowable(() -> sales.sales(days));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
        verifyNoInteractions(salesSql);
    }

    @Test
    @DisplayName("異常系｜配送中の注文明細は返品を申請できない")
    void denyUndeliveredReturn() throws Exception {
        // 前提
        var auth = mock(Authentication.class);
        when(members.current(auth)).thenReturn(new MemberService.Member(1L, "buyer@example.test", "山田", "MEMBER", 0));
        var order = new OrderEntity();
        order.setStatus("PAID");
        order.setShippingStatus(OrderEntity.ShippingStatus.SHIPPED);
        when(orders.findByIdAndMember_Id(3L, 1L)).thenReturn(Optional.of(order));

        // 操作
        var error = catchThrowable(() -> returns.request(auth, 3L, new ReturnController.ReturnRequest(2L, "サイズが合わない")));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        verifyNoInteractions(returnSql, products);
    }

    @Test
    @DisplayName("正常系｜承認の再送は既存結果を返し、再精算しない")
    void replayApprovedDecision() throws Exception {
        // 前提
        var prior = new ReturnController.ReturnRow(4L, 3L, 2L, "カメラ", 1, "APPROVED", "返品理由", 1000);
        when(returnSql.query(contains("WHERE i.id = ?"),
            org.mockito.ArgumentMatchers.<RowMapper<ReturnController.ReturnRow>>any(), eq(4L))).thenReturn(List.of(prior));
        when(orders.findMemberId(3L)).thenReturn(Optional.of(1L));

        // 操作
        var result = returns.decide(4L, new ReturnController.Decision(true));

        // 期待結果
        assertThat(result).isEqualTo(prior);
        verify(members).lockEntity(1L);
        verifyNoInteractions(products);
        verify(returnSql, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("異常系｜承認済みの申請を却下に変更できない")
    void denyChangingApprovedDecision() throws Exception {
        // 前提
        var prior = new ReturnController.ReturnRow(4L, 3L, 2L, "カメラ", 1, "APPROVED", "返品理由", 1000);
        when(returnSql.query(contains("WHERE i.id = ?"),
            org.mockito.ArgumentMatchers.<RowMapper<ReturnController.ReturnRow>>any(), eq(4L))).thenReturn(List.of(prior));
        when(orders.findMemberId(3L)).thenReturn(Optional.of(1L));

        // 操作
        var error = catchThrowable(() -> returns.decide(4L, new ReturnController.Decision(false)));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        verifyNoInteractions(products);
    }
}
