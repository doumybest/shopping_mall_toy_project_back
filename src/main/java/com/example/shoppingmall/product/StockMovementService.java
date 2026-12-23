package com.example.shoppingmall.product;

import java.sql.SQLException;
import java.sql.Types;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class StockMovementService {
    private final JdbcTemplate jdbc;
    private final ProductService products;

    public StockMovementService(JdbcTemplate jdbc, ProductService products) {
        this.jdbc = jdbc;
        this.products = products;
    }

    public record Movement(int previous, int quantity, int next) {}

    @Transactional
    public Movement receive(long productId, int quantity) {
        return move(productId, quantity, Direction.RECEIPT);
    }

    @Transactional
    public Movement release(long productId, int quantity) {
        return move(productId, quantity, Direction.RELEASE);
    }

    private enum Direction { RECEIPT, RELEASE }

    private Movement move(long productId, int quantity, Direction direction) {
        if (quantity < 1 || quantity > 1_000_000) throw invalidQuantity();
        return jdbc.execute((ConnectionCallback<Movement>) connection -> {
            if ("H2".equals(connection.getMetaData().getDatabaseProductName())) {
                return moveInH2(productId, quantity, direction);
            }
            String sql = direction == Direction.RECEIPT
                ? "{call mall_receive_stock(?,?,?)}" : "{call mall_release_stock(?,?,?)}";
            try (var call = connection.prepareCall(sql)) {
                call.setLong(1, productId);
                call.setInt(2, quantity);
                call.registerOutParameter(3, Types.NUMERIC);
                call.execute();
                int next = call.getInt(3);
                return new Movement(direction == Direction.RECEIPT ? next - quantity : next + quantity, quantity, next);
            } catch (SQLException ex) {
                switch (ex.getErrorCode()) {
                    case 20001: throw invalidQuantity();
                    case 20002: throw stockLimit();
                    case 20003: throw missingProduct();
                    case 20004: throw new ResponseStatusException(HttpStatus.CONFLICT, "在庫不足です。");
                    default: throw ex;
                }
            }
        });
    }

    private Movement moveInH2(long id, int quantity, Direction direction) {
        var product = products.lockEntity(id);
        if (product.getActive() != 1) throw missingProduct();
        int previous = product.getStock();
        if (direction == Direction.RECEIPT && previous > 1_000_000 - quantity) throw stockLimit();
        int next = direction == Direction.RECEIPT ? previous + quantity : previous - quantity;
        products.changeStock(product, next, direction.name(), null);
        return new Movement(previous, quantity, product.getStock());
    }

    private static ResponseStatusException invalidQuantity() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "数量は1～1,000,000の整数で指定してください。");
    }
    private static ResponseStatusException stockLimit() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "入庫後の在庫が上限の1,000,000個を超えます。");
    }
    private static ResponseStatusException missingProduct() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "販売中の商品が見つかりません。");
    }
}
