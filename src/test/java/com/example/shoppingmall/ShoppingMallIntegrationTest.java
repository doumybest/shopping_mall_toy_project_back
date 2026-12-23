package com.example.shoppingmall;

import com.example.shoppingmall.auth.MemberService;
import com.example.shoppingmall.cart.CartService;
import com.example.shoppingmall.order.OrderService;
import com.example.shoppingmall.product.*;
import com.example.shoppingmall.review.ReviewService;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ShoppingMallIntegrationTest {
    @DynamicPropertySource static void mail(DynamicPropertyRegistry registry) { TestSmtpServer.configure(registry); }
    @Autowired MemberService members;
    @Autowired ProductService products;
    @Autowired CartService carts;
    @Autowired OrderService orders;
    @Autowired ReviewService reviews;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @LocalServerPort int port;
    private static final String PASSWORD="MemberTest!123";
    MemberService.Member member() {
        return members.create(new MemberService.Registration(UUID.randomUUID()+"@test.example",PASSWORD,"테스터"),"MEMBER");
    }
    Product product(long price,int stock) { return products.create(new ProductService.Edit("테스트 商品","暮らし・雑貨",price,"商品説明","☕","",stock)); }
    OrderService.Checkout checkout(long points) { return new OrderService.Checkout(UUID.randomUUID().toString(),points,"테스터","010-1234-5678","東京都渋谷区神宮前1-2-3","MOCK_CARD"); }

    @Test void memberCouponAndShippingFlowUsesOrderTotalsAndEnforcesRoles() throws Exception {
        var member = member();
        var memberBrowser = new Browser();
        var admin = new Browser();
        var guest = new Browser();
        guest.csrf();
        assertThat(guest.send("GET", "/api/admin/events", null, false).statusCode()).isEqualTo(401);
        memberBrowser.csrf();
        assertThat(memberBrowser.login(member.email(), PASSWORD).statusCode()).isEqualTo(200);
        memberBrowser.csrf();
        admin.csrf();
        assertThat(admin.login("admin@test.example", "TestAdmin!12345").statusCode()).isEqualTo(200);
        admin.csrf();

        var now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Tokyo"));
        var title = "イベント " + UUID.randomUUID();
        var event = new com.example.shoppingmall.event.EventService.EventInput(
            title, "会員クーポン", now.minusHours(1), now.plusHours(1), 300, true);
        assertThat(memberBrowser.send("POST", "/api/admin/events", event, true).statusCode()).isEqualTo(403);
        assertThat(admin.send("POST", "/api/admin/events", event, false).statusCode()).isEqualTo(403);
        assertThat(admin.send("POST", "/api/admin/events", event, true).statusCode()).isEqualTo(204);
        var hiddenTitle = "非公開 " + UUID.randomUUID();
        var hidden = new com.example.shoppingmall.event.EventService.EventInput(
            hiddenTitle, "非公開", now.minusHours(1), now.plusHours(1), 300, false);
        assertThat(admin.send("POST", "/api/admin/events", hidden, true).statusCode()).isEqualTo(204);
        var response = guest.send("GET", "/api/events", null, false);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains(title).doesNotContain(hiddenTitle, "\"startsAt\"", "\"enabled\"");
        long eventId = jdbc.queryForObject("SELECT id FROM mall_events WHERE title = ?", Long.class, title);
        var claim = "/api/events/" + eventId + "/coupon";
        assertThat(guest.send("POST", claim, null, true).statusCode()).isEqualTo(401);
        assertThat(memberBrowser.send("POST", claim, null, true).statusCode()).isEqualTo(204);
        assertThat(memberBrowser.send("POST", claim, null, true).statusCode()).isEqualTo(409);
        assertThat(memberBrowser.send("GET", "/api/coupons/claimed-events", null, false).body()).isEqualTo("[" + eventId + "]");
        assertThat(guest.send("GET", "/api/coupons/claimed-events", null, false).statusCode()).isEqualTo(401);
        assertThat(guest.send("GET", "/api/events/" + eventId, null, false).statusCode()).isEqualTo(200);
        assertThat(guest.send("GET", "/api/events/" + eventId + "/image", null, false).statusCode()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mall_event_coupons WHERE event_id = ?", Integer.class, eventId)).isEqualTo(1);

        var product = product(1000, 3);
        carts.put(member.id(), new CartService.Change(product.id(), 1));
        var body = new OrderService.Checkout(UUID.randomUUID().toString(), 0,
            "テスター", "010-1234-5678", "東京都渋谷区神宮前1-2-3", "MOCK_CARD", eventId);
        var order = orders.checkout(member.id(), body);
        assertThat(order.couponDiscount()).isEqualTo(300);
        assertThat(order.amountPaid()).isEqualTo(700);
        assertThat(order.pointsEarned()).isEqualTo(7);
        assertThat(orders.checkout(member.id(), body).id()).isEqualTo(order.id());
        assertThat(memberBrowser.send("GET", "/api/coupons", null, false).body()).isEqualTo("[]");
        orders.cancel(member.id(), order.id());
        assertThat(memberBrowser.send("GET", "/api/coupons", null, false).body()).contains(title);
        String eventPath = "/api/admin/events/" + eventId;
        assertThat(memberBrowser.send("DELETE", eventPath, null, true).statusCode()).isEqualTo(403);
        assertThat(admin.send("DELETE", eventPath, null, false).statusCode()).isEqualTo(403);
        assertThat(admin.send("DELETE", eventPath, null, true).statusCode()).isEqualTo(204);
        assertThat(guest.send("GET", "/api/events/" + eventId, null, false).statusCode()).isEqualTo(404);
        assertThat(guest.send("GET", "/api/events", null, false).body()).doesNotContain(title);
        assertThat(admin.send("GET", "/api/admin/events", null, false).body()).doesNotContain(title);
        assertThat(admin.send("PUT", eventPath, event, true).statusCode()).isEqualTo(404);
        assertThat(memberBrowser.send("GET", "/api/coupons", null, false).body()).contains(title);

        carts.put(member.id(), new CartService.Change(product.id(), 1));
        var second = orders.checkout(member.id(), new OrderService.Checkout(UUID.randomUUID().toString(), 0,
            body.recipient(), body.phone(), body.address(), body.paymentMethod(), eventId));
        var shipping = "/api/admin/orders/" + second.id() + "/shipping";
        assertThat(memberBrowser.send("PUT", shipping, Map.of("shippingStatus", "SHIPPED"), true).statusCode()).isEqualTo(403);
        assertThat(admin.send("GET", "/api/admin/orders", null, false).statusCode()).isEqualTo(200);
        assertThat(admin.send("PUT", shipping, Map.of("shippingStatus", "DELIVERED"), true).statusCode()).isEqualTo(409);
        assertThat(admin.send("PUT", shipping, Map.of("shippingStatus", "SHIPPED"), true).statusCode()).isEqualTo(200);
        assertThat(memberBrowser.send("GET", "/api/orders/" + second.id(), null, false).body()).contains("SHIPPED");
        assertThat(memberBrowser.send("POST", "/api/orders/" + second.id() + "/cancel", null, true).statusCode()).isEqualTo(409);
        assertThat(admin.send("PUT", shipping, Map.of("shippingStatus", "DELIVERED"), true).statusCode()).isEqualTo(200);
    }

    @Test void supportThreadsKeepMessagesPrivateAndAllowAdministratorReplies() throws Exception {
        var guest = new Browser();
        assertThat(guest.send("GET", "/api/support/faq", null, false).statusCode()).isEqualTo(200);
        String threads = "/api/support/threads";
        assertThat(guest.send("GET", threads, null, false).statusCode()).isEqualTo(401);

        var customer = signIn(member().email(), PASSWORD);
        var other = signIn(member().email(), PASSWORD);
        var admin = signIn("admin@test.example", "TestAdmin!12345");
        String inbox = "/api/admin/support/threads";
        long firstThread = 0;
        for (String kind : List.of("INQUIRY", "CHAT")) {
            var draft = Map.of("kind", kind, "subject", "配送の質問", "message", "発送日はいつですか？");
            assertThat(customer.send("POST", threads, draft, false).statusCode()).isEqualTo(403);
            var created = customer.send("POST", threads, draft, true);
            assertThat(created.statusCode()).isEqualTo(201);
            long id = json.readTree(created.body()).get("id").asLong();
            if (firstThread == 0) firstThread = id;
            String suffix = "/" + id + "/messages";
            assertThat(other.send("GET", threads + suffix, null, false).statusCode()).isEqualTo(404);
            assertThat(other.send("POST", threads + suffix, Map.of("message", "第三者"), true).statusCode()).isEqualTo(404);
            assertThat(customer.send("GET", inbox, null, false).statusCode()).isEqualTo(403);
            assertThat(admin.send("GET", inbox, null, false).body()).contains("配送の質問", kind);
            var first = customer.send("GET", threads + suffix, null, false);
            assertThat(first.statusCode()).isEqualTo(200);
            long cursor = json.readTree(first.body()).get(0).get("id").asLong();
            var answer = Map.of("message", "明日発送予定です。");
            assertThat(admin.send("POST", inbox + suffix, answer, false).statusCode()).isEqualTo(403);
            assertThat(admin.send("POST", inbox + suffix, answer, true).statusCode()).isEqualTo(204);
            var next = customer.send("GET", threads + suffix + "?after=" + cursor, null, false);
            assertThat(next.statusCode()).isEqualTo(200);
            assertThat(next.body()).contains("明日発送予定です。", "\"fromAdmin\":true").doesNotContain("発送日はいつですか？");
            var latest = json.readTree(admin.send("GET", inbox, null, false).body()).get(0);
            assertThat(latest.get("awaitingReply").asBoolean()).isFalse();
        }
        assertThat(customer.send("POST", threads + "/" + firstThread + "/messages",
            Map.of("message","追加の質問"), true).statusCode()).isEqualTo(204);
        var reopened = json.readTree(admin.send("GET", inbox, null, false).body()).get(0);
        assertThat(reopened.get("id").asLong()).isEqualTo(firstThread);
        assertThat(reopened.get("awaitingReply").asBoolean()).isTrue();
    }

    @Test void blacklistStopsOnlyNewPurchasesAndPreservesPurchaseHistory() throws Exception {
        var member = member();
        var buyer = signIn(member.email(), PASSWORD);
        var admin = signIn("admin@test.example", "TestAdmin!12345");
        var product = product(1000, 3);
        carts.put(member.id(), new CartService.Change(product.id(), 1));
        var previous = checkout(0);
        var order = orders.checkout(member.id(), previous);
        var list = "/api/admin/members";
        var history = list + "/" + member.id() + "/orders";
        var restriction = list + "/" + member.id() + "/blacklist";
        assertThat(buyer.send("GET", history, null, false).statusCode()).isEqualTo(403);
        var purchaseHistory = admin.send("GET", history, null, false);
        assertThat(purchaseHistory.statusCode()).isEqualTo(200);
        assertThat(json.readTree(purchaseHistory.body()).get(0).get("id").asLong()).isEqualTo(order.id());
        var block = Map.of("blocked", true, "reason", "管理者確認");
        assertThat(admin.send("PUT", restriction, block, false).statusCode()).isEqualTo(403);
        assertThat(buyer.send("PUT", restriction, block, true).statusCode()).isEqualTo(403);
        assertThat(admin.send("PUT", restriction, Map.of("blocked", true), true).statusCode()).isEqualTo(400);
        assertThat(admin.send("PUT", restriction, block, true).statusCode()).isEqualTo(204);
        var listed = admin.send("GET", list + "?blockedOnly=true&search=" + URLEncoder.encode(member.email(), java.nio.charset.StandardCharsets.UTF_8), null, false);
        assertThat(listed.statusCode()).isEqualTo(200);
        assertThat(listed.body()).contains(member.email(), "管理者確認");
        assertThat(orders.checkout(member.id(), previous).id()).isEqualTo(order.id());
        carts.put(member.id(), new CartService.Change(product.id(), 1));
        var draft = checkout(0);
        var next = new OrderService.Checkout(draft.requestKey(),0,draft.recipient(),draft.phone(),draft.address(),draft.paymentMethod(),null,
            new OrderService.Confirmation(List.of(new OrderService.ConfirmedItem(product.id(),1000,1)),0));
        assertThat(buyer.send("POST", "/api/orders/checkout", next, true).statusCode()).isEqualTo(403);
        assertThat(carts.list(member.id())).hasSize(1);
        assertThat(products.findById(product.id()).stock()).isEqualTo(2);
        assertThat(orders.list(member.id())).hasSize(1);
        assertThat(admin.send("PUT", restriction, Map.of("blocked", false), true).statusCode()).isEqualTo(204);
        assertThat(buyer.send("POST", "/api/orders/checkout", next, true).statusCode()).isEqualTo(200);
        assertThat(orders.list(member.id())).hasSize(2);
        products.update(product.id(), new ProductService.Edit("変更","分類",1200,"説明","📦","",null));
        assertThat(products.findById(product.id()).stock()).isEqualTo(1);
        carts.put(member.id(), new CartService.Change(product.id(), 1));
        assertThatThrownBy(() -> products.update(product.id(), new ProductService.Edit("変更","分類",1200,"説明","📦","",5)))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(400));
        assertThat(admin.send("GET", history + "?page=1", null, false).body()).isEqualTo("[]");
        var stale = new OrderService.Checkout(UUID.randomUUID().toString(),0,draft.recipient(),draft.phone(),draft.address(),draft.paymentMethod(),null,next.confirmation());
        assertThat(buyer.send("POST", "/api/orders/checkout", stale, true).statusCode()).isEqualTo(409);
        assertThat(orders.list(member.id())).hasSize(2);
        assertThat(purchaseHistory.body()).doesNotContain("\"recipient\"", "\"phone\"", "\"address\"");
    }

    private Browser signIn(String email, String password) throws Exception {
        var browser = new Browser();
        browser.csrf();
        assertThat(browser.login(email, password).statusCode()).isEqualTo(200);
        browser.csrf();
        return browser;
    }

    @Test void purchasePersistsSnapshotPaymentStockAndPoints() {
        var member=member(); var product=product(18000,10);
        carts.put(member.id(),new CartService.Change(product.id(),2));
        var order=orders.checkout(member.id(),checkout(0));
        assertThat(order.amountPaid()).isEqualTo(36000);
        assertThat(order.pointsEarned()).isEqualTo(360);
        assertThat(members.byId(member.id()).points()).isEqualTo(360);
        assertThat(products.findById(product.id()).stock()).isEqualTo(8);
        assertThat(carts.list(member.id())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mall_payments WHERE order_id=?",Integer.class,order.id())).isEqualTo(1);
        products.update(product.id(),new ProductService.Edit("編集된 商品","ファッション",999,"새 설명","👜","",null));
        assertThat(orders.detail(member.id(),order.id()).items().getFirst().unitPrice()).isEqualTo(18000);
        assertThat(orders.detail(member.id(),order.id()).items().getFirst().name()).isEqualTo("테스트 商品");
    }
    @Test void pointsSpendAndCancellationAreIdempotent() {
        var member=member(); var product=product(10000,10);
        carts.put(member.id(),new CartService.Change(product.id(),1));
        var first=orders.checkout(member.id(),checkout(0));
        assertThat(members.byId(member.id()).points()).isEqualTo(100);
        carts.put(member.id(),new CartService.Change(product.id(),1));
        var second=orders.checkout(member.id(),checkout(100));
        assertThat(second.amountPaid()).isEqualTo(9900);
        assertThat(members.byId(member.id()).points()).isEqualTo(99);
        orders.cancel(member.id(),second.id());orders.cancel(member.id(),second.id());
        assertThat(members.byId(member.id()).points()).isEqualTo(100);
        assertThat(products.findById(product.id()).stock()).isEqualTo(9);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mall_payments WHERE order_id=? AND kind='REFUND'",Integer.class,second.id())).isEqualTo(1);
        orders.cancel(member.id(),first.id());
        assertThat(members.byId(member.id()).points()).isZero();
        assertThat(products.findById(product.id()).stock()).isEqualTo(10);
    }
    @Test void fullPointsPurchaseAndSpentRewardsCancellation() {
        var member=member();var expensive=product(10000,2);var cheap=product(100,3);
        carts.put(member.id(),new CartService.Change(expensive.id(),1));
        var first=orders.checkout(member.id(),checkout(0));
        carts.put(member.id(),new CartService.Change(cheap.id(),1));
        var second=orders.checkout(member.id(),checkout(100));
        assertThat(second.amountPaid()).isZero();assertThat(second.pointsEarned()).isZero();
        orders.cancel(member.id(),first.id());
        assertThat(members.byId(member.id()).points()).isEqualTo(-100);
        carts.put(member.id(),new CartService.Change(cheap.id(),1));
        assertThatThrownBy(() -> orders.checkout(member.id(),checkout(1))).isInstanceOf(ResponseStatusException.class);
        orders.cancel(member.id(),second.id());
        assertThat(members.byId(member.id()).points()).isZero();
    }
    @Test void insufficientPointsAndStockDoNotMutateOrderState() {
        var member=member();var product=product(1000,1);
        carts.put(member.id(),new CartService.Change(product.id(),1));
        assertThatThrownBy(() -> orders.checkout(member.id(),checkout(1))).isInstanceOf(ResponseStatusException.class);
        assertThat(orders.list(member.id())).isEmpty();
        assertThat(products.findById(product.id()).stock()).isEqualTo(1);
        movements.release(product.id(), 1);
        assertThatThrownBy(() -> orders.checkout(member.id(),checkout(0))).isInstanceOf(ResponseStatusException.class);
        assertThat(carts.list(member.id())).hasSize(1);
    }
    @Test void duplicateCheckoutAndForeignOrderAreProtected() {
        var member=member();var stranger=member();var product=product(1000,3);
        carts.put(member.id(),new CartService.Change(product.id(),1));
        var body=checkout(0);var order=orders.checkout(member.id(),body);
        assertThat(orders.checkout(member.id(),body).id()).isEqualTo(order.id());
        assertThat(orders.list(member.id())).hasSize(1);
        assertThat(products.findById(product.id()).stock()).isEqualTo(2);
        assertThatThrownBy(() -> orders.detail(stranger.id(),order.id())).isInstanceOfSatisfying(ResponseStatusException.class,e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        assertThatThrownBy(() -> orders.cancel(stranger.id(),order.id())).isInstanceOf(ResponseStatusException.class);
    }
    @Test void rollbackRestoresStockCartAndOrderAfterPaymentInsertFailure() {
        var member=member();var product=product(12345,2);
        carts.put(member.id(),new CartService.Change(product.id(),1));
        jdbc.execute("ALTER TABLE mall_payments ADD CONSTRAINT test_reject_amount CHECK (amount <> 12345)");
        try {
            assertThatThrownBy(() -> orders.checkout(member.id(),checkout(0))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(orders.list(member.id())).isEmpty();
            assertThat(products.findById(product.id()).stock()).isEqualTo(2);
            assertThat(carts.list(member.id())).hasSize(1);
            assertThat(members.byId(member.id()).points()).isZero();
        } finally { jdbc.execute("ALTER TABLE mall_payments DROP CONSTRAINT test_reject_amount"); }
    }
    @Autowired com.example.shoppingmall.event.EventService events;

    @Test void lastCouponHasOnlyOneWinner() throws Exception {
        var a=member();
        var b=member();
        String title=UUID.randomUUID().toString();
        var now=java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Tokyo"));
        events.save(null,new com.example.shoppingmall.event.EventService.EventInput(
            title,"先着",now.minusHours(1),now.plusHours(1),100,true,null,1));
        long event=jdbc.queryForObject("SELECT id FROM mall_events WHERE title=?",Long.class,title);
        var gate=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var tasks=new ArrayList<Future<Integer>>();
            for(var buyer:List.of(a,b)) tasks.add(pool.submit(()->{
                gate.await(10,TimeUnit.SECONDS);
                try { events.claim(buyer.id(),event); return 200; }
                catch(ResponseStatusException ex) { return ex.getStatusCode().value(); }
            }));
            assertThat(List.of(tasks.get(0).get(),tasks.get(1).get())).containsExactlyInAnyOrder(200,409);
            assertThat(events.detail(event).issued()).isEqualTo(1);
        } finally { events.delete(event); }
    }

    @Test void addressBookIsPrivate() throws Exception {
        var a=member();
        var b=member();
        var browser=new Browser();
        browser.csrf();
        browser.login(a.email(),PASSWORD);
        browser.csrf();
        var path="/api/addresses";
        var body=Map.of("recipient","田中","phone","09012345678","address","東京都千代田区1","preferred",true);
        assertThat(browser.send("POST",path,body,true).statusCode()).isEqualTo(200);
        var list=json.readTree(browser.send("GET",path,null,false).body());
        assertThat(list.get(0).path("preferred").asBoolean()).isTrue();
        long id=list.get(0).path("id").asLong();
        var other=new Browser();
        other.csrf();
        other.login(b.email(),PASSWORD);
        other.csrf();
        assertThat(other.send("GET",path,null,false).body()).isEqualTo("[]");
        assertThat(other.send("DELETE",path+"/"+id,null,true).statusCode()).isEqualTo(404);
        assertThat(browser.send("DELETE",path+"/"+id,null,true).statusCode()).isEqualTo(200);
    }

    @Test void optionsKeepIndependentBalancesAndLog() throws Exception {
        var root=product(500,4);
        var sku=products.create(new ProductService.Edit("Blue L","暮らし・雑貨",700,"Blue","x","",2),root.id());
        var guest=new Browser();
        assertThat(json.readTree(guest.send("GET","/api/products/"+sku.id()+"/options",null,false).body()).size()).isEqualTo(2);
        assertThat(guest.send("GET","/api/products/"+sku.id()+"/similar",null,false).statusCode()).isEqualTo(200);
        var recent=json.readTree(guest.send("GET","/api/products/recent?ids="+sku.id()+","+root.id(),null,false).body());
        assertThat(recent.get(0).path("id").asLong()).isEqualTo(sku.id());
        var buyer=member();
        carts.put(buyer.id(),new CartService.Change(sku.id(),1));
        var order=orders.checkout(buyer.id(),checkout(0));
        assertThat(order.amountPaid()).isEqualTo(700);
        assertThat(products.findById(root.id()).stock()).isEqualTo(4);
        assertThat(products.findById(sku.id()).stock()).isEqualTo(1);
        orders.cancel(buyer.id(),order.id());
        assertThat(jdbc.queryForList("SELECT reason FROM mall_stock_log WHERE product_id=? ORDER BY id",String.class,sku.id()))
            .containsExactly("CREATE","SALE","CANCEL");
    }

    @Test void concurrentBuyersCannotOversellLastItem() throws Exception {
        var a=member();var b=member();var product=product(1000,1);
        carts.put(a.id(),new CartService.Change(product.id(),1));carts.put(b.id(),new CartService.Change(product.id(),1));
        var successes=new AtomicInteger();var conflicts=new AtomicInteger();
        var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            List<Future<?>> futures=new ArrayList<>();
            for(var buyer:List.of(a,b)) futures.add(pool.submit(() -> {
                try { gate.await(); orders.checkout(buyer.id(),checkout(0));successes.incrementAndGet(); }
                catch(ResponseStatusException ex) { if(ex.getStatusCode().value()!=409) throw ex;conflicts.incrementAndGet(); }
                catch(InterruptedException ex) { throw new RuntimeException(ex); }
            }));
            gate.countDown();for(var future:futures) future.get(15,TimeUnit.SECONDS);
        }
        assertThat(successes.get()).isEqualTo(1);assertThat(conflicts.get()).isEqualTo(1);
        assertThat(products.findById(product.id()).stock()).isZero();
    }
    @Test void concurrentDuplicateRequestCreatesOnePayment() throws Exception {
        var member=member();var product=product(1000,2);var request=checkout(0);
        carts.put(member.id(),new CartService.Change(product.id(),1));
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(() -> orders.checkout(member.id(),request));var b=pool.submit(() -> orders.checkout(member.id(),request));
            assertThat(a.get(15,TimeUnit.SECONDS).id()).isEqualTo(b.get(15,TimeUnit.SECONDS).id());
        }
        assertThat(orders.list(member.id())).hasSize(1);assertThat(products.findById(product.id()).stock()).isEqualTo(1);
    }
    @Test void wishlistAndVerifiedReviewPermissions() {
        var member=member();var product=product(1000,5);
        carts.wish(member.id(),product.id());carts.wish(member.id(),product.id());assertThat(carts.wishlist(member.id())).hasSize(1);
        assertThatThrownBy(() -> reviews.write(member.id(),product.id(),new ReviewService.Write(5,"좋아요"))).isInstanceOf(ResponseStatusException.class);
        carts.put(member.id(),new CartService.Change(product.id(),1));orders.checkout(member.id(),checkout(0));
        reviews.write(member.id(),product.id(),new ReviewService.Write(5,"좋아요"));
        var review=reviews.list(product.id()).getFirst();
        assertThatThrownBy(() -> reviews.delete(member().id(),review.id())).isInstanceOf(ResponseStatusException.class);
        reviews.delete(member.id(),review.id());assertThat(reviews.list(product.id())).isEmpty();
        products.delete(product.id());assertThat(orders.list(member.id()).getFirst().items()).hasSize(1);
    }
    @Test void httpSessionCsrfAdminAndValidation() throws Exception {
        var guest=new Browser();
        assertThat(guest.send("GET","/api/cart",null,false).statusCode()).isEqualTo(401);
        assertThat(guest.send("POST","/api/auth/register",Map.of("email","x@test.example","password",PASSWORD,"name","お名前"),false).statusCode()).isEqualTo(403);
        assertThat(guest.send("POST","/api/auth/email/send",Map.of("email","x@test.example"),false).statusCode()).isEqualTo(403);
        guest.csrf();
        assertThat(guest.send("POST","/api/auth/register",Map.of("email","bad","password","short","name",""),true).statusCode()).isEqualTo(400);
        String email=UUID.randomUUID()+"@test.example";
        assertThat(guest.send("POST","/api/auth/register",Map.of("email",email,"password",PASSWORD,"name","회원"),true).statusCode()).isEqualTo(400);
        assertThat(guest.send("POST","/api/auth/email/send",Map.of("email",email),true).statusCode()).isEqualTo(200);
        String code=TestSmtpServer.INSTANCE.codeFor(email);
        var anotherBrowser=new Browser();anotherBrowser.csrf();
        assertThat(anotherBrowser.send("POST","/api/auth/email/verify",Map.of("email",email,"code",code),true).statusCode()).isEqualTo(400);
        assertThat(guest.send("POST","/api/auth/email/verify",Map.of("email",email,"code",code),true).statusCode()).isEqualTo(200);
        assertThat(guest.send("POST","/api/auth/register",Map.of("email",email,"password",PASSWORD,"name","회원","role","ADMIN"),true).statusCode()).isEqualTo(200);
        assertThat(guest.login(email,"wrong").statusCode()).isEqualTo(401);guest.csrf();
        assertThat(guest.login(email,PASSWORD).statusCode()).isEqualTo(200);guest.csrf();
        var me=guest.send("GET","/api/auth/me",null,false);
        assertThat(me.body()).contains("MEMBER").doesNotContain("password");
        assertThat(jdbc.queryForObject("SELECT password_hash FROM mall_members WHERE email=?",String.class,email)).startsWith("$2").isNotEqualTo(PASSWORD);
        var edit=Map.of("name","管理商品","category","暮らし・雑貨","price",1000,"description","설명","emoji","☕","imageUrl","","stock",2);
        assertThat(guest.send("POST","/api/admin/products",edit,true).statusCode()).isEqualTo(403);
        assertThat(guest.send("PUT","/api/cart",Map.of("productId",1,"quantity",-1),true).statusCode()).isEqualTo(400);
        assertThat(guest.send("POST","/api/orders/checkout",Map.of("requestKey",UUID.randomUUID().toString(),"pointsUsed",0,"recipient","お名前","phone","010-1234-5678","address","서울시 테스트로","paymentMethod","REAL_CARD"),true).statusCode()).isEqualTo(400);
        var admin=new Browser();admin.csrf();assertThat(admin.login("admin@test.example","TestAdmin!12345").statusCode()).isEqualTo(200);admin.csrf();
        var response=admin.send("POST","/api/admin/products",edit,true);assertThat(response.statusCode()).isEqualTo(200);
        long productId=json.readTree(response.body()).get("id").asLong();
        var fields = new HashMap<String,Object>(edit);
        fields.remove("stock");
        assertThat(admin.send("PUT","/api/admin/products/"+productId,fields,true).statusCode()).isEqualTo(200);
        assertThat(admin.send("DELETE","/api/admin/products/"+productId,null,true).statusCode()).isEqualTo(200);
        assertThat(guest.send("POST","/api/auth/logout",null,true).statusCode()).isEqualTo(204);
        assertThat(guest.send("GET","/api/auth/me",null,false).statusCode()).isEqualTo(401);
    }
    @Test void catalogPagesApplyPriceStockAndSearchFilters() throws Exception {
        String category = "検索検証";
        for (int index = 0; index < 26; index++) {
            products.create(new ProductService.Edit("Catalog " + index, category, 1000 + index,
                "Filter description", "☕", "", index == 25 ? 0 : 3));
        }
        var guest = new Browser();
        String query = "/api/products/catalog?category=" + URLEncoder.encode(category, java.nio.charset.StandardCharsets.UTF_8)
            + "&search=filter&min=1000&max=1025&inStock=true&sort=low&page=";
        var response = guest.send("GET", query + "0", null, false);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var first = json.readTree(response.body());
        assertThat(first.get("total").asInt()).isEqualTo(25);
        assertThat(first.get("products").size()).isEqualTo(24);
        assertThat(first.get("products").get(0).get("price").asLong()).isEqualTo(1000);
        var last = json.readTree(guest.send("GET", query + "1", null, false).body()).get("products");
        assertThat(last.size()).isEqualTo(1);
        assertThat(last.get(0).get("price").asLong()).isEqualTo(1024);
    }

    @Test void approvedLineReturnUpdatesReportsRecommendationsStockAndPointsOnce() throws Exception {
        var buyer = member();
        var first = product(1000, 5);
        var second = product(2000, 5);
        carts.put(buyer.id(), new CartService.Change(first.id(), 2));
        carts.put(buyer.id(), new CartService.Change(second.id(), 1));
        var order = orders.checkout(buyer.id(), checkout(0));

        var buyerBrowser = new Browser();
        buyerBrowser.csrf();
        assertThat(buyerBrowser.login(buyer.email(), PASSWORD).statusCode()).isEqualTo(200);
        buyerBrowser.csrf();
        var admin = new Browser();
        admin.csrf();
        assertThat(admin.login("admin@test.example", "TestAdmin!12345").statusCode()).isEqualTo(200);
        admin.csrf();
        var guest = new Browser();
        String related = "/api/products/" + first.id() + "/related";
        var matches = guest.send("GET", related, null, false);
        assertThat(matches.statusCode()).as(matches.body()).isEqualTo(200);
        assertThat(json.readTree(matches.body()).get(0).get("id").asLong()).isEqualTo(second.id());

        String request = "/api/orders/" + order.id() + "/returns";
        var body = Map.of("productId", first.id(), "reason", "サイズが合いません");
        assertThat(buyerBrowser.send("POST", request, body, true).statusCode()).isEqualTo(409);
        orders.updateShipment(order.id(), com.example.shoppingmall.order.OrderEntity.ShippingStatus.SHIPPED);
        orders.updateShipment(order.id(), com.example.shoppingmall.order.OrderEntity.ShippingStatus.DELIVERED);
        var submitted = buyerBrowser.send("POST", request, body, true);
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        assertThat(buyerBrowser.send("POST", request, body, true).body()).isEqualTo(submitted.body());
        String decision = "/api/admin/returns/" + json.readTree(submitted.body()).get("orderItemId").asLong();
        assertThat(buyerBrowser.send("PUT", decision, Map.of("approved", true), true).statusCode()).isEqualTo(403);
        assertThat(admin.send("GET", "/api/admin/returns", null, false).body()).contains("REQUESTED");

        var salesBefore = admin.send("GET", "/api/admin/sales?days=1", null, false);
        assertThat(salesBefore.statusCode()).as(salesBefore.body()).isEqualTo(200);
        long priorRefunds = json.readTree(salesBefore.body()).get("days").get(0).get("refunds").asLong();
        var approved = admin.send("PUT", decision, Map.of("approved", true), true);
        assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
        assertThat(json.readTree(approved.body()).get("refundAmount").asLong()).isEqualTo(2000);
        assertThat(admin.send("PUT", decision, Map.of("approved", true), true).body()).isEqualTo(approved.body());
        assertThat(products.findById(first.id()).stock()).isEqualTo(5);
        assertThat(products.findById(second.id()).stock()).isEqualTo(4);
        assertThat(members.byId(buyer.id()).points()).isEqualTo(20);
        assertThat(orders.points(buyer.id()).getFirst().kind()).isEqualTo("RETURN");
        assertThat(guest.send("GET", related, null, false).body()).isEqualTo("[]");
        var salesAfter = admin.send("GET", "/api/admin/sales?days=1", null, false);
        assertThat(json.readTree(salesAfter.body()).get("days").get(0).get("refunds").asLong())
            .isEqualTo(priorRefunds + 2000);
    }

    @Test void catalogNormalizesBothWidthsAndReturnsStructuredQueryErrors() throws Exception {
        jdbc.update("""
            INSERT INTO mall_products (name, category, price, description, emoji, stock, active)
            VALUES (?, ?, 1000, ?, 'x', 5, 1)
            """, "ＡＢＣ幅テスト", "幅テスト", "旧データのカメラ");
        products.backfillSearchText();
        var product = products.create(new ProductService.Edit("更新テスト", "幅テスト", 1000, "未更新", "x", "", 5));
        products.update(product.id(), new ProductService.Edit("更新テスト", "幅テスト", 1000, "ｶﾒﾗ", "x", "", null));
        var guest = new Browser();
        for (String keyword : List.of("カメラ", "ｶﾒﾗ")) {
            var result = guest.send("GET", "/api/products/catalog?search="
                + URLEncoder.encode(keyword, java.nio.charset.StandardCharsets.UTF_8), null, false);
            assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
            assertThat(result.body()).contains("ＡＢＣ幅テスト", "更新テスト");
        }
        var ascii = guest.send("GET", "/api/products/catalog?search=abc", null, false);
        assertThat(ascii.statusCode()).as(ascii.body()).isEqualTo(200);
        assertThat(ascii.body()).contains("ＡＢＣ幅テスト");
        for (String query : List.of("page=abc", "min=x", "inStock=abc", "page=-1")) {
            var bad = guest.send("GET", "/api/products/catalog?" + query, null, false);
            assertThat(bad.statusCode()).isEqualTo(400);
            assertThat(json.readTree(bad.body()).get("message").asText()).isNotBlank();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void combinedLineRefundAndPointsNeverExceedLineValueAndReconcile(boolean legacyApproval) throws Exception {
        var buyer = member();
        var funding = product(200300, 2);
        carts.put(buyer.id(), new CartService.Change(funding.id(), 1));
        orders.checkout(buyer.id(), checkout(0));
        var lines = List.of(product(1001, 3), product(1001, 3), product(1001, 3));
        for (var line : lines) carts.put(buyer.id(), new CartService.Change(line.id(), 1));
        var order = orders.checkout(buyer.id(), checkout(2003));
        deliver(order.id());
        var buyerBrowser = authenticated(buyer.email(), PASSWORD);
        var admin = authenticated("admin@test.example", "TestAdmin!12345");
        long refunds = 0;
        long restored = 0;
        for (var line : lines.reversed()) {
            long id = requestReturn(buyerBrowser, order.id(), line.id());
            assertThat(admin.send("PUT", "/api/admin/returns/" + id, Map.of("approved", true), true).statusCode()).isEqualTo(200);
            long refunded = jdbc.queryForObject("SELECT refund_amount FROM mall_returns WHERE order_item_id = ?", Long.class, id);
            long points = jdbc.queryForObject("SELECT restored_points FROM mall_returns WHERE order_item_id = ?", Long.class, id);
            assertThat(refunded + points).isLessThanOrEqualTo(line.price());
            if (legacyApproval && line.id() == lines.getLast().id()) {
                jdbc.update("UPDATE mall_returns SET restored_points = restored_points + 1, balance_after = balance_after + 1 WHERE order_item_id = ?", id);
                jdbc.update("UPDATE mall_members SET points = points + 1 WHERE id = ?", buyer.id());
                points++;
            } else if (!legacyApproval) {
                assertThat(refunded + points).isEqualTo(line.price());
            }
            refunds += refunded;
            restored += points;
        }
        assertThat(refunds).isEqualTo(1000);
        assertThat(restored).isEqualTo(2003);
        assertThat(members.byId(buyer.id()).points()).isEqualTo(2003);
    }

    @Test void concurrentAdminsApproveOneReturnExactlyOnce() throws Exception {
        var buyer = member();
        var product = product(1000, 3);
        carts.put(buyer.id(), new CartService.Change(product.id(), 1));
        var order = orders.checkout(buyer.id(), checkout(0));
        deliver(order.id());
        long itemId = requestReturn(authenticated(buyer.email(), PASSWORD), order.id(), product.id());

        var firstAdmin = authenticated("admin@test.example", "TestAdmin!12345");
        var otherAdmin = members.create(new MemberService.Registration(UUID.randomUUID() + "@test.example",
            PASSWORD, "返品管理者"), "ADMIN");
        var secondAdmin = authenticated(otherAdmin.email(), PASSWORD);

        try (var pool = Executors.newFixedThreadPool(2); var blocker = jdbc.getDataSource().getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement("SELECT id FROM mall_members WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, buyer.id());
                try (var locked = lock.executeQuery()) { assertThat(locked.next()).isTrue(); }
                var gate = new CountDownLatch(2);
                Callable<HttpResponse<String>> approveFirst = () -> {
                    gate.countDown();
                    return firstAdmin.send("PUT", "/api/admin/returns/" + itemId, Map.of("approved", true), true);
                };
                var first = pool.submit(approveFirst);
                var second = pool.submit(() -> {
                    gate.countDown();
                    return secondAdmin.send("PUT", "/api/admin/returns/" + itemId, Map.of("approved", true), true);
                });
                try {
                    assertThat(gate.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThatThrownBy(() -> first.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                    assertThat(second.isDone()).isFalse();
                } finally {
                    blocker.commit();
                }
                var result = first.get(15, TimeUnit.SECONDS);
                assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
                var duplicate = second.get(15, TimeUnit.SECONDS);
                assertThat(duplicate.statusCode()).as(duplicate.body()).isEqualTo(200);
                assertThat(duplicate.body()).isEqualTo(result.body());
            }
        }
        assertThat(products.findById(product.id()).stock()).isEqualTo(3);
        assertThat(members.byId(buyer.id()).points()).isZero();
        assertThat(orders.points(buyer.id()).stream().filter(point -> point.kind().equals("RETURN"))).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT refund_amount FROM mall_returns WHERE order_item_id = ?", Long.class, itemId))
            .isEqualTo(1000L);
    }

    @Test void returnApprovalRollsBackWhenStockWriteFails() throws Exception {
        var buyer = member();
        var product = product(1000, 3);
        carts.put(buyer.id(), new CartService.Change(product.id(), 1));
        var order = orders.checkout(buyer.id(), checkout(0));
        deliver(order.id());
        long itemId = requestReturn(authenticated(buyer.email(), PASSWORD), order.id(), product.id());
        var admin = authenticated("admin@test.example", "TestAdmin!12345");
        String path = "/api/admin/returns/" + itemId;

        jdbc.execute("ALTER TABLE mall_products ADD CONSTRAINT test_return_stock CHECK (id <> "
            + product.id() + " OR stock <= 2)");
        try {
            var failed = admin.send("PUT", path, Map.of("approved", true), true);
            assertThat(failed.statusCode()).isBetween(400, 599);
            assertThat(products.findById(product.id()).stock()).isEqualTo(2);
            assertThat(members.byId(buyer.id()).points()).isEqualTo(10);
            assertThat(orders.points(buyer.id())).hasSize(1);
            var row = jdbc.queryForMap("""
                SELECT status AS state, refund_amount AS refund, resolved_at AS resolved_time
                FROM mall_returns WHERE order_item_id = ?
                """, itemId);
            assertThat(row.get("state")).isEqualTo("REQUESTED");
            assertThat(((Number) row.get("refund")).longValue()).isZero();
            assertThat(row.get("resolved_time")).isNull();
        } finally {
            jdbc.execute("ALTER TABLE mall_products DROP CONSTRAINT test_return_stock");
        }

        var retried = admin.send("PUT", path, Map.of("approved", true), true);
        assertThat(retried.statusCode()).as(retried.body()).isEqualTo(200);
        assertThat(products.findById(product.id()).stock()).isEqualTo(3);
        assertThat(members.byId(buyer.id()).points()).isZero();
    }

    @Autowired StockMovementService movements;

    @Test void receiptValidatesAccessQuantityAndActiveProduct() throws Exception {
        var item = product(100, 999998);
        var path = "/api/admin/products/" + item.id() + "/receipts";
        var admin = authenticated("admin@test.example", "TestAdmin!12345");
        var buyer = authenticated(member().email(), PASSWORD);
        var input = Map.of("quantity", 2);
        assertThat(buyer.send("POST", path, input, true).statusCode()).isEqualTo(403);
        assertThat(admin.send("POST", path, input, false).statusCode()).isEqualTo(403);
        for (var invalid : List.of(Map.of(), Map.of("quantity", 0), Map.of("quantity", -1),
                Map.of("quantity", 1.5), Map.of("quantity", 1000001))) {
            assertThat(admin.send("POST", path, invalid, true).statusCode()).isEqualTo(400);
        }
        var result = admin.send("POST", path, input, true);
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(json.readTree(result.body()).get("next").asInt()).isEqualTo(1000000);
        assertThat(admin.send("POST", path, input, true).statusCode()).isEqualTo(409);
        assertThat(products.findById(item.id()).stock()).isEqualTo(1000000);
        products.delete(item.id());
        assertThat(admin.send("POST", path, input, true).statusCode()).isEqualTo(404);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM mall_stock_log WHERE product_id=? AND reason='RECEIPT'
            AND before_qty=999998 AND after_qty=1000000 AND order_id IS NULL
            """, Integer.class, item.id())).isOne();
    }

    @Test void receiptSerializesConcurrentAdditions() throws Exception {
        long id = product(100, 2).id();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Integer> add = () -> { start.await(); return movements.receive(id, 3).next(); };
            var first = pool.submit(add);
            var second = pool.submit(add);
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(5, 8);
        }
        assertThat(products.findById(id).stock()).isEqualTo(8);
        assertThat(jdbc.queryForList("""
            SELECT before_qty FROM mall_stock_log WHERE product_id=? AND reason='RECEIPT'
            AND after_qty=before_qty+3 ORDER BY id
            """, Integer.class, id)).containsExactly(2, 5);
    }

    @Test void receiptRollsBackWhenLogInsertFails() {
        long id = product(100, 2).id();
        jdbc.execute("ALTER TABLE mall_stock_log ADD CONSTRAINT test_receipt_fail CHECK (reason <> 'RECEIPT' OR product_id <> " + id + ")");
        try {
            assertThatThrownBy(() -> movements.receive(id, 3)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(products.findById(id).stock()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM mall_stock_log WHERE product_id=?", Integer.class, id)).isOne();
        } finally {
            jdbc.execute("ALTER TABLE mall_stock_log DROP CONSTRAINT test_receipt_fail");
        }
    }

    @Test void releaseEnforcesPermissionsAndPreservesStockOnInvalidEdits() throws Exception {
        long id = product(100, 3).id();
        String productPath = "/api/admin/products/" + id;
        String path = productPath + "/releases";
        var admin = authenticated("admin@test.example", "TestAdmin!12345");
        var buyer = authenticated(member().email(), PASSWORD);
        var input = Map.of("quantity", 3);
        assertThat(buyer.send("POST", path, input, true).statusCode()).isEqualTo(403);
        assertThat(admin.send("POST", path, input, false).statusCode()).isEqualTo(403);
        for (var invalid : List.of(0, -1, 1.5, 1000001)) {
            assertThat(admin.send("POST", path, Map.of("quantity", invalid), true).statusCode()).isEqualTo(400);
        }
        var edit = new ProductService.Edit("変更","分類",100,"説明","x","",99);
        assertThat(admin.send("PUT", productPath + "?originalStock=3", edit, true).statusCode()).isEqualTo(400);
        assertThat(products.findById(id).stock()).isEqualTo(3);
        var response = admin.send("POST", path, input, true);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(json.readTree(response.body()).get("next").asInt()).isZero();
        assertThat(admin.send("POST", path, input, true).statusCode()).isEqualTo(409);
        assertThat(products.findById(id).stock()).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM mall_stock_log WHERE product_id=? AND reason='RELEASE'
            AND before_qty=3 AND after_qty=0 AND order_id IS NULL
            """, Integer.class, id)).isOne();
        products.delete(id);
        assertThat(admin.send("POST", path, input, true).statusCode()).isEqualTo(404);
    }

    @Test void releaseOnlyOnceWhenTwoRequestsCompeteForLastUnit() throws Exception {
        long id = product(100, 1).id();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Integer> action = () -> {
                start.await();
                try {
                    movements.release(id, 1);
                    return 200;
                } catch (ResponseStatusException ex) {
                    return ex.getStatusCode().value();
                }
            };
            var first = pool.submit(action);
            var second = pool.submit(action);
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(products.findById(id).stock()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mall_stock_log WHERE product_id=? AND reason='RELEASE'",
            Integer.class, id)).isOne();
    }

    @Test void releaseRollsBackWhenLogInsertFails() {
        long id = product(100, 2).id();
        jdbc.execute("ALTER TABLE mall_stock_log ADD CONSTRAINT test_release_fail CHECK (reason <> 'RELEASE' OR product_id <> " + id + ")");
        try {
            assertThatThrownBy(() -> movements.release(id, 1)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(products.findById(id).stock()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM mall_stock_log WHERE product_id=?", Integer.class, id)).isOne();
        } finally {
            jdbc.execute("ALTER TABLE mall_stock_log DROP CONSTRAINT test_release_fail");
        }
    }

    private Browser authenticated(String email, String password) throws Exception {
        var browser = new Browser();
        browser.csrf();
        assertThat(browser.login(email, password).statusCode()).isEqualTo(200);
        browser.csrf();
        return browser;
    }

    private void deliver(long orderId) {
        orders.updateShipment(orderId, com.example.shoppingmall.order.OrderEntity.ShippingStatus.SHIPPED);
        orders.updateShipment(orderId, com.example.shoppingmall.order.OrderEntity.ShippingStatus.DELIVERED);
    }

    private long requestReturn(Browser buyer, long orderId, long productId) throws Exception {
        var response = buyer.send("POST", "/api/orders/" + orderId + "/returns",
            Map.of("productId", productId, "reason", "返品テスト"), true);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("orderItemId").asLong();
    }

    class Browser {
        final HttpClient client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        String token;
        void csrf() throws Exception { token=json.readTree(send("GET","/api/auth/csrf",null,false).body()).get("token").asText(); }
        HttpResponse<String> login(String email,String password) throws Exception {
            return client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/auth/login"))
                .header("X-CSRF-TOKEN",token).header("Content-Type","application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("email="+URLEncoder.encode(email,java.nio.charset.StandardCharsets.UTF_8)+"&password="+URLEncoder.encode(password,java.nio.charset.StandardCharsets.UTF_8))).build(),HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> send(String method,String path,Object body,boolean csrf) throws Exception {
            var builder=HttpRequest.newBuilder(URI.create("http://localhost:"+port+path)).header("Content-Type","application/json");
            if(csrf) builder.header("X-CSRF-TOKEN",token);
            return client.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        }
    }
}
