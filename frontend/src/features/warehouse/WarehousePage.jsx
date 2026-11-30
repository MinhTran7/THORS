import { Navigate, Outlet } from 'react-router-dom';
import { Box, GlobalStyles } from '@mui/material';
import { WarehouseProvider } from './WarehouseContext';
import InventoryPage from './InventoryPage';
import DocumentsPage from './DocumentsPage';
import LocationsPage from './LocationsPage';
import SuppliersPage from './SuppliersPage';
import OrdersPage from './OrdersPage';
import CountsPage from './CountsPage';
import ReportPage from './ReportPage';
import DefectsPage from './DefectsPage';
// Nút dạng chữ ở chân hộp thoại kho (Sửa nháp, Hủy phiếu, Từ chối, Sao chép…) được tô nền theo màu riêng
// cho nổi bật như nút Xác nhận. Chỉ áp dụng khi đang ở các trang kho.
const tint = (bg, color, hover) => ({
  backgroundColor: bg,
  color,
  fontWeight: 700,
  paddingLeft: 16,
  paddingRight: 16,
  '&:hover': { backgroundColor: hover }
});
const dialogButtons = {
  '.MuiDialogActions-root .MuiButton-text:not(.Mui-disabled)': {
    // MUI 9 chỉ còn class MuiButton-color* (không còn MuiButton-textPrimary…)
    '&.MuiButton-colorPrimary': tint('#D4F7FB', '#0E3A41', '#A8F1F8'),
    '&.MuiButton-colorError': tint('#FDE2E1', '#B3261E', '#F9C4C0'),
    '&.MuiButton-colorWarning': tint('#FFEFD2', '#8A5300', '#FFDFA3'),
    '&.MuiButton-colorSuccess': tint('#DDF5E3', '#1E6B34', '#BFEACB'),
    '&.MuiButton-colorInherit, &.MuiButton-colorSecondary': tint('#EEF0F2', '#2B2F33', '#DDE1E5')
  }
};
// Warehouse notices are shown in the shared notification bell in the header, not on this page.
function Content() {
  return (
    <Box>
      <GlobalStyles styles={dialogButtons} />
      <Outlet />
    </Box>
  );
}
export default function WarehousePage() {
  return (
    <WarehouseProvider>
      <Content />
    </WarehouseProvider>
  );
}
export const warehouseRoutes = [
  { path: 'inventory', element: <InventoryPage /> },
  { path: 'orders', element: <OrdersPage /> },
  { path: 'receipts', element: <DocumentsPage key="receipts" type="RECEIPT" /> },
  { path: 'returns', element: <DocumentsPage key="returns" type="SUPPLIER_RETURN" /> },
  { path: 'counts', element: <CountsPage /> },
  { path: 'report', element: <ReportPage /> },
  // Bố cục kho nay là nút "Sửa bố cục kho" trong trang Vị trí kho; giữ đường dẫn cũ cho link/thông báo cũ.
  { path: 'layout', element: <Navigate to="/warehouse/locations" replace /> },
  { path: 'locations', element: <LocationsPage /> },
  { path: 'suppliers', element: <SuppliersPage /> },
  // Hiện trong menu Bán hàng → Xử lý hàng lỗi (layouts/navigation.jsx)
  { path: 'defects', element: <DefectsPage /> }
];
