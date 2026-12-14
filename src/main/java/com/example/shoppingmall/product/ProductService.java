package com.example.shoppingmall.product;

import jakarta.validation.constraints.*;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly=true)
public class ProductService {
    public record Edit(@NotBlank @Size(max=120) String name,@NotBlank @Size(max=40) String category,
        @Min(1) @Max(100000000) long price,@NotBlank @Size(max=2000) String description,
        @NotBlank @Size(max=20) String emoji,@Size(max=1000) @Pattern(regexp="^$|https://[^\\s]+",message="HTTPSの画像URLのみ使用できます。") String imageUrl,
        @Min(0) @Max(1000000) int stock) {}

    private final ProductRepository repository;
    public ProductService(ProductRepository repository) { this.repository=repository; }
    public List<Product> findAll() { return repository.findAllByActiveOrderByIdAsc(1).stream().map(ProductService::view).toList(); }
    public Product findById(long id) {
        return repository.findByIdAndActive(id,1).map(ProductService::view)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"商品が見つかりません。"));
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public ProductEntity lockEntity(long id) {
        return repository.findLockedById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"商品が見つかりません。"));
    }
    @Transactional
    public Product create(Edit body) {
        return create(body, null);
    }

    @Transactional
    public Product create(Edit body, Long variantOf) {
        ProductEntity product=new ProductEntity();
        apply(product,body);
        if (variantOf != null) {
            var source = lockEntity(variantOf);
            if (source.getActive()!=1 || source.getName().equals(body.name().trim()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"販売中の商品を選び、商品名に色やサイズを含めてください。");
            product.setVariantRoot(source.rootId());
        }
        product.setStock(body.stock());
        product.setActive(1);
        var saved = repository.saveAndFlush(product);
        repository.logStock(saved.getId(),"CREATE",0,saved.getStock(),null);
        return view(saved);
    }
    @Transactional
    public Product update(long id,Edit body) {
        return update(id, body, null);
    }
    @Transactional
    public Product update(long id, Edit body, Integer originalStock) {
        ProductEntity product=lockEntity(id);
        if(product.getActive()!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"販売終了の商品です。");
        int currentStock = product.getStock();
        boolean changingStock = originalStock != null && originalStock != body.stock();
        if (changingStock && originalStock != currentStock)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"在庫が変更されました。商品を再読み込みしてください。");
        apply(product,body);
        if (originalStock == null || changingStock) changeStock(product,body.stock(),"ADJUST",null);
        return view(product);
    }
    // Existing products must be locked by the caller in this transaction.
    @Transactional(propagation=Propagation.MANDATORY)
    public void changeStock(ProductEntity product,int next,String reason,Long orderId) {
        if (next < 0) throw new ResponseStatusException(HttpStatus.CONFLICT,"在庫不足です。");
        if (next == product.getStock()) return;
        repository.logStock(product.getId(),reason,product.getStock(),next,orderId);
        product.setStock(next);
    }

    @Transactional
    public void delete(long id) { lockEntity(id).setActive(0); }
    private static void apply(ProductEntity product,Edit body) {
        product.setName(body.name().trim());
        product.setCategory(body.category().trim());
        product.setPrice(body.price());
        product.setDescription(body.description().trim());
        product.refreshSearchText();
        product.setEmoji(body.emoji());
        product.setImageUrl(body.imageUrl());
    }
    @Transactional
    public void backfillSearchText() {
        for (long id : repository.findIdsMissingSearchText()) {
            lockEntity(id).refreshSearchText();
        }
    }

    static String normalizeSearch(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.JAPAN);
    }

    public static Product view(ProductEntity product) {
        return new Product(product.getId(),product.getName(),product.getCategory(),product.getPrice(),
            product.getDescription(),product.getEmoji(),product.getImageUrl(),product.getStock(),product.getActive());
    }
}
