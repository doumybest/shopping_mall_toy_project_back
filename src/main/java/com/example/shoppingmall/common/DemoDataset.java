package com.example.shoppingmall.common;

import com.example.shoppingmall.auth.MemberService;
import com.example.shoppingmall.cart.CartService;
import com.example.shoppingmall.order.OrderEntity.ShippingStatus;
import com.example.shoppingmall.order.OrderService;
import com.example.shoppingmall.product.ProductService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("demo")
@ConditionalOnProperty(name = "mall.demo.seed", havingValue = "true")
@Order(100)
public class DemoDataset implements ApplicationRunner {
    private record Category(String name, String emoji, String... items) {}
    private static final List<Category> CATEGORIES = List.of(
        new Category("暮らし・雑貨", "☕", "マグ", "収納ボックス", "ブランケット"),
        new Category("ファッション", "👜", "トートバッグ", "カーディガン", "スニーカー"),
        new Category("デジタル", "🎧", "イヤホン", "充電スタンド", "キーボード"),
        new Category("キッチン", "🍳", "フライパン", "まな板", "計量カップ"),
        new Category("食品", "🍪", "クッキー", "グラノーラ", "ドリップコーヒー"),
        new Category("美容", "🧴", "ハンドクリーム", "洗顔フォーム", "リップバーム"),
        new Category("スポーツ", "⚽", "ヨガマット", "トレーニングバンド", "スポーツタオル"),
        new Category("アウトドア", "⛺", "ランタン", "折りたたみチェア", "クッカー"),
        new Category("文具", "✏️", "ノート", "ペンケース", "ボールペン"),
        new Category("書籍", "📚", "レシピ本", "エッセイ集", "写真集"),
        new Category("ペット", "🐾", "フードボウル", "おもちゃ", "リード"),
        new Category("ベビー", "🧸", "ガーゼタオル", "スタイ", "布絵本"),
        new Category("ガーデン", "🌱", "植木鉢", "ジョウロ", "園芸手袋"),
        new Category("インテリア", "💡", "テーブルライト", "クッション", "壁掛け時計"),
        new Category("旅行用品", "🧳", "収納ポーチ", "ネックピロー", "ラゲッジタグ")
    );
    private static final List<String> SERIES = List.of("デイリー", "シンプル", "コンパクト", "クラシック", "プレミアム");
    private static final String PASSWORD = "DemoShop2026!";
    private final JdbcTemplate sql;
    private final MemberService members;
    private final ProductService products;
    private final CartService carts;
    private final OrderService orders;

    public DemoDataset(JdbcTemplate sql, MemberService members, ProductService products, CartService carts, OrderService orders) {
        this.sql = sql;
        this.members = members;
        this.products = products;
        this.carts = carts;
        this.orders = orders;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // All rows are committed together. The last request key marks a successful run.
        if (sql.queryForObject("SELECT COUNT(*) FROM mall_orders WHERE request_key = 'demo-dataset-000299'", Long.class) > 0)
            return;

        Random random = new Random(20261202);
        List<List<Long>> categories = new ArrayList<>();
        for (var category : CATEGORIES) {
            List<Long> ids = new ArrayList<>();
            for (int index = 0; index < 14; index++) {
                String item = category.items()[index % category.items().length];
                String name = SERIES.get(index / category.items().length) + item;
                long price = 500 + random.nextInt(116) * 100L;
                ids.add(products.create(new ProductService.Edit(name, category.name(), price,
                    category.name() + "の定番。毎日の暮らしに使いやすい" + item + "です。",
                    category.emoji(), "", index >= 12 ? 0 : 150 + random.nextInt(100))).id());
            }
            categories.add(ids);
        }
        List<Long> memberIds = new ArrayList<>();
        for (int index = 1; index <= 100; index++) {
            String suffix = String.format(Locale.ROOT, "%03d", index);
            memberIds.add(members.create(new MemberService.Registration(
                "demo-shop-" + suffix + "@example.test", PASSWORD, "デモ会員 " + suffix), "MEMBER").id());
        }

        LocalDateTime today = LocalDateTime.now().toLocalDate().atStartOfDay();
        for (int index = 0; index < 300; index++) {
            long memberId = memberIds.get(index % memberIds.size());
            int category = random.nextInt(categories.size());
            var ids = categories.get(category);
            Set<Long> basket = new LinkedHashSet<>();
            basket.add(ids.get(random.nextInt(3)));
            if (index % 5 != 0) basket.add(ids.get(3 + random.nextInt(3)));
            if (index % 3 == 0) basket.add(ids.get(6 + random.nextInt(6)));
            for (long productId : basket)
                carts.put(memberId, new CartService.Change(productId, 1 + random.nextInt(3)));

            long points = index >= 100 && index % 4 == 0
                ? Math.min(100, Math.max(0, members.byId(memberId).points())) : 0;
            var order = orders.checkout(memberId, new OrderService.Checkout(
                String.format(Locale.ROOT, "demo-dataset-%06d", index), points, "デモ会員",
                "000-0000-0000", "東京都サンプル区 1-2-3", index % 2 == 0 ? "MOCK_CARD" : "MOCK_PAY"));
            if (index % 11 == 0) orders.cancel(memberId, order.id());
            else if (index % 5 != 0) {
                orders.updateShipment(order.id(), ShippingStatus.SHIPPED);
                if (index % 5 != 1) orders.updateShipment(order.id(), ShippingStatus.DELIVERED);
            }

            int daysAgo = (299 - index) / 6;
            var time = Timestamp.valueOf(today.minusDays(daysAgo).plusMinutes(daysAgo == 0 ? 0 : random.nextInt(1440)));
            sql.update("UPDATE mall_orders SET created_at = ?, cancelled_at = CASE WHEN status = 'CANCELLED' THEN ? ELSE NULL END WHERE id = ?",
                time, time, order.id());
            sql.update("UPDATE mall_payments SET created_at = ? WHERE order_id = ?", time, order.id());
            sql.update("UPDATE mall_point_ledger SET created_at = ? WHERE order_id = ?", time, order.id());
        }
    }
}
