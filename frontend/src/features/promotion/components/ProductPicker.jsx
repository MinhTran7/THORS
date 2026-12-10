import { useMemo, useState } from 'react';
import { Box, Checkbox, CircularProgress, InputAdornment, TextField, Typography } from '@mui/material';
import { PictureOutlined, SearchOutlined } from '@ant-design/icons';
import CategoryTreeSelect from 'components/CategoryTreeSelect';
import { useCategories } from '../hooks';
import { C, fieldSx } from '../theme';
import { busyLabel, priceRange, productIdOf, productNameOf, salePrice } from '../utils';

// Độ rộng cột và kiểu bảng chọn sản phẩm
const columns = {
  xs: '28px 44px minmax(0, 1fr) 120px',
  md: '28px 44px minmax(0, 2fr) minmax(0, 0.6fr) minmax(0, 1fr) minmax(0, 1fr) minmax(0, 1fr)'
};
const headSx = { fontSize: 11.5, fontWeight: 700, color: C.subtle, textTransform: 'uppercase', letterSpacing: 0.4 };
const desktop = { display: { xs: 'none', md: 'block' } };
const checkSx = { p: 0.5, '&:hover': { bgcolor: 'transparent' }, '&.Mui-checked': { color: C.yellowCheck } };
// Chữ thường tiếng Việt để tìm kiếm
const vi = (text) => String(text || '').toLocaleLowerCase('vi-VN');

// Một dòng sản phẩm: giá nhập, giá bán, giá sau giảm (đỏ khi thấp hơn giá nhập hoặc bằng 0)
function ProductRow({ product, checked, busy, discount, categoryName, onToggle }) {
  const blocked = busy && !checked;
  const discounted = Number(discount.value) > 0 && product.minPrice != null;
  const saleMin = discounted ? salePrice(product.minPrice, discount.type, discount.value) : null;
  const saleMax = discounted ? salePrice(product.maxPrice ?? product.minPrice, discount.type, discount.value) : null;
  const sale = discounted ? priceRange({ minPrice: saleMin, maxPrice: saleMax }) : '—';
  const hasCost = product.minCost != null;
  const belowCost = discounted && hasCost && (saleMin < Number(product.minCost) || saleMax < Number(product.maxCost ?? product.minCost));
  const free = discounted && Number(product.minPrice) > 0 && saleMin <= 0;
  return (
    <Box
      onClick={blocked ? undefined : onToggle}
      sx={{
        display: 'grid',
        gridTemplateColumns: columns,
        alignItems: 'center',
        gap: 1.5,
        px: 1.25,
        py: 1,
        opacity: blocked ? 0.55 : 1,
        cursor: blocked ? 'not-allowed' : 'pointer',
        borderBottom: `1px solid ${C.border}`,
        bgcolor: checked ? C.yellowSelected : C.surface,
        '&:last-of-type': { borderBottom: 0 }
      }}
    >
      <Checkbox readOnly disableRipple size="small" checked={checked} disabled={blocked} sx={checkSx} />
      <Box sx={{ width: 40, height: 40, borderRadius: 1.5, overflow: 'hidden', bgcolor: C.bg, display: 'grid', placeItems: 'center' }}>
        {product.primaryImageUrl ? (
          <Box component="img" src={product.primaryImageUrl} alt="" sx={{ width: '100%', height: '100%', objectFit: 'cover' }} />
        ) : (
          <PictureOutlined style={{ color: C.subtle }} />
        )}
      </Box>
      <Box sx={{ minWidth: 0 }}>
        <Typography noWrap sx={{ fontSize: 13.5, fontWeight: 600, color: C.text }}>
          {productNameOf(product)}
        </Typography>
        <Typography noWrap sx={{ fontSize: 12, color: busy ? C.yellowText : C.muted }}>
          {busy ? `Đang thuộc KM ${busyLabel(busy)}` : [product.sku, categoryName].filter(Boolean).join(' · ') || '—'}
        </Typography>
      </Box>
      <Typography sx={{ ...desktop, fontSize: 13, textAlign: 'center', color: Number(product.totalStock) > 0 ? C.text : C.error }}>
        {Number(product.totalStock || 0).toLocaleString('vi-VN')}
      </Typography>
      <Typography sx={{ ...desktop, fontSize: 13, color: hasCost ? C.muted : C.subtle, textAlign: 'right' }}>
        {hasCost ? priceRange({ minPrice: product.minCost, maxPrice: product.maxCost }) : '—'}
      </Typography>
      <Typography sx={{ fontSize: 13, fontWeight: 700, color: C.text, textAlign: 'right' }}>{priceRange(product)}</Typography>
      <Box sx={{ ...desktop, textAlign: 'right' }}>
        <Typography sx={{ fontSize: 13, fontWeight: 700, color: belowCost || free ? C.error : C.yellowText }}>{sale}</Typography>
        {belowCost && <Typography sx={{ fontSize: 11, color: C.error }}>Thấp hơn giá nhập</Typography>}
      </Box>
    </Box>
  );
}

