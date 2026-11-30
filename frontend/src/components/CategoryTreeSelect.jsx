import { useMemo, useRef, useState } from 'react';
import PropTypes from 'prop-types';
import { Box, Popover } from '@mui/material';
import { CloseOutlined, DownOutlined } from '@ant-design/icons';
import { categoryTree } from 'features/shop/ShopCommon';

/**
 * Ô lọc danh mục dạng cây, cùng cách dùng với ô danh mục ở thanh tìm kiếm trang khách (StoreSearch):
 *  - Bấm tên danh mục để chọn (chọn danh mục cha = lọc cả nhánh con, cháu).
 *  - Bấm mũi tên bên phải để xem / thu gọn danh mục con.
 *  - Mở lại ô thì chỉ xổ đúng các danh mục cha của mục đang chọn (nhánh khác thu gọn hết) và cuộn tới mục đó.
 *  - Xổ kiểu accordion theo từng cấp: mở một nhánh thì các nhánh anh em (và con cháu của chúng) tự thu;
 *    thu một nhánh thì thu luôn con cháu của nó.
 * categories: [{ categoryId, categoryName, parentId, status? }]; value: id đang chọn, '' = tất cả.
 */

const ACCENT = '#0891B2';
const INK = '#0F172A';
const MUTED = '#64748B';

// Đường đi từ gốc tới danh mục id (các nút cha + chính nó)
function pathTo(nodes, id, trail = []) {
  for (const n of nodes) {
    const next = [...trail, n];
    if (String(n.categoryId) === String(id)) return next;
    const found = pathTo(n.children, id, next);
    if (found.length) return found;
  }
  return [];
}

// Mọi nút trong cây (trải phẳng), để đếm danh mục trùng tên
function flatten(nodes, out = []) {
  for (const n of nodes) {
    out.push(n);
    flatten(n.children || [], out);
  }
  return out;
}

// Id mọi con, cháu của một nút (không gồm chính nó)
const descendantIds = (node) => flatten(node?.children || []).map((n) => n.categoryId);

// Các nút anh em cùng cha với id (gốc thì là các nút gốc khác), không gồm chính nó
function siblingsOf(tree, id) {
  const path = pathTo(tree, id);
  const parent = path.length > 1 ? path[path.length - 2] : null;
  return (parent ? parent.children : tree).filter((n) => String(n.categoryId) !== String(id));
}

const nameKey = (name) => String(name ?? '').trim().toLowerCase();

const rowSx = (depth, selected) => ({
  flex: 1,
  minWidth: 0,
  py: 0.9,
  pl: 2 + depth * 2.25,
  pr: 1,
  border: 0,
  bgcolor: 'transparent',
  textAlign: 'left',
  font: 'inherit',
  fontSize: 13.5,
  fontWeight: depth === 0 ? 600 : 400,
  color: selected ? ACCENT : depth === 0 ? INK : MUTED,
  cursor: 'pointer',
  overflow: 'hidden',
  textOverflow: 'ellipsis',
  whiteSpace: 'nowrap',
  '&:hover': { color: ACCENT },
  '&:focus-visible': { outline: `2px solid ${ACCENT}`, outlineOffset: -2 }
});

const ALWAYS = () => true;

const nameOf = (node) => `${node.categoryName}${node.status && node.status !== 'ACTIVE' ? ' (Đã ngưng)' : ''}`;

