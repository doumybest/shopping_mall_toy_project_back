package com.example.shoppingmall.product;

import java.util.*;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

@RestController
public class CatalogController {
    public record ProductPage(List<Product> products, long total) {}
    private static final int SIZE = 24;
    private static final RowMapper<Product> PRODUCT = (rs, row) -> new Product(
        rs.getLong("id"), rs.getString("name"), rs.getString("category"), rs.getLong("price"),
        rs.getString("description"), rs.getString("emoji"), rs.getString("image_url"),
        rs.getInt("stock"), rs.getInt("active"));
    private final NamedParameterJdbcTemplate sql;

    public CatalogController(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @GetMapping("/api/products/categories")
    List<String> categories() {
        return sql.queryForList("SELECT DISTINCT category FROM mall_products WHERE active = 1 ORDER BY category",
            Map.of(), String.class);
    }

    @GetMapping("/api/products/catalog")
    ProductPage catalog(@RequestParam(defaultValue = "") String search,
                        @RequestParam(defaultValue = "") String category,
                        @RequestParam(required = false) Long min,
                        @RequestParam(required = false) Long max,
                        @RequestParam(defaultValue = "false") boolean inStock,
                        @RequestParam(defaultValue = "latest") String sort,
                        @RequestParam(defaultValue = "0") int page) {
        if (page < 0 || (min != null && min < 0) || (max != null && (max < 0 || (min != null && min > max)))
                || search.length() > 120 || category.length() > 40)
            throw new ResponseStatusException(BAD_REQUEST, "検索条件をご確認ください。");

        String order = switch (sort) {
            case "low" -> "price ASC, id DESC";
            case "high" -> "price DESC, id DESC";
            case "latest" -> "id DESC";
            default -> throw new ResponseStatusException(BAD_REQUEST, "並び順をご確認ください。");
        };
        Map<String, Object> parameters = new HashMap<>();
        StringBuilder where = new StringBuilder(" FROM mall_products WHERE active = 1");
        if (!category.isBlank()) {
            where.append(" AND (category = :category OR category = :legacy)");
            parameters.put("category", category);
            parameters.put("legacy", switch (category) {
                case "暮らし・雑貨" -> "리빙";
                case "ファッション" -> "패션";
                case "デジタル" -> "디지털";
                default -> category;
            });
        }
        if (!search.isBlank()) {
            String normalized = ProductService.normalizeSearch(search).strip();
            if (!normalized.isEmpty()) {
                where.append(" AND INSTR(search_text, :search) > 0");
                parameters.put("search", normalized);
            }
        }
        if (inStock) where.append(" AND stock > 0");
        if (min != null) {
            where.append(" AND price >= :min");
            parameters.put("min", min);
        }
        if (max != null) {
            where.append(" AND price <= :max");
            parameters.put("max", max);
        }

        long total = Objects.requireNonNull(sql.queryForObject("SELECT COUNT(*)" + where, parameters, Long.class));
        parameters.put("offset", (long) page * SIZE);
        List<Product> products = sql.query("SELECT *" + where + " ORDER BY " + order
            + " OFFSET :offset ROWS FETCH NEXT 24 ROWS ONLY", parameters, PRODUCT);
        return new ProductPage(products, total);
    }

    @GetMapping("/api/products/{id}/related")
    List<Product> related(@PathVariable long id) {
        return sql.query("""
            SELECT p.* FROM mall_products p
            JOIN (
                SELECT other.product_id, COUNT(DISTINCT o.id) AS frequency
                FROM mall_order_items current_item
                JOIN mall_orders o ON o.id = current_item.order_id
                JOIN mall_order_items other ON other.order_id = o.id
                WHERE current_item.product_id = :id AND other.product_id <> :id AND o.status = 'PAID'
                  AND NOT EXISTS (SELECT 1 FROM mall_returns r WHERE r.status = 'APPROVED'
                    AND r.order_item_id IN (current_item.id, other.id))
                GROUP BY other.product_id
            ) pairs ON pairs.product_id = p.id
            WHERE p.active = 1 AND p.stock > 0
            ORDER BY pairs.frequency DESC, p.id DESC FETCH FIRST 5 ROWS ONLY
            """, Map.of("id", id), PRODUCT);
    }
}
