import { Alert, Box, Button, Dialog, DialogActions, DialogContent, DialogTitle, Stack, Typography } from '@mui/material';
import { SwapOutlined, WarningOutlined } from '@ant-design/icons';

import { C, outlineButtonSx } from '../../shippingaddress/theme';

/** Hộp thoại xác nhận ngưng / kích hoạt danh mục, kèm các ràng buộc (danh mục con, danh mục cha, sản phẩm). */
export default function CategoryStatusDialog({
  statusDialog,
  setStatusDialog,
  changingStatus,
  handleChangeStatus,
  isDeactivating,
  blockedByChildren,
  activeChildrenCount,
  affectedProductCount,
  statusDirectCount,
  isParentInactive,
  statusParent,
  cannotConfirmStatus,
  openTransferDialog
}) {
  return (
    <Dialog
      open={Boolean(statusDialog)}
      onClose={() => {
        if (!changingStatus) {
          setStatusDialog(null);
        }
      }}
      fullWidth
      maxWidth="xs"
      PaperProps={{ sx: { borderRadius: 3.5, p: 1 } }}
    >
      <DialogTitle sx={{ fontWeight: 800, color: '#0F172A', fontSize: 18 }}>
        Xác nhận đổi trạng thái
      </DialogTitle>

      <DialogContent>
        {statusDialog && (
          <Stack spacing={2} sx={{ mt: 0.5 }}>
            {statusDialog.error && (
              <Alert severity="error" sx={{ borderRadius: 2.5 }}>
                {statusDialog.error}
              </Alert>
            )}

            <Typography sx={{ fontSize: 14, color: C.text, lineHeight: 1.6 }}>
              Bạn có chắc chắn muốn <strong>{isDeactivating ? 'ngưng hoạt động' : 'kích hoạt'}</strong> danh mục{' '}
              <strong>{statusDialog.categoryName}</strong>?
            </Typography>

            {/* Chặn: còn danh mục con đang hoạt động (backend cũng chặn - 409 CATEGORY_HAS_ACTIVE_CHILDREN) */}
            {blockedByChildren && (
              <Box sx={{ bgcolor: '#FEF2F2', border: '1.5px solid #FCA5A5', borderRadius: 2.5, p: 2 }}>
                <Typography sx={{ fontSize: 13, color: '#991B1B', fontWeight: 700, display: 'flex', alignItems: 'center', gap: 0.75 }}>
                  <WarningOutlined style={{ color: '#DC2626' }} /> Chưa thể ngưng hoạt động
                </Typography>
                <Typography sx={{ fontSize: 12.5, color: '#B91C1C', mt: 0.5, lineHeight: 1.6 }}>
                  Danh mục này còn <strong>{activeChildrenCount} danh mục con</strong> đang hoạt động. Hãy ngưng các danh
                  mục con trước.
                </Typography>
              </Box>
            )}

            {/* Ngưng danh mục đang có sản phẩm: sản phẩm bị ẩn khỏi gian hàng Online */}
            {isDeactivating && !blockedByChildren && affectedProductCount > 0 && (
              <Box sx={{ bgcolor: '#FFFBEB', border: '1.5px solid #FCD34D', borderRadius: 2.5, p: 2 }}>
                <Typography sx={{ fontSize: 13, color: '#92400E', fontWeight: 700, display: 'flex', alignItems: 'center', gap: 0.75 }}>
                  <WarningOutlined style={{ color: '#D97706' }} /> Ảnh hưởng đến bán hàng
                </Typography>
                <Typography sx={{ fontSize: 12.5, color: '#78350F', mt: 0.5, lineHeight: 1.6 }}>
                  Danh mục này đang có <strong>{affectedProductCount} sản phẩm</strong>. Khi ngưng hoạt động:
                </Typography>
                <Box component="ul" sx={{ m: 0, mt: 0.5, pl: 2.5, fontSize: 12.5, color: '#78350F', lineHeight: 1.6 }}>
                  <li>
                    Các sản phẩm này sẽ <strong>bị ẩn khỏi gian hàng Online</strong> ngay lập tức.
                  </li>
                  <li>Không chọn được danh mục này khi thêm sản phẩm hoặc chuyển sản phẩm sang.</li>
                  <li>Sản phẩm không bị xóa; kích hoạt lại danh mục thì hiện lại như cũ.</li>
                </Box>
                {statusDirectCount > 0 && (
                  <Button
                    size="small"
                    color="inherit"
                    startIcon={<SwapOutlined />}
                    disabled={changingStatus}
                    onClick={() => {
                      const selected = statusDialog;
                      setStatusDialog(null);
                      openTransferDialog(selected, { allowOutsideBranch: true });
                    }}
                    sx={{ mt: 1, px: 1, fontSize: 12.5, fontWeight: 700, color: '#B45309', textTransform: 'none' }}
                  >
                    Chuyển {statusDirectCount} sản phẩm sang danh mục khác trước
                  </Button>
                )}
              </Box>
            )}

            {/* Ngưng danh mục chưa có sản phẩm */}
            {isDeactivating && !blockedByChildren && affectedProductCount === 0 && (
              <Box sx={{ bgcolor: '#FFFDE7', border: '1.5px solid #FDE047', borderRadius: 2.5, p: 2 }}>
                <Typography sx={{ fontSize: 12.5, color: '#713F12', lineHeight: 1.6 }}>
                  Danh mục này chưa có sản phẩm. Khi ngưng, danh mục sẽ không còn hiện trong các ô chọn danh mục.
                </Typography>
              </Box>
            )}

            {/* Chặn: danh mục cha đang ngưng (backend cũng chặn - 409 PARENT_CATEGORY_INACTIVE) */}
            {isParentInactive && (
              <Box sx={{ bgcolor: '#FEF2F2', border: '1.5px solid #FCA5A5', borderRadius: 2.5, p: 2 }}>
                <Typography sx={{ fontSize: 13, color: '#991B1B', fontWeight: 700, display: 'flex', alignItems: 'center', gap: 0.75 }}>
                  <WarningOutlined style={{ color: '#DC2626' }} /> Chưa thể kích hoạt
                </Typography>
                <Typography sx={{ fontSize: 12.5, color: '#B91C1C', mt: 0.5, lineHeight: 1.6 }}>
                  Danh mục cha <strong>"{statusParent?.categoryName}"</strong> đang ngưng hoạt động. Hãy kích hoạt danh
                  mục cha trước.
                </Typography>
              </Box>
            )}

            {/* Kích hoạt hợp lệ */}
            {!isDeactivating && !isParentInactive && (
              <Box sx={{ bgcolor: '#F0FDF4', border: '1.5px solid #BBF7D0', borderRadius: 2.5, p: 2 }}>
                <Typography sx={{ fontSize: 12.5, color: '#166534', lineHeight: 1.6 }}>
                  {affectedProductCount > 0
                    ? `${affectedProductCount} sản phẩm của danh mục sẽ hiện lại trên gian hàng Online và danh mục chọn được khi thêm sản phẩm.`
                    : 'Danh mục sẽ hoạt động trở lại và chọn được khi thêm sản phẩm.'}
                </Typography>
              </Box>
            )}
          </Stack>
        )}
      </DialogContent>

      <DialogActions sx={{ px: 3, pb: 2, gap: 1 }}>
        <Button
          disabled={changingStatus}
          onClick={() => setStatusDialog(null)}
          sx={outlineButtonSx}
        >
          {cannotConfirmStatus ? 'Đóng' : 'Hủy'}
        </Button>

        <Button
          disabled={changingStatus || cannotConfirmStatus}
          onClick={handleChangeStatus}
          sx={{
            ...outlineButtonSx,
            border: 'none',
            bgcolor: isDeactivating ? '#FEF3C7' : C.cyan,
            color: isDeactivating ? '#92400E' : '#0F172A',
            fontWeight: 800,
            '&:hover': {
              bgcolor: isDeactivating ? '#FDE68A' : C.cyanHover
            },
            '&.Mui-disabled': { bgcolor: '#F1F5F9', color: '#94A3B8' }
          }}
        >
          {changingStatus ? 'Đang xử lý...' : isDeactivating ? 'Ngưng hoạt động' : 'Kích hoạt'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