function CategoryRow({ node, depth, selectedId, expanded, onToggle, onPick, canPick }) {
  const hasKids = node.children.length > 0;
  const open = expanded.has(node.categoryId);
  const selected = String(selectedId) === String(node.categoryId);
  // Không chọn được (vd danh mục cha trong form sản phẩm): bấm tên thì xổ / thu danh mục con thay vì chọn
  const pickable = canPick(node);
  return (
    <Box component="li" sx={{ listStyle: 'none' }}>
      <Box
        sx={{
          display: 'flex',
          alignItems: 'center',
          pr: 1,
          bgcolor: selected ? '#ECFEFF' : 'transparent',
          // Rê vào dòng thì nút mũi tên hiện nền nhẹ, để thấy đó là nút riêng (xổ/thu), khác với bấm tên (chọn)
          '&:hover .category-toggle': { bgcolor: '#F1F5F9' }
        }}
      >
        <Box
          component="button"
          type="button"
          title={!pickable ? (hasKids ? 'Chọn một danh mục con' : 'Không chọn được danh mục này') : hasKids ? `Chọn cả nhánh ${node.categoryName}` : undefined}
          aria-current={selected || undefined}
          aria-disabled={!pickable && !hasKids ? true : undefined}
          onClick={() => (pickable ? onPick(node.categoryId) : hasKids && onToggle(node.categoryId))}
          sx={{
            ...rowSx(depth, selected),
            ...(!pickable && !hasKids && { color: '#CBD5E1', cursor: 'default', '&:hover': { color: '#CBD5E1' } })
          }}
        >
          {nameOf(node)}
        </Box>
        {hasKids && (
          <Box
            component="button"
            type="button"
            className="category-toggle"
            aria-label={`${open ? 'Thu gọn' : 'Xem'} danh mục con của ${node.categoryName}`}
            aria-expanded={open}
            onClick={() => onToggle(node.categoryId)}
            sx={{
              width: 30,
              height: 30,
              p: 0,
              border: 0,
              borderRadius: 1,
              bgcolor: 'transparent',
              color: MUTED,
              cursor: 'pointer',
              display: 'grid',
              placeItems: 'center',
              flexShrink: 0,
              '&:hover': { color: INK, bgcolor: '#F1F5F9' },
              '&:focus-visible': { outline: `2px solid ${ACCENT}` }
            }}
          >
            <DownOutlined style={{ fontSize: 11, transform: open ? 'rotate(180deg)' : 'none', transition: 'transform .2s' }} />
          </Box>
        )}
      </Box>
      {hasKids && open && (
        <Box component="ul" sx={{ m: 0, p: 0 }}>
          {node.children.map((child) => (
            <CategoryRow
              key={child.categoryId}
              node={child}
              depth={depth + 1}
              selectedId={selectedId}
              expanded={expanded}
              onToggle={onToggle}
              onPick={onPick}
              canPick={canPick}
            />
          ))}
        </Box>
      )}
    </Box>
  );
}

CategoryRow.propTypes = {
  node: PropTypes.object.isRequired,
  depth: PropTypes.number.isRequired,
  selectedId: PropTypes.oneOfType([PropTypes.string, PropTypes.number]),
  expanded: PropTypes.instanceOf(Set).isRequired,
  onToggle: PropTypes.func.isRequired,
  onPick: PropTypes.func.isRequired,
  canPick: PropTypes.func.isRequired
};

