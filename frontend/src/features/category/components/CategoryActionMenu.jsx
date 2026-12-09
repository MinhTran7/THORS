import { Menu, MenuItem } from '@mui/material';
import { CheckCircleOutlined, FolderAddOutlined, StopOutlined, SwapOutlined } from '@ant-design/icons';

import { C } from '../../shippingaddress/theme';

/** Menu "⋯" của một dòng: thêm danh mục con, chuyển sản phẩm, ngưng / kích hoạt lại. */
export default function CategoryActionMenu({
  menuAnchor,
  menuCategory,
  closeActionMenu,
  getDirectProductCount,
  openCreateDialog,
  openTransferDialog,
  openStatusDialog
}) {
  return (
    <Menu
      anchorEl={menuAnchor}
      open={Boolean(menuAnchor)}
      onClose={closeActionMenu}
      PaperProps={{
        sx: { borderRadius: 3, boxShadow: '0 4px 16px rgba(0,0,0,0.08)', p: 0.5 }
      }}
    >
      {/* Xem chi tiết / Chỉnh sửa đã có nút ở cột Thao tác; Ngưng / Kích hoạt nằm cuối menu (cột Trạng thái chỉ để xem) */}
      {menuCategory && menuCategory.status === 'ACTIVE' && (
        <MenuItem
          onClick={() => {
            const selected = menuCategory;
            closeActionMenu();
            openCreateDialog(selected);
          }}
          sx={{ fontSize: 13.5, fontWeight: 600, py: 1, borderRadius: 1.5 }}
        >
          <FolderAddOutlined style={{ marginRight: 10, color: C.muted }} />
          Thêm danh mục con
        </MenuItem>
      )}

      {menuCategory && menuCategory.childCount > 0 && (getDirectProductCount(menuCategory.categoryId) || 0) > 0 && (
        <MenuItem
          onClick={() => {
            const selected = menuCategory;
            closeActionMenu();
            openTransferDialog(selected);
          }}
          sx={{ fontSize: 13.5, fontWeight: 600, py: 1, borderRadius: 1.5 }}
        >
          <SwapOutlined style={{ marginRight: 10, color: C.muted }} />
          Chuyển sản phẩm sang danh mục con
        </MenuItem>
      )}

      {/* Ngưng / kích hoạt lại (vẫn qua hộp thoại xác nhận openStatusDialog như công tắc cũ) */}
      {menuCategory && (
        <MenuItem
          onClick={() => {
            const selected = menuCategory;
            closeActionMenu();
            openStatusDialog(selected);
          }}
          sx={{
            fontSize: 13.5,
            fontWeight: 600,
            py: 1,
            borderRadius: 1.5,
            color: menuCategory.status === 'ACTIVE' ? '#B45309' : '#168B70'
          }}
        >
          {menuCategory.status === 'ACTIVE' ? (
            <StopOutlined style={{ marginRight: 10 }} />
          ) : (
            <CheckCircleOutlined style={{ marginRight: 10 }} />
          )}
          {menuCategory.status === 'ACTIVE' ? 'Ngưng hoạt động' : 'Kích hoạt lại'}
        </MenuItem>
      )}
    </Menu>
  );
}
