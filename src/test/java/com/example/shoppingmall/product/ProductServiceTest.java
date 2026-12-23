package com.example.shoppingmall.product;

import java.util.Optional;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("商品管理・検索用データ")
class ProductServiceTest {
    private final ProductRepository repository = mock(ProductRepository.class);
    private final ProductService service = new ProductService(repository);
    private static final ProductService.Edit INPUT =
        new ProductService.Edit(" カメラ ABC ", " デジタル ", 3000, " 軽量モデル ", "x", "", 8);

    @Test
    @DisplayName("異常系｜販売中の指定商品が存在しなければ404を返す")
    void missingProductReturns404() throws Exception {
        // 前提
        when(repository.findByIdAndActive(999L, 1)).thenReturn(Optional.empty());

        // 操作
        var error = catchThrowable(() -> service.findById(999L));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(404));
    }

    @Test
    @DisplayName("正常系｜販売中の商品を作成し、入力の余白を除く")
    void createActiveProduct() throws Exception {
        // 前提
        when(repository.saveAndFlush(any(ProductEntity.class))).thenAnswer(invocation -> {
            ProductEntity product = invocation.getArgument(0);
            ReflectionTestUtils.setField(product, "id", 1L);
            return product;
        });

        // 操作
        var result = service.create(INPUT);

        // 期待結果
        assertThat(result.name()).isEqualTo("カメラ ABC");
        assertThat(result.category()).isEqualTo("デジタル");
        assertThat(result.price()).isEqualTo(3000);
        assertThat(result.active()).isEqualTo(1);
        verify(repository).saveAndFlush(argThat(row ->
            "カメラ abc 軽量モデル".equals(ReflectionTestUtils.getField(row, "searchText"))));
    }

    @Test
    @DisplayName("正常系｜既存商品を変更し、販売終了は論理削除する")
    void updateAndWithdrawProduct() throws Exception {
        // 前提
        var product = new ProductEntity();
        ReflectionTestUtils.setField(product, "id", 1L);
        product.setActive(1);
        when(repository.findLockedById(1L)).thenReturn(Optional.of(product));

        // 操作
        product.setStock(8);
        assertThatThrownBy(() -> service.update(1L, INPUT)).isInstanceOf(ResponseStatusException.class);
        var result = service.update(1L, new ProductService.Edit("変更", "分類", 3000, "説明", "x", "", null));
        service.delete(1L);

        // 期待結果
        assertThat(result.stock()).isEqualTo(8);
        assertThat(product.getActive()).isZero();
        verify(repository, never()).delete(any());
    }

    @Test
    @DisplayName("正常系｜全角英字と半角カタカナを検索用に正規化する")
    void normalizeSearchWidth() throws Exception {
        // 前提
        String input = "ＡＢＣ ｶﾒﾗ";

        // 操作
        String normalized = ProductService.normalizeSearch(input);

        // 期待結果
        assertThat(normalized).isEqualTo("abc カメラ");
    }
}
