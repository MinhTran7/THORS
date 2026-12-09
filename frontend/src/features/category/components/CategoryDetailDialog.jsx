import { Box, Button, Dialog, DialogActions, DialogContent, DialogTitle, Stack, Typography } from '@mui/material';

import { targetGroupLabel } from 'services/categoryService';
import { C, outlineButtonSx, primaryButtonSx } from '../../shippingaddress/theme';
import { badgeSx } from '../constants';
import TargetBadge from './TargetBadge';

/** Hộp thoại xem chi tiết danh mục (bấm vào dòng trong bảng). */
export default function CategoryDetailDialog({
  viewCategory,
  setViewCategory,
  childrenOf,
  pathNameOf,
  getProductCount,
  openEditDialog
}) {
  return (
    <Dialog
      open={Boolean(viewCategory)}
      onClose={() => setViewCategory(null)}
      fullWidth
      maxWidth="sm"
      PaperProps={{ sx: { borderRadius: 3.5, p: 1 } }}
    >
      <DialogTitle sx={{ fontWeight: 800, color: '#0F172A', fontSize: 18 }}>
        Chi tiết danh mục
      </DialogTitle>

      <DialogContent>
        {viewCategory && (
          <Stack spacing={2.5} sx={{ mt: 1 }}>
            <Box>
              <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 700, letterSpacing: 0.5 }}>
                TÊN DANH MỤC
              </Typography>
              <Typography sx={{ fontWeight: 800, color: '#0F172A', fontSize: 16, mt: 0.5 }}>
                {viewCategory.categoryName}
              </Typography>
            </Box>

            <Box>
              <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 700, letterSpacing: 0.5 }}>
                MÔ TẢ
              </Typography>
              <Typography sx={{ fontSize: 14, color: '#334155', mt: 0.5, lineHeight: 1.6 }}>
                {viewCategory.description || 'Chưa có mô tả'}
              </Typography>
            </Box>

            <Box sx={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 2 }}>
              <Box>
                <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 700, letterSpacing: 0.5 }}>
                  DANH MỤC CHA
                </Typography>
                <Typography sx={{ fontSize: 14, color: '#334155', mt: 0.5, fontWeight: 600 }}>
                  {viewCategory.parentId ? pathNameOf(viewCategory.parentId) || viewCategory.parentName : 'Danh mục gốc'}
                </Typography>
              </Box>
              <Box>
                <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 700, letterSpacing: 0.5, mb: 0.75 }}>
                  ĐỐI TƯỢNG
                </Typography>
                <TargetBadge value={viewCategory.targetGroup} />
              </Box>
            </Box>

            {(childrenOf.get(viewCategory.categoryId) || []).length > 0 && (
              <Box>
                <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 700, letterSpacing: 0.5, mb: 0.75 }}>
                  DANH MỤC CON
                </Typography>
                <Box sx={{ display: 'flex', flexWrap: 'wrap', gap: 1 }}>
                  {childrenOf.get(viewCategory.categoryId).map((child) => (
                    <Box
                      key={child.categoryId}
                      sx={badgeSx(
                        child.status === 'ACTIVE' ? '#F8FAFC' : '#F1F5F9',
                        child.status === 'ACTIVE' ? '#0F172A' : '#94A3B8',
                        C.border
                      )}
                    >
                      {child.categoryName}
                      {child.targetGroup ? ` · ${targetGroupLabel(child.targetGroup)}` : ''}
                      {child.status !== 'ACTIVE' ? ' (Đã ngưng)' : ''}
                    </Box>
                  ))}
                </Box>
              </Box>
            )}

            <Box>
              <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 700, letterSpacing: 0.5 }}>
                SỐ LƯỢNG SẢN PHẨM THUỘC DANH MỤC
              </Typography>
              <Typography sx={{ fontSize: 15, fontWeight: 800, color: '#0F172A', mt: 0.5 }}>
                {getProductCount(viewCategory.categoryId) ?? '—'} sản phẩm
              </Typography>
            </Box>

            <Box>
              <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 700, letterSpacing: 0.5, mb: 0.75 }}>
                TRẠNG THÁI
              </Typography>
              <Box
                sx={
                  viewCategory.status === 'ACTIVE'
                    ? badgeSx('#F0FDF4', '#166534', '#BBF7D0')
                    : badgeSx('#F1F5F9', '#475569', '#E2E8F0')
                }
              >
                {viewCategory.status === 'ACTIVE' ? 'Đang hoạt động' : 'Đã ngưng hoạt động'}
              </Box>
            </Box>
          </Stack>
        )}
      </DialogContent>

      <DialogActions sx={{ px: 3, pb: 2, gap: 1 }}>
        <Button
          onClick={() => setViewCategory(null)}
          sx={outlineButtonSx}
        >
          Đóng
        </Button>

        <Button
          onClick={() => {
            const selected = viewCategory;
            setViewCategory(null);
            openEditDialog(selected);
          }}
          sx={primaryButtonSx}
        >
          Chỉnh sửa danh mục
        </Button>
      </DialogActions>
    </Dialog>
  );
}
