package com.example.shoppingmall.product;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import org.springframework.web.bind.annotation.*;

@RestController
public class StockMovementController {
    private final StockMovementService movements;
    public StockMovementController(StockMovementService movements) { this.movements = movements; }

    record Input(@NotNull @Min(1) @Max(1000000) @Digits(integer=7, fraction=0) BigDecimal quantity) {}

    @PostMapping("/api/admin/products/{id}/receipts")
    StockMovementService.Movement receive(@PathVariable long id, @Valid @RequestBody Input input) {
        return movements.receive(id, input.quantity().intValueExact());
    }

    @PostMapping("/api/admin/products/{id}/releases")
    StockMovementService.Movement release(@PathVariable long id, @Valid @RequestBody Input input) {
        return movements.release(id, input.quantity().intValueExact());
    }
}
