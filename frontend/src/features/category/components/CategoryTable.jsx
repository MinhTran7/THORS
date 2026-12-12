import { Box, CircularProgress, IconButton, Stack, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, Tooltip, Typography } from '@mui/material';
import { DownOutlined, EditOutlined, EllipsisOutlined, RightOutlined } from '@ant-design/icons';

import { Pager } from 'features/account/components/Blocks';
import { PAGE_TYPE } from 'themes/pageType';
import { C } from '../../shippingaddress/theme';
import { PAGE_SIZE } from '../constants';
import TargetBadge from './TargetBadge';

/** Bảng danh mục dạng cây (danh mục con nằm dưới danh mục cha) + phân trang. */
export default function CategoryTable({
  loading,
  categories,
  filteredCategories,
  paginatedCategories,
  getProductCount,
  isExpanded,
  isFiltering,
  toggleExpanded,
  highlightedCategoryId,
  setViewCategory,
  openEditDialog,
  openActionMenu,
  currentPage,
  pageCount,
  setPage
}) {
  return (
    <Box
      sx={{
        bgcolor: C.surface,
        borderRadius: 3.5,
        border: `1px solid ${C.border}`,
        boxShadow: '0 1px 3px rgba(0,0,0,0.02)',
        overflow: 'hidden'
      }}
    >
      <TableContainer sx={{ overflowX: 'auto' }}>
        <Table
          sx={{
            minWidth: 860,
            '& th': {
              bgcolor: C.surface,
              color: C.muted,
              fontSize: PAGE_TYPE.th,
              fontWeight: 700,
              textTransform: 'uppercase',
              letterSpacing: 0.5,
              py: 1.75,
              borderBottom: `1px solid ${C.borderLight}`
            },
            '& td': {
              borderColor: C.borderLight,
              py: 2,
              fontSize: PAGE_TYPE.td,
              color: C.text
            }
          }}
        >
          <TableHead>
            <TableRow>
              <TableCell align="center" sx={{ width: 72, pl: 2 }}>
                STT
              </TableCell>
              <TableCell sx={{ pl: 3, minWidth: 260 }}>TÊN DANH MỤC</TableCell>
              <TableCell sx={{ minWidth: 120 }}>ĐỐI TƯỢNG</TableCell>
              <TableCell align="center" sx={{ minWidth: 140 }}>SỐ SẢN PHẨM</TableCell>
              <TableCell sx={{ minWidth: 130 }}>TRẠNG THÁI</TableCell>
              <TableCell align="center" sx={{ pr: 3, minWidth: 100 }}>THAO TÁC</TableCell>
            </TableRow>
          </TableHead>

          <TableBody>
            {loading && (
              <TableRow>
                <TableCell colSpan={6} align="center" sx={{ py: 6 }}>
                  <CircularProgress size={32} sx={{ color: C.cyan }} />
                  <Typography fontSize={13.5} color={C.muted} sx={{ mt: 1.5 }}>
                    Đang tải danh mục...
                  </Typography>
                </TableCell>
              </TableRow>
            )}

            {!loading &&
              paginatedCategories.map((category) => {
                const isActive = category.status === 'ACTIVE';
                const productCount = getProductCount(category.categoryId);
                const canToggle = category.visibleChildren > 0;
                const open = canToggle && isExpanded(category.categoryId);
                // Danh mục cha vẫn còn sản phẩm gắn trực tiếp -> nhắc chuyển sang danh mục con

                return (
                  <TableRow
                    key={category.categoryId}
                    hover
                    // Bấm vào dòng là xem chi tiết (thay cho icon con mắt)
                    tabIndex={0}
                    aria-label={`Xem chi tiết danh mục ${category.categoryName}`}
                    onClick={() => setViewCategory(category)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' && e.target === e.currentTarget) setViewCategory(category);
                    }}
                    sx={{
                      cursor: 'pointer',
                      // Highlight dòng đích vừa nhận sản phẩm, hoặc nền cây cha/con bình thường
                      bgcolor:
                        category.categoryId === highlightedCategoryId
                          ? '#ECFEFF'
                          : category.isChild
                            ? open
                              ? '#F3FAFC'
                              : '#FAFBFC'
                            : open
                              ? '#F5FDFE'
                              : '#FFFFFF',
                      boxShadow:
                        category.categoryId === highlightedCategoryId
                          ? 'inset 3px 0 0 #0891B2'
                          : !category.isChild && open
                            ? `inset 3px 0 0 ${C.cyanHover}`
                            : 'none',
                      transition: 'background-color 0.3s ease',
                      '&:hover': { bgcolor: '#F5FAFC' }
                    }}
                  >
                    <TableCell align="center" sx={{ pl: 2, color: `${C.muted} !important`, opacity: category.contextOnly ? 0.6 : 1 }}>
                      {/* Chỉ đánh số danh mục gốc; danh mục con để trống (đã thụt lề dưới danh mục cha) */}
                      {category.isChild ? '' : category.stt}
                    </TableCell>

                    {/* CATEGORY NAME */}
                    <TableCell
                      // Bấm tên danh mục cha để xổ / thu gọn danh mục con (không mở chi tiết)
                      onClick={
                        canToggle && !isFiltering
                          ? (e) => {
                              e.stopPropagation();
                              toggleExpanded(category.categoryId);
                            }
                          : undefined
                      }
                      sx={{
                        py: category.isChild ? 1.25 : 1.75,
                        opacity: category.contextOnly ? 0.6 : 1,
                        cursor: canToggle && !isFiltering ? 'pointer' : 'default',
                        userSelect: 'none'
                      }}
                    >
                      <Stack
                        direction="row"
                        spacing={1.25}
                        // Mỗi cấp thụt vào 28px; ô mũi tên luôn chiếm chỗ để các cấp thẳng hàng
                        sx={{ alignItems: 'center', ml: `${(category.depth || 0) * 28}px` }}
                      >
                        <Box
                            aria-label={open ? 'Thu gọn danh mục con' : 'Xem danh mục con'}
                            sx={{
                              width: 22,
                              height: 22,
                              flexShrink: 0,
                              display: 'flex',
                              alignItems: 'center',
                              justifyContent: 'center',
                              borderRadius: '50%',
                              bgcolor: canToggle ? (open ? '#CFF6FB' : '#F1F5F9') : 'transparent',
                              color: canToggle ? '#0F172A' : 'transparent',
                              fontSize: 10,
                              transition: 'background-color .15s'
                            }}
                          >
                            {open ? <DownOutlined /> : <RightOutlined />}
                          </Box>
                        <Box>
                          <Typography
                            sx={{
                              fontSize: PAGE_TYPE.td,
                              fontWeight: category.isChild ? (canToggle ? 600 : 500) : 700,
                              color: category.isChild ? '#334155' : '#0F172A'
                            }}
                          >
                            {category.categoryName}
                          </Typography>
                          {/* Chỉ hiện tên cho gọn; mã danh mục xem khi bấm vào dòng (chi tiết) */}
                        </Box>
                      </Stack>
                    </TableCell>

                    {/* TARGET GROUP */}
                    <TableCell>
                      {/* Chưa gắn đối tượng thì để trống */}
                      {category.targetGroup && <TargetBadge value={category.targetGroup} />}
                    </TableCell>

                    {/* Bỏ cột Mô tả: mô tả xem ở chi tiết / sửa ở form, ô tìm kiếm vẫn tìm theo mô tả */}

                    {/* PRODUCT COUNT (căn giữa như các cột số khác) */}
                    <TableCell align="center">
                      <Typography
                        sx={{
                          fontSize: PAGE_TYPE.td,
                          fontWeight: 700,
                          color: '#0F172A'
                        }}
                      >
                        {productCount ?? '—'}
                      </Typography>
                      {/* Sản phẩm kẹt ở danh mục cha: không ghi chú trong ô, chuyển qua menu ⋯ "Chuyển sản phẩm sang danh mục con" */}
                    </TableCell>

                    {/* STATUS: chỉ hiện trạng thái (ngưng / kích hoạt nằm trong menu ⋯, giống trang Sản phẩm) */}
                    <TableCell>
                      <Stack
                        direction="row"
                        spacing={1.25}
                        sx={{ pt: 0.5, alignItems: 'center' }}
                      >
                        <Box
                          sx={{
                            display: 'inline-flex',
                            alignItems: 'center',
                            px: 1.5,
                            py: 0.35,
                            borderRadius: 1.75,
                            fontSize: 13,
                            fontWeight: 600,
                            bgcolor: isActive ? '#E7F6F1' : '#F0F2F4',
                            color: isActive ? '#168B70' : '#75869F'
                          }}
                        >
                          {isActive ? 'Hoạt động' : 'Đã ngưng'}
                        </Box>
                      </Stack>
                    </TableCell>

                    {/* ACTIONS */}
                    <TableCell align="center" sx={{ pr: 3 }} onClick={(e) => e.stopPropagation()} onKeyDown={(e) => e.stopPropagation()}>
                      <Stack
                        direction="row"
                        spacing={0.5}
                        sx={{ alignItems: 'center', justifyContent: 'center' }}
                      >
                        <Tooltip title="Chỉnh sửa danh mục">
                          <IconButton
                            size="small"
                            onClick={() => openEditDialog(category)}
                            sx={{
                              color: '#64748B',
                              p: 0.75,
                              '&:hover': {
                                color: '#0F172A',
                                bgcolor: 'transparent'
                              }
                            }}
                          >
                            <EditOutlined style={{ fontSize: 17 }} />
                          </IconButton>
                        </Tooltip>

                        {/* Menu 3 chấm luôn hiện: luôn có Ngưng / Kích hoạt lại (danh mục đã ngưng cần mở lại được),
                            kèm thêm danh mục con / chuyển sản phẩm khi áp dụng */}
                        {(
                          <Tooltip title="Tùy chọn khác">
                            <IconButton
                              size="small"
                              onClick={(event) =>
                                openActionMenu(event, category)
                              }
                              sx={{
                                color: '#64748B',
                                p: 0.75,
                                '&:hover': {
                                  color: '#0F172A',
                                  bgcolor: 'transparent'
                                }
                              }}
                            >
                              <EllipsisOutlined style={{ fontSize: 17 }} />
                            </IconButton>
                          </Tooltip>
                        )}
                      </Stack>
                    </TableCell>
                  </TableRow>
                );
              })}

            {!loading && filteredCategories.length === 0 && (
              <TableRow>
                <TableCell colSpan={6} align="center" sx={{ py: 6 }}>
                  <Typography
                    sx={{
                      fontSize: 14,
                      fontWeight: 800,
                      color: '#0F172A'
                    }}
                  >
                    {categories.length === 0
                      ? 'Chưa có danh mục nào.'
                      : 'Không tìm thấy danh mục phù hợp.'}
                  </Typography>
                  <Typography sx={{ fontSize: 13, color: C.muted, mt: 0.5 }}>
                    Hãy thử tìm kiếm với từ khóa khác hoặc thêm danh mục mới.
                  </Typography>
                </TableCell>
              </TableRow>
            )}
          </TableBody>
        </Table>
      </TableContainer>

      {/* Phân trang phía dưới (component chung của nhóm) */}
      <Pager
        page={currentPage - 1}
        totalPages={pageCount}
        total={filteredCategories.length}
        size={PAGE_SIZE}
        noun="danh mục gốc"
        onPage={(p) => setPage(p + 1)}
        sx={{ borderTop: `1px solid ${C.borderLight}` }}
      />
    </Box>
  );
}
