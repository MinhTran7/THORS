import { useMemo, useRef, useState } from 'react';
import PropTypes from 'prop-types';
import { Box, ButtonBase, Popover, Typography } from '@mui/material';
import { CheckOutlined, DownOutlined } from '@ant-design/icons';

/**
 * Ô chọn danh mục dạng cây xổ xuống (giống ô danh mục ở thanh tìm kiếm của khách):
 * bấm mũi tên / tên danh mục cha để mở danh mục con. Sản phẩm chỉ gắn vào danh mục cuối,
 * nên chỉ danh mục không còn danh mục con mới chọn được.
 * categories: danh sách phẳng các danh mục đang hoạt động (categoryId, categoryName, parentId).
 */
const byName = (a, b) => (a.categoryName || '').localeCompare(b.categoryName || '', 'vi');

/**
 * Dựng cây danh mục từ danh sách phẳng (theo parentId), sắp theo tên ở mọi cấp.
 *
 * @param categories danh sách danh mục
 * @returns các danh mục gốc, mỗi cái có children
 */
function buildTree(categories) {
  const ids = new Set(categories.map((c) => c.categoryId));
  const nodes = new Map(categories.map((c) => [c.categoryId, { ...c, children: [] }]));
  const roots = [];
  nodes.forEach((node) => {
    if (node.parentId && ids.has(node.parentId) && node.parentId !== node.categoryId) nodes.get(node.parentId).children.push(node);
    else roots.push(node);
  });
  /** Sắp một cấp theo tên rồi sắp tiếp các cấp con. */
  const sort = (list) => {
    list.sort(byName);
    list.forEach((n) => sort(n.children));
    return list;
  };
  return sort(roots);
}

// Đường đi từ gốc tới danh mục id (danh sách node)
function pathTo(nodes, id, trail = []) {
  for (const n of nodes) {
    const next = [...trail, n];
    if (String(n.categoryId) === String(id)) return next;
    const found = pathTo(n.children, id, next);
    if (found.length) return found;
  }
  return [];
}

/**
 * Một dòng trong cây danh mục: nút mở / đóng nhánh con, bấm vào tên để chọn.
 * Chỉ danh mục không còn danh mục con mới chọn được.
 */
