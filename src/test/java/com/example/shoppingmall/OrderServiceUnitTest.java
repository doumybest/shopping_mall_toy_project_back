package com.example.shoppingmall;

import com.example.shoppingmall.auth.*;
import com.example.shoppingmall.cart.CartService;
import com.example.shoppingmall.event.EventService;
import com.example.shoppingmall.order.*;
import com.example.shoppingmall.order.OrderEntity.ShippingStatus;
import com.example.shoppingmall.product.*;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("注文・模擬決済・配送・ポイント")
class OrderServiceUnitTest {
    private final OrderRepository orders = mock(OrderRepository.class);
    private final OrderItemRepository lines = mock(OrderItemRepository.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final PointLedgerRepository ledger = mock(PointLedgerRepository.class);
    private final MemberService members = mock(MemberService.class);
    private final ProductService products = mock(ProductService.class);
    private final CartService carts = mock(CartService.class);
    private final EventService events = mock(EventService.class);
    private final OrderService service = new OrderService(orders, lines, payments, ledger, members, products, carts, events, mock(JdbcTemplate.class));
    private static final long MEMBER = 1L, PRODUCT = 2L, ORDER = 3L, COUPON = 4L;
    private static final String KEY = "order-request-key-123";

    private OrderService.Checkout checkout(long points, Long coupon) {
        return new OrderService.Checkout(KEY, points, " 山田 ", "０９０－１２３４－５６７８", " 東京都の配送先 ", "MOCK_CARD", coupon);
    }

    private MemberEntity member(long points) {
        var member = new MemberEntity();
        member.setPoints(points);
        when(members.lockEntity(MEMBER)).thenReturn(member);
        return member;
    }

    private ProductEntity product(int stock) {
        var product = new ProductEntity();
        ReflectionTestUtils.setField(product, "id", PRODUCT);
        product.setActive(1);
        product.setName("カメラ");
        product.setPrice(1000);
        product.setStock(stock);
        doAnswer(call -> {
            ProductEntity target = call.getArgument(0);
            target.setStock(call.getArgument(1));
            return null;
        }).when(products).changeStock(any(),anyInt(),anyString(),any());
        when(products.lockEntity(PRODUCT)).thenReturn(product);
        return product;
    }

    private void setCart(ProductEntity product, int quantity) {
        when(carts.list(MEMBER)).thenReturn(List.of(new CartService.Item(ProductService.view(product), quantity)));
    }

    private void setIdentity(OrderEntity order) {
        ReflectionTestUtils.setField(order, "id", ORDER);
        ReflectionTestUtils.setField(order, "createdAt", LocalDateTime.of(2026, 12, 1, 12, 0));
    }

    private OrderEntity existing(ShippingStatus shipping) {
        var order = new OrderEntity();
        setIdentity(order);
        order.setStatus("PAID");
        order.setShippingStatus(shipping);
        order.setRequestKey(KEY);
        order.setRecipient("山田");
        order.setPhone("090-1234-5678");
        order.setAddress("東京都の配送先");
        order.setPaymentMethod("MOCK_CARD");
        when(orders.findByIdAndMember_Id(ORDER, MEMBER)).thenReturn(Optional.of(order));
        return order;
    }

    @Test
    @DisplayName("正常系｜クーポン、ポイント、決済額、在庫を注文に反映する")
    void settleCouponAndPointsCheckout() throws Exception {
        // 前提
        var member = member(250);
        var product = product(4);
        setCart(product, 2);
        when(events.discount(MEMBER, COUPON)).thenReturn(300L);
        when(orders.saveAndFlush(any(OrderEntity.class))).thenAnswer(invocation -> {
            OrderEntity order = invocation.getArgument(0);
            setIdentity(order);
            return order;
        });

        // 操作
        var result = service.checkout(MEMBER, checkout(200, COUPON));

        // 期待結果
        assertThat(result.subtotal()).isEqualTo(2000);
        assertThat(result.couponDiscount()).isEqualTo(300);
        assertThat(result.amountPaid()).isEqualTo(1500);
        assertThat(result.pointsEarned()).isEqualTo(15);
        assertThat(result.phone()).isEqualTo("090-1234-5678");
        assertThat(result.items()).containsExactly(new OrderService.Line(PRODUCT, "カメラ", 1000, 2));
        assertThat(product.getStock()).isEqualTo(2);
        assertThat(member.getPoints()).isEqualTo(65);
        verify(payments).saveAndFlush(argThat(row -> row.getAmount() == 1500 && row.getKind().equals("PAYMENT")));
        verify(ledger).save(argThat(row -> row.getAmount() == -200 && row.getBalanceAfter() == 50));
        verify(ledger).save(argThat(row -> row.getAmount() == 15 && row.getBalanceAfter() == 65));
        verify(carts).clear(MEMBER);
    }

    @Test
    @DisplayName("異常系｜空のカートを注文できない")
    void denyEmptyCart() throws Exception {
        // 前提
        member(0);
        when(carts.list(MEMBER)).thenReturn(List.of());

        // 操作
        var error = catchThrowable(() -> service.checkout(MEMBER, checkout(0, null)));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
        verifyNoInteractions(payments, lines, ledger);
    }

    @Test
    @DisplayName("境界値｜残高を1点超えたポイントでは注文を作らない")
    void denyInsufficientPoints() throws Exception {
        // 前提
        var member = member(199);
        var product = product(4);
        setCart(product, 1);

        // 操作
        var error = catchThrowable(() -> service.checkout(MEMBER, checkout(200, null)));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
        assertThat(member.getPoints()).isEqualTo(199);
        assertThat(product.getStock()).isEqualTo(4);
        verify(orders, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("正常系｜同じ注文キーと内容の再送では既存注文を返す")
    void reuseIdenticalCheckout() throws Exception {
        // 前提
        var order = existing(ShippingStatus.PREPARING);
        when(orders.findByMember_IdAndRequestKey(MEMBER, KEY)).thenReturn(Optional.of(order));

        // 操作
        var result = service.checkout(MEMBER, checkout(0, null));

        // 期待結果
        assertThat(result.id()).isEqualTo(ORDER);
        verifyNoInteractions(carts, payments, ledger, products);
    }

    @Test
    @DisplayName("異常系｜同じ注文キーの金額条件を変更できない")
    void denyChangedCheckout() throws Exception {
        // 前提
        var order = existing(ShippingStatus.PREPARING);
        when(orders.findByMember_IdAndRequestKey(MEMBER, KEY)).thenReturn(Optional.of(order));

        // 操作
        var error = catchThrowable(() -> service.checkout(MEMBER, checkout(100, null)));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        verifyNoInteractions(carts, payments, ledger, products);
    }

    @Test
    @DisplayName("正常系｜発送前の取り消しで返金、在庫、ポイントを一度だけ戻す")
    void cancelAndRestoreExactlyOnce() throws Exception {
        // 前提
        var member = member(50);
        var product = product(2);
        var order = existing(ShippingStatus.PREPARING);
        order.setPointsUsed(200);
        order.setPointsEarned(8);
        order.setAmountPaid(800);
        when(lines.findLines(List.of(ORDER))).thenReturn(List.of(new OrderLineView(ORDER, PRODUCT, "カメラ", 1000, 1)));

        // 操作
        var cancelled = service.cancel(MEMBER, ORDER);
        var retry = service.cancel(MEMBER, ORDER);

        // 期待結果
        assertThat(cancelled.status()).isEqualTo("CANCELLED");
        assertThat(retry).isEqualTo(cancelled);
        assertThat(product.getStock()).isEqualTo(3);
        assertThat(member.getPoints()).isEqualTo(242);
        verify(payments, times(1)).saveAndFlush(argThat(row -> row.getKind().equals("REFUND") && row.getAmount() == 800));
        verify(ledger, times(2)).save(any());
    }

    @Test
    @DisplayName("異常系｜発送済み注文を取り消しても状態は変わらない")
    void denyCancellationAfterShipment() throws Exception {
        // 前提
        var order = existing(ShippingStatus.SHIPPED);

        // 操作
        var error = catchThrowable(() -> service.cancel(MEMBER, ORDER));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        assertThat(order.getStatus()).isEqualTo("PAID");
        verifyNoInteractions(payments, ledger, products);
    }

    @Test
    @DisplayName("正常系・異常系｜配送は次の状態へのみ進められる")
    void advanceShipmentOneStep() throws Exception {
        // 前提
        var order = existing(ShippingStatus.PREPARING);
        when(orders.findMemberId(ORDER)).thenReturn(Optional.of(MEMBER));

        // 操作
        var error = catchThrowable(() -> service.updateShipment(ORDER, ShippingStatus.DELIVERED));
        var shipped = service.updateShipment(ORDER, ShippingStatus.SHIPPED);
        var delivered = service.updateShipment(ORDER, ShippingStatus.DELIVERED);

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        assertThat(shipped.shippingStatus()).isEqualTo(ShippingStatus.SHIPPED);
        assertThat(delivered.shippingStatus()).isEqualTo(ShippingStatus.DELIVERED);
        assertThat(order.getShippingStatus()).isEqualTo(ShippingStatus.DELIVERED);
    }
}