export default function CategoryTreeSelect({
  categories,
  value,
  onChange,
  allLabel = 'Tất cả danh mục',
  ariaLabel = 'Lọc theo danh mục',
  disabled,
  height = 40,
  clearable = false,
  showAll = true,
  canPick = ALWAYS,
  sx
}) {
  const tree = useMemo(() => categoryTree(categories || []), [categories]);
  const anchor = useRef(null);
  const [open, setOpen] = useState(false);
  const [expanded, setExpanded] = useState(() => new Set());
  const path = useMemo(() => (value ? pathTo(tree, value) : []), [tree, value]);
  // Đường dẫn đầy đủ "Giày › Giày nam › Giày Da Nam" chỉ dùng cho tooltip (title) và aria-label;
  // trên ô chỉ hiện tên danh mục đang chọn, chỉ khi có danh mục khác trùng tên mới hiện thêm tên cha trực tiếp, vd "Nữ › Áo"
  const label = path.length ? path.map((n) => n.categoryName).join(' › ') : allLabel;
  const current = path.length ? path[path.length - 1] : null;
  const allNodes = useMemo(() => flatten(tree), [tree]);
  const duplicated = current ? allNodes.filter((n) => nameKey(n.categoryName) === nameKey(current.categoryName)).length >= 2 : false;
  const parentName = duplicated && path.length > 1 ? path[path.length - 2].categoryName : '';

  // Mở ô: chỉ xổ đúng các cha của mục đang chọn (thay hẳn trạng thái cũ); chưa chọn gì thì thu gọn hết
  const show = () => {
    setExpanded(new Set(path.slice(0, -1).map((n) => n.categoryId)));
    setOpen(true);
  };
  // Accordion: thu thì thu cả con cháu; mở thì thu các nhánh anh em cùng cấp (kèm con cháu của chúng)
  const toggle = (id) =>
    setExpanded((prev) => {
      const next = new Set(prev);
      const node = allNodes.find((n) => String(n.categoryId) === String(id));
      if (next.has(id)) {
        next.delete(id);
        descendantIds(node).forEach((d) => next.delete(d));
      } else {
        next.add(id);
        siblingsOf(tree, id).forEach((s) => {
          next.delete(s.categoryId);
          descendantIds(s).forEach((d) => next.delete(d));
        });
      }
      return next;
    });
  // Popover mở xong thì cuộn mục đang chọn vào vùng nhìn thấy
  const revealSelected = (paper) => paper?.querySelector('[aria-current="true"]')?.scrollIntoView({ block: 'nearest' });
  const pick = (id) => {
    onChange(id === '' ? '' : String(id));
    setOpen(false);
  };
  // clearable: đã chọn thì hiện nút ✕ trước mũi tên để bỏ lọc nhanh (không mở popover)
  const showClear = clearable && Boolean(value) && !disabled;

  const field = (
      <Box
        ref={anchor}
        component="button"
        type="button"
        disabled={disabled}
        aria-haspopup="true"
        aria-expanded={open}
        aria-label={`${ariaLabel}: ${label}`}
        title={label}
        onClick={() => (open ? setOpen(false) : show())}
        sx={{
          display: 'flex',
          alignItems: 'center',
          gap: 1,
          height,
          minWidth: 180,
          px: 1.75,
          border: '1px solid',
          borderColor: open ? ACCENT : '#CBD5E1',
          borderRadius: 2,
          bgcolor: '#FFFFFF',
          font: 'inherit',
          fontSize: 13.5,
          color: value ? INK : showAll ? '#334155' : '#94A3B8',
          textAlign: 'left',
          cursor: 'pointer',
          '&:hover': { borderColor: ACCENT },
          '&:focus-visible': { outline: 'none', borderColor: ACCENT, boxShadow: `0 0 0 1px ${ACCENT}` },
          '&:disabled': { cursor: 'default', opacity: 0.6 },
          ...sx,
          // Chừa chỗ cho nút ✕ (nằm đè lên ô, ngay trước mũi tên)
          ...(showClear ? { pr: 5.5 } : {})
        }}
      >
        {current ? (
          // Tràn chữ thì cắt tên cha trước (flexShrink cao), tên danh mục đang chọn giữ lại tối đa
          <Box component="span" sx={{ flex: 1, minWidth: 0, display: 'flex', alignItems: 'baseline', overflow: 'hidden', whiteSpace: 'nowrap' }}>
            {parentName && (
              <Box
                component="span"
                sx={{ flexShrink: 1, minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', color: MUTED, fontWeight: 400, mr: 0.5 }}
              >
                {parentName} ›
              </Box>
            )}
            <Box component="span" sx={{ flexShrink: 0, maxWidth: '100%', overflow: 'hidden', textOverflow: 'ellipsis', color: INK }}>
              {nameOf(current)}
            </Box>
          </Box>
        ) : (
          <Box component="span" sx={{ flex: 1, minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
            {label}
          </Box>
        )}
        <DownOutlined style={{ fontSize: 11, color: MUTED, transform: open ? 'rotate(180deg)' : 'none', transition: 'transform .2s' }} />
      </Box>
  );

  return (
    <>
      {clearable ? (
        // Nút ✕ là nút riêng đặt cạnh (không lồng button trong button), định vị đè lên góc phải của ô
        <Box sx={{ position: 'relative', display: 'flex', minWidth: 0, width: sx?.width }}>
          {field}
          {showClear && (
            <Box
              component="button"
              type="button"
              aria-label="Bỏ lọc danh mục"
              title="Bỏ lọc danh mục"
              onClick={(event) => {
                event.stopPropagation();
                onChange('');
              }}
              sx={{
                position: 'absolute',
                right: 30,
                top: '50%',
                transform: 'translateY(-50%)',
                width: 22,
                height: 22,
                p: 0,
                border: 0,
                borderRadius: 1,
                bgcolor: 'transparent',
                color: MUTED,
                cursor: 'pointer',
                display: 'grid',
                placeItems: 'center',
                '&:hover': { color: INK, bgcolor: '#F1F5F9' },
                '&:focus-visible': { outline: `2px solid ${ACCENT}` }
              }}
            >
              <CloseOutlined style={{ fontSize: 10 }} />
            </Box>
          )}
        </Box>
      ) : (
        field
      )}

      <Popover
        open={open}
        anchorEl={anchor.current}
        onClose={() => setOpen(false)}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
        transformOrigin={{ vertical: 'top', horizontal: 'left' }}
        slotProps={{
          transition: { onEntered: revealSelected },
          paper: {
            sx: {
              mt: 0.75,
              width: Math.max(280, anchor.current?.offsetWidth || 0),
              maxWidth: 'calc(100vw - 32px)',
              maxHeight: 'min(440px, 60vh)',
              overflowY: 'auto',
              py: 0.75,
              borderRadius: 2,
              border: '1px solid #E2E8F0',
              boxShadow: '0 12px 32px rgba(15,23,42,.12)'
            }
          }
        }}
      >
        {showAll && (
        <Box sx={{ display: 'flex', pr: 1, bgcolor: !value ? '#ECFEFF' : 'transparent' }}>
          <Box
            component="button"
            type="button"
            aria-current={!value || undefined}
            onClick={() => pick('')}
            sx={{ ...rowSx(0, !value), fontWeight: 400, color: !value ? ACCENT : INK }}
          >
            {allLabel}
          </Box>
        </Box>
        )}
        <Box component="ul" sx={{ m: 0, p: 0 }}>
          {tree.map((node) => (
            <CategoryRow
              key={node.categoryId}
              node={node}
              depth={0}
              selectedId={value}
              expanded={expanded}
              onToggle={toggle}
              onPick={pick}
              canPick={canPick}
            />
          ))}
        </Box>
        {!tree.length && <Box sx={{ px: 2, py: 1.25, fontSize: 13, color: MUTED }}>Chưa có danh mục.</Box>}
      </Popover>
    </>
  );
}

CategoryTreeSelect.propTypes = {
  categories: PropTypes.array,
  value: PropTypes.oneOfType([PropTypes.string, PropTypes.number]),
  onChange: PropTypes.func.isRequired,
  allLabel: PropTypes.string,
  ariaLabel: PropTypes.string,
  disabled: PropTypes.bool,
  height: PropTypes.number,
  // true: đã chọn danh mục thì có nút ✕ để bỏ chọn (mặc định false, các màn khác không đổi)
  clearable: PropTypes.bool,
  // false: ẩn dòng "Tất cả" trong danh sách (dùng trong form; allLabel khi đó là chữ gợi ý lúc chưa chọn)
  showAll: PropTypes.bool,
  // (category) => bool: danh mục nào được chọn (mặc định mọi danh mục); không chọn được mà có con thì bấm tên = xổ
  canPick: PropTypes.func,
  sx: PropTypes.object
};
