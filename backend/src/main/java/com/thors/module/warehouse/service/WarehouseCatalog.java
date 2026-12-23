package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.product.dto.CreateProductRequest;
import com.thors.module.product.repository.ProductRepository;
import com.thors.module.product.service.ProductCodes;
import com.thors.module.product.service.ProductService;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import static com.thors.module.warehouse.repository.WarehouseStore.copy;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quick catalogue creation from a purchase-order form. Reuses the product module as-is (its public
 * createProduct validation and insert with stock_quantity=0 and online_sales_enabled=0), so the
 * product, cart, shop and sales modules need no change. The sale price is optional: when given it is
 * written as the catalogue price of the variant, when empty product_detail.price stays NULL (never 0
 * and never the purchase price). The purchase price stays on the order line only.
 *
 * <p>Duplicate protection without extra schema: the warehouse lock serialises calls; a product with
 * the same normalised name requires an explicit allowSimilar=true (so a retry after a lost response
 * surfaces the product that was just created instead of creating a second one); a variant with the
 * same product/color/size is returned as existing instead of inserted again.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseCatalog {
    private final WarehouseStore s;
    private final WarehousePolicy policy;
    private final ProductService products;
    private final ProductRepository productRepository;

    /**
     * @param s                 truy cập dữ liệu kho dùng chung
     * @param policy            kiểm tra quyền
     * @param products          dịch vụ sản phẩm (module Sản phẩm)
     * @param productRepository repository sản phẩm
     */
    public WarehouseCatalog(
            WarehouseStore s,
            WarehousePolicy policy,
            ProductService products,
            ProductRepository productRepository) {
        this.s = s;
        this.policy = policy;
        this.products = products;
        this.productRepository = productRepository;
    }

    /** Khóa so sánh tên sản phẩm (bỏ dấu, chữ thường). */
    private static String key(String value) {
        return WarehouseOrders.searchKey(value);
    }

    /** Products whose normalised name equals or contains the given name. Same name is a hint only. */
    // Chỉ đọc: gom mọi câu SQL vào MỘT transaction. Nếu không, mỗi lần gọi repository JPA tự mở transaction riêng (~5 lượt gửi lệnh tới DB cloud mỗi câu).
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Map<String, Object>> similar(Account a, String name) {
        policy.view(a);
        String wanted = key(name);
        if (wanted.length() < 2) return List.of();
        var result = new ArrayList<Map<String, Object>>();
        for (var p :
                s.jdbc()
                        .queryForList(
                                "SELECT p.product_id,p.product_name,p.status,p.category_id,c.category_name FROM product p"
                                        + " LEFT JOIN category c ON c.category_id=p.category_id ORDER BY p.product_id")) {
            String have = key((String) p.get("product_name"));
            if (!have.equals(wanted) && !have.contains(wanted) && !wanted.contains(have)) continue;
            var row = copy(p);
            row.put("exact", have.equals(wanted));
            row.put(
                    "variants",
                    s.jdbc()
                            .queryForList(
                                    "SELECT detail_id,color,size,price AS sale_price,stock_quantity,status FROM"
                                            + " product_detail WHERE product_id=? ORDER BY color,size",
                                    p.get("product_id")));
            result.add(row);
            if (result.size() >= 10) break;
        }
        return result;
    }

    /** Trim and collapse inner whitespace; accents and wording are kept as typed (no merging). */
    static String clean(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    /** Khóa so sánh màu + size (chữ thường), để phát hiện màu/size trùng. */
    private static String variantKey(String color, String size) {
        return clean(color).toLowerCase(Locale.ROOT) + "\u0000" + clean(size).toLowerCase(Locale.ROOT);
    }

    /**
     * Kiểm tra danh sách màu/size tạo nhanh: không trống, không lặp, giá bán là số tiền VNĐ hợp lệ.
     *
     * @param variants danh sách gửi lên
     * @return danh sách đã bỏ khoảng trắng thừa
     * @throws ApiException 400 CATALOG_INVALID
     */
    private static List<QuickVariant> checkVariants(List<QuickVariant> variants) {
        var seen = new HashSet<String>();
        var cleaned = new ArrayList<QuickVariant>();
        for (var v : variants) {
            if (clean(v.color()).isEmpty() || clean(v.size()).isEmpty())
                throw new ApiException(400, "CATALOG_INVALID", "Màu và size không được để trống.");
            if (!seen.add(variantKey(v.color(), v.size())))
                throw new ApiException(400, "CATALOG_INVALID", "Có màu/size bị lặp trong danh sách tạo mới.");
            if (v.salePrice() != null && (v.salePrice().signum() < 0 || v.salePrice().scale() > 0))
                throw new ApiException(400, "CATALOG_INVALID", "Giá bán phải là số tiền VNĐ hợp lệ.");
            cleaned.add(new QuickVariant(clean(v.color()), clean(v.size()), v.salePrice()));
        }
        return cleaned;
    }

    /**
     * TẠO NHANH SẢN PHẨM MỚI ngay trong kho, kèm các màu/size (chỉ chủ cửa hàng).
     * Danh mục phải đang hoạt động và không còn danh mục con (cùng luật với module Sản phẩm).
     *
     * @param a người đang đăng nhập
     * @param r danh mục, tên, mô tả, các màu/size
     * @return sản phẩm vừa tạo và các màu/size
     */
    public Map<String, Object> createProduct(Account a, QuickProduct r) {
        policy.owner(a);
        s.lock();
        var variants = checkVariants(r.variants());
        if (s.count("SELECT COUNT(*) FROM category WHERE category_id=? AND status='ACTIVE'", r.categoryId()) == 0)
            throw new ApiException(400, "CATALOG_INVALID", "Hãy chọn danh mục đang hoạt động.");
        // Cùng luật với module Sản phẩm (requireLeafCategory): danh mục còn danh mục con thì không gắn sản phẩm
        if (s.count("SELECT COUNT(*) FROM category WHERE parent_id=?", r.categoryId()) > 0)
            throw new ApiException(
                    400, "CATEGORY_HAS_CHILDREN", "Danh mục này còn danh mục con. Hãy chọn tiếp danh mục con ở ô bên cạnh.");
        if (!Boolean.TRUE.equals(r.allowSimilar())) {
            var same = similar(a, r.productName()).stream().filter(p -> Boolean.TRUE.equals(p.get("exact"))).toList();
            if (!same.isEmpty())
                throw new ApiException(
                        409,
                        "SIMILAR_PRODUCT",
                        "Đã có sản phẩm cùng tên trong catalog (" + same.get(0).get("product_name")
                                + ", #" + same.get(0).get("product_id")
                                + "). Hãy chọn hàng có sẵn hoặc xác nhận đây là sản phẩm khác.");
        }
        var request = new CreateProductRequest();
        request.setCategoryId(r.categoryId());
        request.setProductName(r.productName().trim());
        request.setDescription(r.description() == null ? "" : r.description().trim());
        request.setVariants(
                variants.stream()
                        .map(
                                v -> {
                                    var x = new CreateProductRequest.VariantRequest();
                                    x.setColor(v.color());
                                    x.setSize(v.size());
                                    // The product module requires a price; a missing sale price passes its
                                    // check as 0 here and is reset to NULL below in the same transaction.
                                    x.setPrice(v.salePrice() == null ? java.math.BigDecimal.ZERO : v.salePrice());
                                    return x;
                                })
                        .toList());
        int productId;
        try {
            productId = products.createProduct(request);
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "CATALOG_INVALID", "Thông tin sản phẩm không hợp lệ: " + e.getMessage());
        }
        for (var v : variants)
            if (v.salePrice() == null)
                s.jpa().variants().clearPrice(productId, v.color(), v.size());
        s.audit(a.id(), "CATALOG_QUICK_CREATE", productId, "product with " + variants.size() + " variants");
        return result(productId, variants, Set.of());
    }

    /**
     * THÊM NHANH MÀU/SIZE cho sản phẩm đã có (chỉ chủ cửa hàng). Màu/size đã có thì bỏ qua và đánh dấu already_existed.
     *
     * @param a         người đang đăng nhập
     * @param productId id sản phẩm
     * @param r         các màu/size
     * @return sản phẩm và các màu/size được yêu cầu
     */
    public Map<String, Object> addVariants(Account a, int productId, QuickVariants r) {
        policy.owner(a);
        s.lock();
        var variants = checkVariants(r.variants());
        s.one("SELECT product_id FROM product WHERE product_id=? FOR UPDATE", productId);
        var existing = new HashSet<String>();
        int created = 0;
        for (var v : variants) {
            String color = v.color(), size = v.size();
            if (s.count(
                            "SELECT COUNT(*) FROM product_detail WHERE product_id=? AND LOWER(color)=LOWER(?) AND"
                                    + " LOWER(size)=LOWER(?)",
                            productId,
                            color,
                            size)
                    > 0) {
                existing.add(color.toLowerCase(Locale.ROOT) + "\u0000" + size.toLowerCase(Locale.ROOT));
                s.jpa().variants().restore(productId, color, size);
                continue;
            }
            productRepository.insertNewVariant(productId, size, color, v.salePrice());
            created++;
        }
        // Biến thể mới có mã vạch ngay, không cần bấm "Tạo mã" ở Tồn kho
        if (created > 0) new ProductCodes(s.jdbc()).fillMissingVariantCodes(productId);
        if (created > 0)
            s.audit(a.id(), "CATALOG_QUICK_VARIANT", productId, "added " + created + " variants");
        return result(productId, variants, existing);
    }

    /**
     * Owner nhập giá bán trước khi in tem. Chỉ ghi cột product_detail.price của các biến thể được gửi lên;
     * trả về detail_id và giá mới để màn hình in tem cập nhật ngay.
     */
    public List<Map<String, Object>> setSalePrices(Account a, SalePrices r) {
        policy.owner(a);
        var seen = new HashSet<Integer>();
        for (var p : r.prices())
            if (!seen.add(p.detailId()))
                throw new ApiException(400, "PRICE_INVALID", "Một mẫu bị nhập giá hai lần trong cùng một lần lưu.");
        // Cả danh sách chỉ tốn 2 câu SQL: kiểm mẫu còn tồn tại, rồi một câu UPDATE cho tất cả.
        String in = String.join(",", Collections.nCopies(seen.size(), "?"));
        var live = s.jdbc().queryForList(
                "SELECT detail_id FROM product_detail WHERE status<>'DELETED' AND detail_id IN (" + in + ")",
                Integer.class, seen.toArray());
        if (live.size() != seen.size())
            throw new ApiException(404, "NOT_FOUND", "Không tìm thấy mẫu cần nhập giá. Tải lại trang rồi thử lại.");
        var args = new ArrayList<Object>();
        var rows = new ArrayList<Map<String, Object>>();
        for (var p : r.prices()) {
            args.add(p.detailId());
            args.add(p.price());
            rows.add(new LinkedHashMap<>(Map.of("detail_id", p.detailId(), "price", p.price())));
        }
        args.addAll(seen);
        s.jdbc().update(
                "UPDATE product_detail SET price=CASE detail_id"
                        + " WHEN ? THEN ?".repeat(r.prices().size())
                        + " END WHERE detail_id IN (" + in + ")",
                args.toArray());
        s.audit(a.id(), "SALE_PRICE_SET", r.prices().get(0).detailId(), "set sale price for " + rows.size() + " variants");
        return rows;
    }

    /**
     * Kết quả trả về sau khi tạo: thông tin sản phẩm + từng màu/size được yêu cầu (đánh dấu cái nào đã có từ trước).
     *
     * @param productId id sản phẩm
     * @param asked     các màu/size được yêu cầu
     * @param existing  khóa màu/size đã có từ trước
     * @return sản phẩm kèm danh sách variants
     */
    private Map<String, Object> result(int productId, List<QuickVariant> asked, Set<String> existing) {
        var product =
                s.one(
                        "SELECT p.product_id,p.product_name,p.category_id,p.status FROM product p WHERE p.product_id=?",
                        productId);
        var rows = new ArrayList<Map<String, Object>>();
        for (var v : asked) {
            var d =
                    s.one(
                            "SELECT detail_id,color,size,price AS sale_price,stock_quantity,online_sales_enabled,status"
                                    + " FROM product_detail WHERE product_id=? AND LOWER(color)=LOWER(?) AND"
                                    + " LOWER(size)=LOWER(?)",
                            productId,
                            v.color().trim(),
                            v.size().trim());
            var row = copy(d);
            row.put("product_id", productId);
            row.put("product_name", product.get("product_name"));
            row.put(
                    "already_existed",
                    existing.contains(
                            v.color().trim().toLowerCase(Locale.ROOT) + "\u0000" + v.size().trim().toLowerCase(Locale.ROOT)));
            rows.add(row);
        }
        var result = copy(product);
        result.put("variants", rows);
        return result;
    }

}
