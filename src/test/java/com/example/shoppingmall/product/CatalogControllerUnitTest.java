package com.example.shoppingmall.product;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("商品検索・ページング・同時購入の推薦")
class CatalogControllerUnitTest {
    private final NamedParameterJdbcTemplate sql = mock(NamedParameterJdbcTemplate.class);
    private final CatalogController controller = new CatalogController(sql);

    @Test
    @DisplayName("正常系｜検索条件とページ位置を渡し、全件数と表示行を返す")
    void searchReturnsTotalAndPage() throws Exception {
        // 前提
        var product = new Product(1, "カメラ", "デジタル", 3000, "軽量", "x", null, 2, 1);
        when(sql.queryForObject(contains("COUNT"), anyMap(), eq(Long.class))).thenReturn(25L);
        when(sql.query(contains("FETCH NEXT 24"), anyMap(), org.mockito.ArgumentMatchers.<RowMapper<Product>>any()))
            .thenReturn(List.of(product));

        // 操作
        var result = controller.catalog("ｶﾒﾗ", "デジタル", 3000L, 4000L, true, "low", 1);

        // 期待結果
        assertThat(result.total()).isEqualTo(25);
        assertThat(result.products()).containsExactly(product);
        verify(sql).query(contains("ORDER BY price ASC, id DESC"), argThat((Map<String, ?> params) ->
            params.get("search").equals("カメラ") && params.get("offset").equals(24L) &&
            params.get("min").equals(3000L) && params.get("max").equals(4000L)),
            org.mockito.ArgumentMatchers.<RowMapper<Product>>any());
    }

    @Test
    @DisplayName("異常系｜価格の下限が上限を超えた場合はDBを参照しない")
    void denyInvertedPriceRange() throws Exception {
        // 前提
        long lower = 4000L;

        // 操作
        var error = catchThrowable(() -> controller.catalog("", "", lower, 3000L, false, "latest", 0));

        // 期待結果
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode().value()).isEqualTo(400));
        verifyNoInteractions(sql);
    }

    @Test
    @DisplayName("正常系｜公開中の商品カテゴリーを取得する")
    void listActiveCategories() throws Exception {
        // 前提
        when(sql.queryForList(contains("active = 1"), eq(Map.of()), eq(String.class))).thenReturn(List.of("デジタル"));

        // 操作
        var result = controller.categories();

        // 期待結果
        assertThat(result).containsExactly("デジタル");
    }

    @Test
    @DisplayName("正常系｜対象商品IDで同時購入の推薦を取得する")
    void returnRankedRecommendation() throws Exception {
        // 前提
        var candidate = new Product(2, "ケース", "デジタル", 1000, "保護用", "x", null, 2, 1);
        when(sql.query(contains("FETCH FIRST 5"), eq(Map.of("id", 1L)),
            org.mockito.ArgumentMatchers.<RowMapper<Product>>any())).thenReturn(List.of(candidate));

        // 操作
        var result = controller.related(1L);

        // 期待結果
        assertThat(result).containsExactly(candidate);
    }
}
