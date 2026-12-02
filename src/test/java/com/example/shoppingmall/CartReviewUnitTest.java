package com.example.shoppingmall;

import com.example.shoppingmall.auth.*;
import com.example.shoppingmall.cart.*;
import com.example.shoppingmall.common.MemberProductKey;
import com.example.shoppingmall.order.OrderItemRepository;
import com.example.shoppingmall.product.*;
import com.example.shoppingmall.review.*;
import java.util.Optional;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("カート・お気に入り・レビュー")
class CartReviewUnitTest {
    private final CartRepository carts = mock(CartRepository.class);
    private final WishlistRepository wishlist = mock(WishlistRepository.class);
    private final MemberService members = mock(MemberService.class);
    private final ProductService products = mock(ProductService.class);
    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final ReviewRepository reviews = mock(ReviewRepository.class);
    private final OrderItemRepository orderItems = mock(OrderItemRepository.class);
    private final CartService cart = new CartService(carts, wishlist, members, products);
    private final ReviewService review = new ReviewService(reviews, orderItems, productRepository, members, products);
    private final MemberProductKey key = new MemberProductKey(1L, 2L);

    private ProductEntity availableProduct(int stock) {
        var product = new ProductEntity();
        product.setStock(stock);
        product.setActive(1);
        when(products.lockEntity(2L)).thenReturn(product);
        return product;
    }

    @Test
    @DisplayName("境界値｜在庫数と同じ数量をカートに保存できる")
    void addCartAtInventoryLimit() throws Exception {
        // 前提
        availableProduct(3);

        // 操作
        cart.put(1L, new CartService.Change(2L, 3));

        // 期待結果
        verify(carts).save(argThat(item -> item.getQuantity() == 3));
    }

    @Test
    @DisplayName("境界値｜在庫を1点超えた数量を保存しない")
    void denyQuantityAboveInventory() throws Exception {
        // 前提
        availableProduct(3);

        // 操作
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () -> cart.put(1L, new CartService.Change(2L, 4));

        // 期待結果
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(409));
        verifyNoInteractions(carts);
    }

    @Test
    @DisplayName("正常系｜同じ商品は既存明細の数量を更新する")
    void updateExistingCartQuantity() throws Exception {
        // 前提
        availableProduct(9);
        var existing = new CartEntity();
        existing.setQuantity(1);
        when(carts.findById(key)).thenReturn(Optional.of(existing));

        // 操作
        cart.put(1L, new CartService.Change(2L, 4));

        // 期待結果
        assertThat(existing.getQuantity()).isEqualTo(4);
        verify(carts).save(same(existing));
    }

    @Test
    @DisplayName("正常系｜会員と商品が一致するカート明細を削除する")
    void removeOnlyMemberCartEntry() throws Exception {
        // 前提
        var existing = new CartEntity();
        when(carts.findById(key)).thenReturn(Optional.of(existing));

        // 操作
        cart.remove(1L, 2L);

        // 期待結果
        verify(carts).delete(existing);
    }

    @Test
    @DisplayName("正常系｜お気に入りの重複登録を行わない")
    void skipDuplicateFavorite() throws Exception {
        // 前提
        availableProduct(1);
        when(wishlist.existsById(key)).thenReturn(true);

        // 操作
        cart.wish(1L, 2L);

        // 期待結果
        verify(wishlist, never()).save(any());
    }

    @Test
    @DisplayName("正常系｜会員自身のお気に入りを追加・解除する")
    void addAndRemoveFavorite() throws Exception {
        // 前提
        availableProduct(1);
        var stored = new WishlistEntity();
        when(wishlist.findById(key)).thenReturn(Optional.of(stored));

        // 操作
        cart.wish(1L, 2L);
        cart.unwish(1L, 2L);

        // 期待結果
        verify(wishlist).save(any(WishlistEntity.class));
        verify(wishlist).delete(stored);
    }

    @Test
    @DisplayName("異常系｜購入履歴がない商品にはレビューを保存しない")
    void denyReviewWithoutPurchase() throws Exception {
        // 前提
        var input = new ReviewService.Write(5, "使いやすい");

        // 操作
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () -> review.write(1L, 2L, input);

        // 期待結果
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(403));
        verifyNoInteractions(reviews);
    }

    @Test
    @DisplayName("正常系｜購入済み商品の評価と本文を保存する")
    void saveVerifiedPurchaseReview() throws Exception {
        // 前提
        when(orderItems.existsByOrder_Member_IdAndProduct_IdAndOrder_Status(1L, 2L, "PAID")).thenReturn(true);

        // 操作
        review.write(1L, 2L, new ReviewService.Write(5, " 使いやすい "));

        // 期待結果
        verify(reviews).saveAndFlush(argThat(row -> row.getRating() == 5 && row.getContent().equals("使いやすい")));
    }

    @Test
    @DisplayName("異常系｜他会員のレビューを削除できない")
    void denyForeignReviewRemoval() throws Exception {
        // 前提
        when(reviews.findByIdAndMember_Id(8L, 1L)).thenReturn(Optional.empty());

        // 操作
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action = () -> review.delete(1L, 8L);

        // 期待結果
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(404));
        verify(reviews, never()).delete(any());
    }
}
