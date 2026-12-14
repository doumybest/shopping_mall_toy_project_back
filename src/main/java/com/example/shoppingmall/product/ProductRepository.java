package com.example.shoppingmall.product;

import java.util.*;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends JpaRepository<ProductEntity, Long> {
    List<ProductEntity> findAllByActiveOrderByIdAsc(int active);
    @Query("select p.id from ProductEntity p where p.searchText is null order by p.id")
    List<Long> findIdsMissingSearchText();
    Optional<ProductEntity> findByIdAndActive(long id,int active);

    @Modifying
    @Query(value="""
        INSERT INTO mall_stock_log(product_id,reason,before_qty,after_qty,order_id)
        VALUES (:product,:reason,:previous,:next,:orderId)
        """,nativeQuery=true)
    void logStock(long product, String reason, int previous, int next, Long orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ProductEntity p where p.id=:id")
    Optional<ProductEntity> findLockedById(@Param("id") long id);
}
