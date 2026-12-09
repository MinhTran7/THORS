import { Alert, Box, Button, Dialog, DialogActions, DialogContent, DialogTitle, ListSubheader, MenuItem, Select, Stack, TextField, Typography } from '@mui/material';

import CategoryTreeSelect from 'components/CategoryTreeSelect';
import { TARGET_GROUPS, targetGroupLabel } from 'services/categoryService';
import { C, outlineButtonSx, primaryButtonSx } from '../../shippingaddress/theme';
import { OTHER_TARGET, inputSx, selectSx } from '../constants';

/** Hộp thoại thêm / sửa danh mục (tên, danh mục cha, đối tượng, mô tả). */
export default function CategoryFormDialog({
  dialog,
  closeDialog,
  handleSubmit,
  form,
  setForm,
  formError,
  saving,
  parentOptions,
  changeHierarchy,
  targetOther,
  setTargetOther,
  customTargets,
  customTargetCount
}) {
  return (
    <Dialog
      open={Boolean(dialog)}
      onClose={closeDialog}
      fullWidth
      maxWidth="sm"
      PaperProps={{ sx: { borderRadius: 3.5, p: 1 } }}
    >
      <Box component="form" onSubmit={handleSubmit}>
        <DialogTitle sx={{ fontWeight: 800, color: '#0F172A', fontSize: 18 }}>
          {dialog?.mode === 'create'
            ? 'Thêm danh mục mới'
            : 'Chỉnh sửa danh mục'}
        </DialogTitle>

        <DialogContent>
          <Stack spacing={2.5} sx={{ mt: 1 }}>
            {formError && (
              <Alert severity="error" sx={{ borderRadius: 2.5, fontSize: 13, fontWeight: 600 }}>
                {formError}
              </Alert>
            )}

            <Box>
              <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text, mb: 0.75 }}>
                Tên danh mục <Box component="span" sx={{ color: C.error }}>*</Box>
              </Typography>
              <TextField
                fullWidth
                size="small"
                required
                placeholder="Nhập tên danh mục (Ví dụ: Áo sơ mi nam, Giày thể thao...)"
                value={form.categoryName}
                slotProps={{
                  htmlInput: {
                    maxLength: 100
                  }
                }}
                onChange={(event) =>
                  setForm({
                    ...form,
                    categoryName: event.target.value
                  })
                }
                sx={inputSx(Boolean(formError && !form.categoryName))}
              />
            </Box>

            <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2 }}>
              <Box sx={{ minWidth: 0 }}>
                <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text, mb: 0.75 }}>
                  Danh mục cha
                </Typography>
                {/* Cây danh mục giống các ô lọc danh mục; dòng đầu "Không có" = danh mục gốc.
                    parentOptions đã bỏ chính nó và con / cháu của nó (tránh vòng lặp) */}
                <CategoryTreeSelect
                  categories={parentOptions}
                  value={form.parentId}
                  onChange={(id) => changeHierarchy({ parentId: id })}
                  allLabel="Không có (danh mục gốc)"
                  ariaLabel="Danh mục cha"
                  height={44}
                  sx={{ width: '100%', minWidth: 0, borderColor: C.border, borderRadius: 2.5, '&:hover': { borderColor: C.cyan } }}
                />
                <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.75, lineHeight: 1.5 }}>
                  Chọn được cả danh mục con, ví dụ &quot;Cao gót&quot; chọn cha là &quot;Giày nữ&quot;.
                </Typography>
              </Box>

              <Box sx={{ minWidth: 0 }}>
                <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text, mb: 0.75 }}>
                  Đối tượng
                </Typography>
                {/* Chọn đối tượng có sẵn / đã lưu, hoặc "Khác…" để nhập tên mới */}
                <Select
                  fullWidth
                  size="small"
                  displayEmpty
                  value={targetOther ? OTHER_TARGET : form.targetGroup}
                  onChange={(event) => {
                    const value = event.target.value;
                    if (value === OTHER_TARGET) {
                      setTargetOther(true);
                      changeHierarchy({ targetGroup: '' });
                    } else {
                      setTargetOther(false);
                      changeHierarchy({ targetGroup: value });
                    }
                  }}
                  renderValue={(value) =>
                    value === OTHER_TARGET ? 'Khác (nhập tên mới)' : targetGroupLabel(value) || 'Không áp dụng'
                  }
                  // Nhiều đối tượng đã lưu thì danh sách cuộn trong khung
                  MenuProps={{ slotProps: { paper: { sx: { maxHeight: 340 } } } }}
                  sx={selectSx}
                >
                  <MenuItem value="">Không áp dụng</MenuItem>
                  {TARGET_GROUPS.map((item) => (
                    <MenuItem key={item.value} value={item.value}>
                      {item.label}
                    </MenuItem>
                  ))}
                  {customTargets.length > 0 && (
                    <ListSubheader sx={{ fontSize: 11.5, fontWeight: 800, lineHeight: '32px', color: C.muted }}>
                      ĐÃ LƯU ({customTargets.length})
                    </ListSubheader>
                  )}
                  {customTargets.map((value) => (
                    <MenuItem key={value} value={value} sx={{ display: 'flex', justifyContent: 'space-between', gap: 2 }}>
                      <span>{value}</span>
                      <Box component="span" sx={{ fontSize: 11.5, color: C.muted }}>
                        {customTargetCount.get(value)} danh mục
                      </Box>
                    </MenuItem>
                  ))}
                  <MenuItem value={OTHER_TARGET} sx={{ color: '#0E7490', fontWeight: 600, borderTop: `1px solid ${C.borderLight}` }}>
                    + Khác (nhập tên mới)…
                  </MenuItem>
                </Select>
                {targetOther && (
                  <TextField
                    fullWidth
                    size="small"
                    autoFocus
                    autoComplete="off"
                    placeholder="Nhập đối tượng mới, ví dụ: Bé gái"
                    value={form.targetGroup}
                    onChange={(event) => changeHierarchy({ targetGroup: event.target.value })}
                    slotProps={{ htmlInput: { maxLength: 30, name: 'category-target-new', autoComplete: 'off' } }}
                    sx={{ ...inputSx(false), mt: 1 }}
                  />
                )}
                <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.75, lineHeight: 1.5 }}>
                  {targetOther
                    ? 'Tối đa 30 ký tự. Lưu danh mục xong, đối tượng này có trong mục "Đã lưu" để lần sau chọn lại.'
                    : 'Dùng để lọc theo đối tượng trên cửa hàng. Chọn "Khác…" để thêm đối tượng mới.'}
                </Typography>
              </Box>
            </Box>

            <Box>
              <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text, mb: 0.75 }}>
                Mô tả danh mục
              </Typography>
              <TextField
                fullWidth
                multiline
                rows={3}
                placeholder="Mô tả tóm tắt về loại sản phẩm trong danh mục..."
                value={form.description}
                slotProps={{
                  htmlInput: {
                    maxLength: 255
                  }
                }}
                onChange={(event) =>
                  setForm({
                    ...form,
                    description: event.target.value
                  })
                }
                sx={inputSx(false)}
              />
            </Box>
          </Stack>
        </DialogContent>

        <DialogActions sx={{ px: 3, pb: 2, gap: 1 }}>
          <Button
            onClick={closeDialog}
            disabled={saving}
            sx={outlineButtonSx}
          >
            Hủy
          </Button>

          <Button
            type="submit"
            disabled={saving}
            sx={primaryButtonSx}
          >
            {saving
              ? 'Đang lưu...'
              : dialog?.mode === 'create'
                ? 'Tạo danh mục'
                : 'Lưu thay đổi'}
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}