function Row({ node, depth, value, expanded, onToggle, onPick }) {
  const hasKids = node.children.length > 0;
  const open = expanded.has(node.categoryId);
  const selected = String(value) === String(node.categoryId);
  return (
    <Box component="li" sx={{ listStyle: 'none' }}>
      <ButtonBase
        onClick={() => (hasKids ? onToggle(node.categoryId) : onPick(node.categoryId))}
        aria-expanded={hasKids ? open : undefined}
        aria-current={selected || undefined}
        sx={{
          width: '100%',
          justifyContent: 'flex-start',
          gap: 1,
          py: 0.9,
          pl: 2 + depth * 2.5,
          pr: 1.5,
          fontSize: 14,
          fontWeight: depth === 0 ? 600 : 400,
          color: selected ? 'primary.main' : depth === 0 ? 'text.primary' : 'text.secondary',
          bgcolor: selected ? 'action.selected' : 'transparent',
          '&:hover': { bgcolor: 'action.hover', color: 'primary.main' }
        }}
      >
        <Box component="span" sx={{ flex: 1, minWidth: 0, textAlign: 'left', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
          {node.categoryName}
        </Box>
        {hasKids && (
          <Box component="span" sx={{ display: 'flex', color: 'text.secondary', transform: open ? 'rotate(180deg)' : 'none', transition: 'transform .2s' }}>
            <DownOutlined style={{ fontSize: 11 }} />
          </Box>
        )}
        {selected && <CheckOutlined style={{ fontSize: 12 }} />}
      </ButtonBase>
      {hasKids && open && (
        <Box component="ul" sx={{ m: 0, p: 0 }}>
          {node.children.map((child) => (
            <Row key={child.categoryId} node={child} depth={depth + 1} value={value} expanded={expanded} onToggle={onToggle} onPick={onPick} />
          ))}
        </Box>
      )}
    </Box>
  );
}

Row.propTypes = {
  node: PropTypes.object.isRequired,
  depth: PropTypes.number.isRequired,
  value: PropTypes.oneOfType([PropTypes.string, PropTypes.number]),
  expanded: PropTypes.instanceOf(Set).isRequired,
  onToggle: PropTypes.func.isRequired,
  onPick: PropTypes.func.isRequired
};

/**
 * Ô CHỌN DANH MỤC dạng cây: ô hiện đường dẫn danh mục đang chọn (vd Áo › Áo thun), bấm vào mở cây để chọn.
 *
 * @param categories danh sách danh mục
 * @param value      id danh mục đang chọn
 * @param onChange   gọi khi chọn danh mục khác (id dạng chuỗi)
 * @param disabled   khóa ô
 * @param error      câu lỗi hiện dưới ô
 * @param label      nhãn ô
 */
export default function CategoryTreeSelect({ categories, value, onChange, disabled, error, label = 'Danh mục' }) {
  const tree = useMemo(() => buildTree(categories), [categories]);
  const anchor = useRef(null);
  const [open, setOpen] = useState(false);
  const [expanded, setExpanded] = useState(() => new Set());
  const path = value ? pathTo(tree, value) : [];
  const text = path.map((n) => n.categoryName).join(' › ');

  // Mở bảng: tự xổ các danh mục cha của mục đang chọn
  const show = () => {
    if (path.length > 1) setExpanded((prev) => new Set([...prev, ...path.slice(0, -1).map((n) => n.categoryId)]));
    setOpen(true);
  };
  /** Mở / đóng nhánh con của một danh mục. */
  const toggle = (id) =>
    setExpanded((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  /** Chọn một danh mục và đóng cây. */
  const pick = (id) => {
    onChange(String(id));
    setOpen(false);
  };

  return (
    <>
      <ButtonBase
        ref={anchor}
        disabled={disabled}
        onClick={show}
        aria-haspopup="true"
        aria-expanded={open}
        aria-label={`${label}: ${text || 'chưa chọn'}`}
        sx={{
          width: '100%',
          height: 40,
          px: 1.75,
          gap: 1,
          justifyContent: 'space-between',
          border: '1px solid',
          borderColor: error ? 'error.main' : open ? 'primary.main' : 'divider',
          borderRadius: 1,
          bgcolor: disabled ? 'action.disabledBackground' : 'background.paper',
          fontSize: 14,
          '&:hover': { borderColor: error ? 'error.main' : 'text.primary' }
        }}
      >
        <Typography
          component="span"
          sx={{ fontSize: 14, color: text ? 'text.primary' : 'text.secondary', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}
        >
          {text || 'Chọn danh mục'}
        </Typography>
        <Box component="span" sx={{ display: 'flex', color: 'text.secondary', transform: open ? 'rotate(180deg)' : 'none', transition: 'transform .2s' }}>
          <DownOutlined style={{ fontSize: 12 }} />
        </Box>
      </ButtonBase>
      <Popover
        open={open}
        anchorEl={anchor.current}
        onClose={() => setOpen(false)}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
        transformOrigin={{ vertical: 'top', horizontal: 'left' }}
        slotProps={{
          paper: {
            sx: {
              mt: 0.75,
              width: Math.max(anchor.current?.offsetWidth || 0, 300),
              maxHeight: 'min(420px, 60vh)',
              py: 0.5,
              borderRadius: 2
            }
          }
        }}
      >
        {tree.length === 0 ? (
          <Typography sx={{ px: 2, py: 1.5, fontSize: 14, color: 'text.secondary' }}>Chưa có danh mục hoạt động nào.</Typography>
        ) : (
          <Box component="ul" sx={{ m: 0, p: 0 }}>
            {tree.map((node) => (
              <Row key={node.categoryId} node={node} depth={0} value={value} expanded={expanded} onToggle={toggle} onPick={pick} />
            ))}
          </Box>
        )}
      </Popover>
    </>
  );
}

CategoryTreeSelect.propTypes = {
  categories: PropTypes.array.isRequired,
  value: PropTypes.oneOfType([PropTypes.string, PropTypes.number]),
  onChange: PropTypes.func.isRequired,
  disabled: PropTypes.bool,
  error: PropTypes.bool,
  label: PropTypes.string
};
