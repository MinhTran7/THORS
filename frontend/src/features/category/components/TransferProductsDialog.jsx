import { Alert, Box, Button, Checkbox, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, Stack, Typography } from '@mui/material';

import CategoryTreeSelect from 'components/CategoryTreeSelect';
import { C, outlineButtonSx } from '../../shippingaddress/theme';
import { badgeSx } from '../constants';

/** Hộp thoại chuyển sản phẩm gắn trực tiếp sang danh mục lá khác. */
export default function TransferProductsDialog({
  transferDialog,
  setTransferDialog,
  transferring,
  handleTransferProducts,
  toggleTransferProduct,
  toggleAllTransferProducts,
  transferTargets,
  transferTargetIds,
  transferTreeCategories,
  transferIsParent,
  pathNameOf
}) {
  return (
    <Dialog
      open={Boolean(transferDialog)}
      onClose={() => {
        if (!transferring) setTransferDialog(null);
      }}
      fullWidth
      maxWidth="sm"
      PaperProps={{ sx: { borderRadius: 3.5, p: 1 } }}
    >
      <DialogTitle sx={{ fontWeight: 800, color: '#0F172A', fontSize: 18 }}>
        Chuyển sản phẩm sang danh mục khác
      </DialogTitle>

      <DialogContent>
        {transferDialog && (
          <Stack spacing={2.5} sx={{ mt: 1 }}>
            {transferDialog.error && (
              <Alert severity="error" sx={{ borderRadius: 2.5 }}>
                {transferDialog.error}
              </Alert>
            )}

            <Box sx={{ p: 2, borderRadius: 2.5, bgcolor: C.surface, border: `1px solid ${C.border}` }}>
              <Typography sx={{ fontSize: 13, color: C.muted, fontWeight: 600 }}>Danh mục nguồn</Typography>
              <Typography sx={{ fontSize: 15, fontWeight: 800, color: '#0F172A', mt: 0.25 }}>
                {pathNameOf(transferDialog.category.categoryId) || transferDialog.category.categoryName}
              </Typography>
              <Typography sx={{ fontSize: 13, color: '#B45309', fontWeight: 600, mt: 0.5 }}>
                Đang có {transferDialog.loadingProducts ? '...' : transferDialog.products.length} sản phẩm gắn trực tiếp.
              </Typography>
            </Box>

            {/* Bước 1: Tick chọn từng sản phẩm */}
            <Box>
              <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 0.75 }}>
                <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text }}>
                  1. Chọn sản phẩm muốn chuyển{' '}
                  <Box component="span" sx={{ color: C.error }}>
                    *
                  </Box>
                </Typography>
                {transferDialog.products.length > 0 && (
                  <Button
                    size="small"
                    disabled={transferring}
                    onClick={toggleAllTransferProducts}
                    sx={{ fontSize: 12, fontWeight: 700, textTransform: 'none', py: 0.2, px: 1 }}
                  >
                    {transferDialog.selectedProductIds.length === transferDialog.products.length
                      ? 'Bỏ chọn tất cả'
                      : `Chọn tất cả (${transferDialog.products.length})`}
                  </Button>
                )}
              </Stack>

              <Box
                sx={{
                  border: `1px solid ${C.border}`,
                  borderRadius: 2.5,
                  maxHeight: 210,
                  overflowY: 'auto',
                  bgcolor: '#FFFFFF'
                }}
              >
                {transferDialog.loadingProducts ? (
                  <Stack direction="row" spacing={1} sx={{ p: 2.5, justifyContent: 'center', alignItems: 'center' }}>
                    <CircularProgress size={18} sx={{ color: C.cyan }} />
                    <Typography sx={{ fontSize: 13, color: C.muted }}>Đang tải danh sách sản phẩm...</Typography>
                  </Stack>
                ) : transferDialog.products.length === 0 ? (
                  <Typography sx={{ p: 2.5, fontSize: 13, color: C.muted, textAlign: 'center' }}>
                    Không còn sản phẩm nào gắn trực tiếp vào danh mục này.
                  </Typography>
                ) : (
                  transferDialog.products.map((p, idx) => {
                    const checked = transferDialog.selectedProductIds.includes(p.productId);
                    return (
                      <Box
                        key={p.productId}
                        onClick={() => !transferring && toggleTransferProduct(p.productId)}
                        sx={{
                          display: 'flex',
                          alignItems: 'center',
                          gap: 1,
                          px: 1.5,
                          py: 0.85,
                          cursor: transferring ? 'default' : 'pointer',
                          bgcolor: checked ? '#F0FCFE' : 'transparent',
                          borderBottom:
                            idx < transferDialog.products.length - 1 ? `1px solid ${C.borderLight}` : 'none',
                          '&:hover': { bgcolor: checked ? '#E6FAFC' : '#F8FAFC' }
                        }}
                      >
                        <Checkbox size="small" checked={checked} disabled={transferring} sx={{ p: 0.25 }} />
                        <Box sx={{ flex: 1, minWidth: 0 }}>
                          <Typography sx={{ fontSize: 13.5, fontWeight: 600, color: C.text }} noWrap>
                            {p.productName}
                          </Typography>
                          {p.sku && (
                            <Typography sx={{ fontSize: 11.5, color: C.muted }}>SKU: {p.sku}</Typography>
                          )}
                        </Box>
                        <Box
                          component="span"
                          sx={badgeSx(
                            p.status === 'ACTIVE' ? '#E7F6F1' : '#F1F5F9',
                            p.status === 'ACTIVE' ? '#168B70' : '#64748B',
                            p.status === 'ACTIVE' ? '#BBF7D0' : '#E2E8F0'
                          )}
                        >
                          {p.status === 'ACTIVE' ? 'Hoạt động' : 'Đã ẩn'}
                        </Box>
                      </Box>
                    );
                  })
                )}
              </Box>
              <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.5 }}>
                Đã chọn {transferDialog.selectedProductIds.length}/{transferDialog.products.length} sản phẩm.
              </Typography>
            </Box>

            {/* Bước 2: Chọn danh mục nhận */}
            <Box>
              <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text, mb: 0.75 }}>
                2. Danh mục nhận sản phẩm{' '}
                <Box component="span" sx={{ color: C.error }}>
                  *
                </Box>
              </Typography>
              {/* Cây danh mục: chỉ chọn được danh mục lá nhận được (transferTargets), các danh mục cha chỉ để xổ */}
              {transferTargets.length === 0 ? (
                <Typography sx={{ fontSize: 13, color: C.muted, py: 1 }}>
                  {!transferDialog.allowOutsideBranch && transferIsParent
                    ? 'Chưa có danh mục con lá nào đang hoạt động trong nhánh này'
                    : 'Chưa có danh mục lá nào đang hoạt động'}
                </Typography>
              ) : (
                <CategoryTreeSelect
                  categories={transferTreeCategories}
                  value={transferDialog.targetCategoryId}
                  onChange={(id) => setTransferDialog({ ...transferDialog, targetCategoryId: id, error: '' })}
                  disabled={transferring}
                  showAll={false}
                  allLabel="Chọn danh mục con (danh mục lá)"
                  ariaLabel="Danh mục nhận sản phẩm"
                  canPick={(c) => transferTargetIds.has(String(c.categoryId))}
                  height={40}
                  sx={{ width: '100%', minWidth: 0, borderColor: C.border, borderRadius: 2.5, '&:hover': { borderColor: C.cyan } }}
                />
              )}
              <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.75 }}>
                {!transferDialog.allowOutsideBranch && transferIsParent
                  ? 'Chỉ chọn được danh mục con lá đang hoạt động thuộc chính nhánh danh mục này.'
                  : 'Chỉ chọn được danh mục đang hoạt động và không có danh mục con.'}
              </Typography>
            </Box>
          </Stack>
        )}
      </DialogContent>

      <DialogActions sx={{ px: 3, pb: 2, gap: 1 }}>
        <Button disabled={transferring} onClick={() => setTransferDialog(null)} sx={outlineButtonSx}>
          {transferDialog?.products?.length === 0 ? 'Đóng' : 'Hủy'}
        </Button>
        <Button
          disabled={
            transferring ||
            !transferDialog?.targetCategoryId ||
            (transferDialog?.selectedProductIds?.length || 0) === 0
          }
          onClick={handleTransferProducts}
          sx={{
            ...outlineButtonSx,
            border: 'none',
            bgcolor: C.cyan,
            color: '#0F172A',
            fontWeight: 800,
            '&:hover': { bgcolor: C.cyanHover }
          }}
        >
          {transferring
            ? 'Đang chuyển...'
            : `Chuyển ${transferDialog?.selectedProductIds?.length || 0} sản phẩm`}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
