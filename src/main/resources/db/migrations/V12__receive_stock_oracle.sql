CREATE OR REPLACE PROCEDURE mall_receive_stock (
    p_product_id IN mall_products.id%TYPE,
    p_quantity   IN NUMBER,
    p_after      OUT mall_products.stock%TYPE
) AS
    v_before mall_products.stock%TYPE;
BEGIN
    IF p_quantity IS NULL OR p_quantity < 1 OR p_quantity > 1000000
       OR p_quantity <> TRUNC(p_quantity) THEN
        RAISE_APPLICATION_ERROR(-20001, 'Invalid receipt quantity');
    END IF;

    SELECT stock INTO v_before
      FROM mall_products
     WHERE id = p_product_id AND active = 1
       FOR UPDATE;

    IF v_before + p_quantity > 1000000 THEN
        RAISE_APPLICATION_ERROR(-20002, 'Stock limit exceeded');
    END IF;

    p_after := v_before + p_quantity;
    UPDATE mall_products SET stock = p_after WHERE id = p_product_id;
    INSERT INTO mall_stock_log(product_id, reason, before_qty, after_qty, order_id)
    VALUES (p_product_id, 'RECEIPT', v_before, p_after, NULL);
    -- The caller owns the transaction, including the row lock.
EXCEPTION
    WHEN NO_DATA_FOUND THEN
        RAISE_APPLICATION_ERROR(-20003, 'Active product not found');
END;
/
SHOW ERRORS PROCEDURE mall_receive_stock