// Bảng chọn sản phẩm áp dụng, có tìm kiếm và lọc theo danh mục
export default function ProductPicker({ products, loading, selected, busy, discount, onChange }) {
  const categories = useCategories();
  const [search, setSearch] = useState('');
  const [category, setCategory] = useState('ALL');

  const categoryById = useMemo(() => new Map(categories.map((c) => [String(c.categoryId), c])), [categories]);
  const visible = useMemo(() => {
    const inBranch = (id) => {
      for (let cur = id, depth = 0; cur && depth < 50; cur = String(categoryById.get(cur)?.parentId ?? ''), depth++)
        if (cur === category) return true;
      return false;
    };
    return products.filter((p) => {
      const inCategory = category === 'ALL' || inBranch(String(p.categoryId ?? ''));
      return inCategory && [productNameOf(p), p.sku].some((v) => vi(v).includes(vi(search.trim())));
    });
  }, [products, search, category, categoryById]);

  const visibleIds = visible.map(productIdOf).filter((id) => !busy[id]);
  const allVisibleChecked = visibleIds.length > 0 && visibleIds.every((id) => selected.includes(id));
  // Chọn / bỏ chọn sản phẩm
  const pick = (productIds) => onChange({ productIds });
  const toggle = (id) => pick(selected.includes(id) ? selected.filter((x) => x !== id) : [...selected, id]);
  const toggleVisible = () =>
    pick(allVisibleChecked ? selected.filter((id) => !visibleIds.includes(id)) : [...new Set([...selected, ...visibleIds])]);

  return (
    <Box>
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '2fr 1fr' }, gap: 1.5, mb: 1.5 }}>
        <TextField
          size="small"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          placeholder="Tìm sản phẩm..."
          slotProps={{
            input: {
              startAdornment: (
                <InputAdornment position="start">
                  <SearchOutlined style={{ color: C.subtle, fontSize: 15 }} />
                </InputAdornment>
              )
            }
          }}
          sx={fieldSx}
        />
        <CategoryTreeSelect
          categories={categories}
          value={category === 'ALL' ? '' : category}
          onChange={(id) => setCategory(id || 'ALL')}
          sx={{ width: '100%', minWidth: 0, borderColor: C.border, borderRadius: 2.5, fontSize: 14 }}
        />
      </Box>

      <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', mb: 1 }}>
        <Box onClick={toggleVisible} sx={{ display: 'flex', alignItems: 'center', cursor: 'pointer' }}>
          <Checkbox readOnly disableRipple size="small" checked={allVisibleChecked} sx={checkSx} />
          <Typography sx={{ fontSize: 12.5, fontWeight: 600, color: C.muted }}>Chọn tất cả</Typography>
        </Box>
        <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: selected.length ? C.yellowText : C.subtle }}>
          {products.length > 0 && selected.length === products.length
            ? `Tất cả ${products.length} sản phẩm`
            : `Đã chọn ${selected.length} sản phẩm`}
        </Typography>
      </Box>

      <Box sx={{ maxHeight: 420, overflowY: 'auto', border: `1px solid ${C.border}`, borderRadius: 2.5 }}>
        <Box
          sx={{
            display: 'grid',
            gridTemplateColumns: columns,
            gap: 1.5,
            alignItems: 'center',
            px: 1.25,
            py: 1,
            bgcolor: C.bg,
            borderBottom: `1px solid ${C.border}`,
            position: 'sticky',
            top: 0,
            zIndex: 1
          }}
        >
          <Box />
          <Box />
          <Typography sx={headSx}>Sản phẩm</Typography>
          <Typography sx={{ ...headSx, ...desktop, textAlign: 'center' }}>Tồn kho</Typography>
          <Typography sx={{ ...headSx, ...desktop, textAlign: 'right' }}>Giá nhập</Typography>
          <Typography sx={{ ...headSx, textAlign: 'right' }}>Giá bán</Typography>
          <Typography sx={{ ...headSx, ...desktop, textAlign: 'right' }}>Giá sau giảm</Typography>
        </Box>
        {loading ? (
          <Box sx={{ py: 4, textAlign: 'center' }}>
            <CircularProgress size={26} sx={{ color: C.yellow }} />
          </Box>
        ) : !visible.length ? (
          <Typography sx={{ py: 3, textAlign: 'center', color: C.muted, fontSize: 13.5 }}>Không tìm thấy sản phẩm phù hợp.</Typography>
        ) : (
          visible.map((product) => {
            const id = productIdOf(product);
            return (
              <ProductRow
                key={id}
                product={product}
                checked={selected.includes(id)}
                busy={busy[id]}
                discount={discount}
                categoryName={categoryById.get(String(product.categoryId))?.categoryName ?? product.categoryName}
                onToggle={() => toggle(id)}
              />
            );
          })
        )}
      </Box>
    </Box>
  );
}
