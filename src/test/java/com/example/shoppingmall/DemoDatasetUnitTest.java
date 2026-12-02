package com.example.shoppingmall;

import com.example.shoppingmall.auth.MemberService;
import com.example.shoppingmall.cart.CartService;
import com.example.shoppingmall.common.DemoDataset;
import com.example.shoppingmall.order.OrderEntity.ShippingStatus;
import com.example.shoppingmall.order.OrderService;
import com.example.shoppingmall.product.Product;
import com.example.shoppingmall.product.ProductService;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("デモ用サンプルデータ")
class DemoDatasetUnitTest {
    private final JdbcTemplate sql = mock(JdbcTemplate.class);
    private final MemberService members = mock(MemberService.class);
    private final ProductService products = mock(ProductService.class);
    private final CartService carts = mock(CartService.class);
    private final OrderService orders = mock(OrderService.class);
    private final DemoDataset dataset = new DemoDataset(sql, members, products, carts, orders);

    @Test
    @DisplayName("正常系｜投入済みのデータを重複作成しない")
    void skipAlreadySeededData() throws Exception {
        // 前提
        when(sql.queryForObject(contains("demo-dataset-000299"), eq(Long.class))).thenReturn(1L);

        // 操作
        dataset.run(new DefaultApplicationArguments());

        // 期待結果
        verifyNoInteractions(members, products, carts, orders);
    }

    @Test
    @DisplayName("正常系｜15カテゴリーの商品210点、会員100人、注文300件を生成する")
    void generateCatalogMembersAndVariedOrders() throws Exception {
        // 前提
        var productIds = new AtomicLong();
        var memberIds = new AtomicLong();
        var orderIds = new AtomicLong();
        when(sql.queryForObject(contains("demo-dataset-000299"), eq(Long.class))).thenReturn(0L);
        when(products.create(any(ProductService.Edit.class))).thenAnswer(invocation -> {
            ProductService.Edit item = invocation.getArgument(0);
            return new Product(productIds.incrementAndGet(), item.name(), item.category(), item.price(),
                item.description(), item.emoji(), item.imageUrl(), item.stock(), 1);
        });
        when(members.create(any(MemberService.Registration.class), eq("MEMBER"))).thenAnswer(invocation ->
            new MemberService.Member(memberIds.incrementAndGet(), "demo@example.test", "デモ会員", "MEMBER", 100));
        when(members.byId(anyLong())).thenAnswer(invocation ->
            new MemberService.Member(invocation.getArgument(0), "demo@example.test", "デモ会員", "MEMBER", 100));
        when(orders.checkout(anyLong(), any(OrderService.Checkout.class))).thenAnswer(invocation ->
            new OrderService.Order(orderIds.incrementAndGet(), "PAID", 1000, 0, 1000, 10, "デモ会員",
                "000-0000-0000", "配送先", "MOCK_CARD", "2026-12-01T12:00", List.of(), ShippingStatus.PREPARING, 0));

        // 操作
        dataset.run(new DefaultApplicationArguments());

        // 期待結果
        var items = ArgumentCaptor.forClass(ProductService.Edit.class);
        verify(products, times(210)).create(items.capture());
        assertThat(items.getAllValues().stream().map(ProductService.Edit::category).distinct()).hasSize(15);
        verify(members, times(100)).create(any(), eq("MEMBER"));
        var checkouts = ArgumentCaptor.forClass(OrderService.Checkout.class);
        verify(orders, times(300)).checkout(anyLong(), checkouts.capture());
        assertThat(checkouts.getAllValues().stream().map(OrderService.Checkout::requestKey)).doesNotHaveDuplicates();
        assertThat(checkouts.getAllValues().stream().map(OrderService.Checkout::paymentMethod)).contains("MOCK_CARD", "MOCK_PAY");
        verify(orders, atLeastOnce()).cancel(anyLong(), anyLong());
        verify(orders, atLeastOnce()).updateShipment(anyLong(), eq(ShippingStatus.DELIVERED));
    }
}
