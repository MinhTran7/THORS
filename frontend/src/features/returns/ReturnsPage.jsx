import { useState, useEffect, useCallback } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  Box,
  Typography,
  Stack,
  Button,
  Card,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Chip,
  TextField,
  InputAdornment,
  Alert,
  CircularProgress,
  Divider,
  Tab,
  Tabs
} from '@mui/material';
import { FilterField, FilterResetButton, filterInputSx, Pager, Toolbar } from 'features/account/components/Blocks';
import { useDebounced } from 'features/account/hooks';
import { brand, cardSx as panelSx } from 'features/account/tokens';
import { PAGE_TYPE, pageSubtitleSx, pageTitleSx } from 'themes/pageType';
import { SearchOutlined, PlusOutlined } from '@ant-design/icons';
import { StatusPill } from 'features/account/components/Chips';
import AutoDismissAlert from 'components/AutoDismissAlert';
import { getReturnRequests, getReturnRequestById } from '../../services/returnService';
import CreateReturnDialog from './CreateReturnDialog';
import ReturnDetailDialog from './ReturnDetailDialog';

const COLORS = {
  text: '#202D42',
  muted: '#75869F',
  border: '#E5EBF2',
  cyan: '#8DE9F2',
  cyanLight: '#EAFBFD',
  green: '#25856A',
  red: '#D04D4D',
  yellow: '#E59A00'
};

const PAGE_SIZE = 8;

// Thông báo trên trang: cùng kiểu trang Danh mục
const alertSx = { mb: 2.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600 };

const cardSx = {
  border: `1px solid ${COLORS.border}`,
  borderRadius: 2,
  boxShadow: 'none',
  bgcolor: '#FFFFFF'
};

function formatPrice(val) {
  if (val == null) return '0 ₫';
  return `${Number(val).toLocaleString('vi-VN')} ₫`;
}

// Nhãn trạng thái cùng kiểu trang Thành viên gia đình (StatusPill: viên tròn, chữ 13px, cao 26px).
// StatusPill chỉ có 4 tông (xanh lá / vàng / đỏ / xám) nên "Đã duyệt", "Đã nhận hàng" dùng viên cùng kích thước, màu xanh ngọc / xanh dương.
const pillSx = (bg, color) => ({ bgcolor: bg, color, fontWeight: 600, fontSize: 13, height: 26, borderRadius: '999px' });

function getStatusChip(status) {
  switch (status) {
    case 'PENDING':
      return <StatusPill tone="warning" label="Chờ xử lý" />;
    case 'APPROVED':
      return <Chip size="small" label="Đã duyệt" sx={pillSx('#CFFAFE', '#0E7490')} />;
    case 'RECEIVED':
      return <Chip size="small" label="Đã nhận hàng" sx={pillSx('#DBEAFE', '#1E40AF')} />;
    case 'COMPLETED':
      return <StatusPill tone="success" label="Đã hoàn tất" />;
    case 'REJECTED':
      return <StatusPill tone="danger" label="Đã từ chối" />;
    default:
      return <StatusPill tone="neutral" label={status} />;
  }
}

// Đã duyệt nhưng khách (có tài khoản) chưa báo gửi hàng: cửa hàng chưa có việc gì, chờ khách gửi
const awaitingShipment = (r) => r?.status === 'APPROVED' && r.orderHasAccount && !r.returnTrackingCode;

// Chữ trên nút thao tác theo bước kế tiếp: Duyệt -> (chờ khách gửi) -> Nhận hàng -> Nhập kho
const actionLabel = (r) => {
  if (r.status === 'PENDING') return 'Duyệt';
  if (r.status === 'APPROVED') return awaitingShipment(r) ? 'Chờ khách gửi' : 'Nhận hàng';
  if (r.status === 'RECEIVED') return 'Nhập kho';
  return 'Xem';
};

// Nút thao tác dạng chữ, giống nút "Xem" ở trang Thành viên gia đình.
// Việc cần làm tiếp có màu để nổi lên (Duyệt: xanh ngọc, Nhận hàng / Nhập kho: xanh lá), "Xem" / "Chờ khách gửi" giữ màu chữ thường.
const ACTION_COLOR = { PENDING: '#0E7490', APPROVED: '#168B70', RECEIVED: '#168B70' };
const actionButtonSx = (status) => {
  const color = ACTION_COLOR[status];
  return {
    color: color || brand.ink,
    fontWeight: color ? 700 : 600,
    minWidth: 0,
    px: 1.25,
    textTransform: 'none',
    whiteSpace: 'nowrap',
    '&:hover': { bgcolor: color ? `${color}14` : 'rgba(15,23,42,0.04)' }
  };
};

export default function ReturnsPage() {
  const [returnList, setReturnList] = useState([]);
  const [totalElements, setTotalElements] = useState(0);
  const [totalPages, setTotalPages] = useState(1);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [success, setSuccess] = useState('');

  // Filters
  const [activeTab, setActiveTab] = useState('ALL');
  const [search, setSearch] = useState('');
  // Gõ xong mới tìm (giống trang Đơn hàng online), không gọi API sau mỗi phím
  const query = useDebounced(search.trim());
  const [page, setPage] = useState(1);

  // Dialogs
  const [createDialogOpen, setCreateDialogOpen] = useState(false);
  const [detailDialogOpen, setDetailDialogOpen] = useState(false);
  const [selectedReturn, setSelectedReturn] = useState(null);

  // silent = tải lại nền (định kỳ / quay lại tab): không hiện vòng quay, lỗi mạng thoáng qua thì bỏ qua
  const loadData = useCallback(async (silent = false) => {
    try {
      if (!silent) {
        setLoading(true);
        setError('');
      }

      const res = await getReturnRequests({
        status: activeTab,
        search: query,
        page,
        pageSize: PAGE_SIZE
      });

      setReturnList(res.content || []);
      setTotalElements(res.totalElements || 0);
      setTotalPages(res.totalPages || 1);
    } catch (err) {
      console.error('Failed to load return requests:', err);
      if (!silent) setError(err?.message || 'Không thể tải danh sách hoàn hàng.');
    } finally {
      if (!silent) setLoading(false);
    }
  }, [activeTab, query, page]);

  useEffect(() => {
    loadData();
  }, [loadData]);

  // Không còn nút "Làm mới": danh sách tự tải lại khi quay lại tab và định kỳ khi tab đang mở (giống Đơn hàng online)
  useEffect(() => {
    const refresh = () => document.visibilityState === 'visible' && loadData(true);
    const timer = setInterval(refresh, 15000);
    window.addEventListener('focus', refresh);
    document.addEventListener('visibilitychange', refresh);
    return () => {
      clearInterval(timer);
      window.removeEventListener('focus', refresh);
      document.removeEventListener('visibilitychange', refresh);
    };
  }, [loadData]);

  const handleOpenDetail = async (item) => {
    setSelectedReturn(item);
    setDetailDialogOpen(true);
    try {
      const full = await getReturnRequestById(item.returnRequestId);
      setSelectedReturn(full);
    } catch (err) {
      console.error('Failed to load full return details:', err);
    }
  };

  // Mở từ thông báo (/returns?id=27): bật hộp thoại của phiếu đó rồi bỏ ?id khỏi địa chỉ (tải lại trang không mở lại)
  const [searchParams, setSearchParams] = useSearchParams();
  const openId = searchParams.get('id');
  useEffect(() => {
    const id = Number(openId);
    if (!openId || !Number.isInteger(id) || id <= 0) return;
    // Tải đủ phiếu rồi mới mở (hộp thoại cần đủ dữ liệu như một dòng của bảng)
    getReturnRequestById(id)
      .then((full) => {
        setSelectedReturn(full);
        setDetailDialogOpen(true);
      })
      .catch((err) => setError(err?.message || 'Không mở được yêu cầu trả hàng.'));
    setSearchParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        next.delete('id');
        return next;
      },
      { replace: true }
    );
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [openId]);

  const tabs = [
    { key: 'ALL', label: 'Tất cả' },
    { key: 'PENDING', label: 'Chờ xử lý' },
    { key: 'APPROVED', label: 'Đã duyệt' },
    { key: 'RECEIVED', label: 'Đã nhận hàng' },
    { key: 'COMPLETED', label: 'Đã hoàn tất' },
    { key: 'REJECTED', label: 'Đã từ chối' }
  ];

  return (
    // Không thêm lề / maxWidth riêng: dùng lề của layout để mép tiêu đề, tab, bảng trùng các trang Đơn hàng
    <Box>
      {/* HEADER */}
      <Stack
        direction={{ xs: 'column', sm: 'row' }}
        spacing={2}
        sx={{ mb: 2.5, justifyContent: 'space-between', alignItems: { xs: 'flex-start', sm: 'flex-start' } }}
      >
        <Box>
          <Typography variant="h3" sx={{ ...pageTitleSx, color: COLORS.text }}>
            Quản lý trả hàng & hoàn tiền
          </Typography>
          <Typography color={COLORS.muted} sx={{ ...pageSubtitleSx, mt: 0.75 }}>
            Theo dõi các yêu cầu trả hàng của khách hàng, phê duyệt, nhận hàng và tự động cập nhật lại tồn kho.
          </Typography>
        </Box>

        <Button
          variant="contained"
          startIcon={<PlusOutlined />}
          onClick={() => setCreateDialogOpen(true)}
          sx={{
            bgcolor: COLORS.cyan,
            color: COLORS.text,
            textTransform: 'none',
            fontWeight: 700,
            flexShrink: 0,
            whiteSpace: 'nowrap',
            boxShadow: 'none',
            '&:hover': { bgcolor: '#6DDDE9', boxShadow: 'none' }
          }}
        >
          Trả hàng tại quầy
        </Button>
      </Stack>

      {/* ALERTS */}
      {/* Cùng kiểu trang Danh mục: chữ 13.5 đậm vừa, bo góc; lỗi đứng yên tới khi đóng,
          thành công tự tắt sau 4 giây (thanh thời gian ở đáy, rê chuột để tạm dừng) */}
      {error && (
        <Alert severity="error" sx={alertSx} onClose={() => setError('')}>
          {error}
        </Alert>
      )}

      {success && (
        <AutoDismissAlert severity="success" sx={alertSx} onClose={() => setSuccess('')}>
          {success}
        </AutoDismissAlert>
      )}

      {/* TAB TRẠNG THÁI: cùng kiểu trang Đơn hàng online (thẻ trắng, gạch chân cyan, các tab giãn đều) */}
      <Box sx={{ ...panelSx, p: 0.5, mb: 2, bgcolor: brand.surface, borderRadius: '12px' }}>
        <Tabs
          value={activeTab}
          onChange={(_, value) => {
            setActiveTab(value);
            setPage(1);
          }}
          variant="scrollable"
          scrollButtons="auto"
          allowScrollButtonsMobile
          aria-label="Lọc yêu cầu trả hàng theo trạng thái"
          sx={{
            minHeight: 44,
            '& .MuiTabs-indicator': { bgcolor: brand.cyan, height: 3, borderRadius: '3px 3px 0 0' },
            '& .MuiTab-root': {
              minHeight: 44,
              py: 1.25,
              px: { xs: 1.5, sm: 2.25 },
              textTransform: 'none',
              fontWeight: 600,
              fontSize: 14,
              color: brand.muted,
              transition: 'color 0.2s ease',
              '&.Mui-selected': { color: brand.ink, fontWeight: 700 },
              '&:hover': { color: brand.ink }
            }
          }}
        >
          {tabs.map((tab) => (
            <Tab key={tab.key} value={tab.key} label={tab.label} sx={{ flex: 1, minWidth: { xs: 100, sm: 120 } }} />
          ))}
        </Tabs>
      </Box>

      {/* THANH TÌM KIẾM: cùng kiểu thanh lọc trang Đơn hàng online (nhãn nằm trên ô, cao 44) */}
      <Toolbar>
        <Box sx={{ flex: 1, display: 'flex', flexWrap: 'wrap', alignItems: 'flex-end', gap: 1.5 }}>
          <FilterField label="Tìm kiếm" grow>
            <TextField
              fullWidth
              size="small"
              placeholder="Tìm theo mã phiếu, mã đơn hàng, tên khách hàng hoặc SĐT..."
              value={search}
              onChange={(e) => {
                setSearch(e.target.value);
                setPage(1);
              }}
              slotProps={{
                input: {
                  startAdornment: (
                    <InputAdornment position="start">
                      <SearchOutlined style={{ color: '#94A3B8', fontSize: 16 }} />
                    </InputAdornment>
                  )
                },
                htmlInput: { 'aria-label': 'Tìm kiếm yêu cầu trả hàng' }
              }}
              sx={filterInputSx()}
            />
          </FilterField>
          <FilterResetButton
            disabled={!search}
            onClick={() => {
              setSearch('');
              setPage(1);
            }}
          />
        </Box>
      </Toolbar>

      {/* DATA TABLE */}
      <Card sx={cardSx}>
        <TableContainer sx={{ overflowX: 'auto' }}>
          <Table sx={{ minWidth: 950, '& .MuiTableCell-root': { borderColor: COLORS.border } }}>
            <TableHead>
              <TableRow sx={{ bgcolor: '#F7F9FC' }}>
                {['STT', 'Mã yêu cầu', 'Mã đơn hàng', 'Khách hàng', 'Lý do', 'Tiền hoàn', 'Ngày yêu cầu', 'Trạng thái', 'Thao tác'].map((label) => (
                  <TableCell
                    key={label}
                    align={label === 'Thao tác' || label === 'STT' ? 'center' : label === 'Tiền hoàn' ? 'right' : 'left'}
                    sx={{ fontSize: PAGE_TYPE.th, fontWeight: 600, color: COLORS.muted, py: 1.75, whiteSpace: 'nowrap', ...(label === 'STT' ? { width: 56 } : {}) }}
                  >
                    {label.toUpperCase()}
                  </TableCell>
                ))}
              </TableRow>
            </TableHead>

            <TableBody>
              {loading && (
                <TableRow>
                  <TableCell colSpan={9} align="center" sx={{ py: 6 }}>
                    <Stack alignItems="center" spacing={1}>
                      <CircularProgress size={28} />
                      <Typography fontSize={PAGE_TYPE.td} color={COLORS.muted}>
                        Đang tải danh sách trả hàng...
                      </Typography>
                    </Stack>
                  </TableCell>
                </TableRow>
              )}

              {!loading && returnList.length === 0 && (
                <TableRow>
                  <TableCell colSpan={9} align="center" sx={{ py: 6 }}>
                    <Typography fontSize={PAGE_TYPE.td} fontWeight={600} color={COLORS.text}>
                      Chưa có yêu cầu hoàn hàng nào
                    </Typography>
                    <Typography fontSize={PAGE_TYPE.tdSub} color={COLORS.muted} sx={{ mt: 1 }}>
                      Bấm &quot;Trả hàng tại quầy&quot; để tạo yêu cầu hoàn hàng mới.
                    </Typography>
                  </TableCell>
                </TableRow>
              )}

              {!loading &&
                returnList.map((row, index) => (
                  <TableRow
                    key={row.returnRequestId}
                    hover
                    // Bấm vào dòng (hoặc Enter) là xem chi tiết phiếu, không cần nút "Chi tiết" riêng
                    tabIndex={0}
                    role="link"
                    aria-label={`Xem chi tiết yêu cầu #${row.returnRequestId}`}
                    sx={{
                      cursor: 'pointer',
                      '&:last-child td': { borderBottom: 0 },
                      '&:focus-visible': { outline: `2px solid ${COLORS.cyan}`, outlineOffset: '-2px' }
                    }}
                    onClick={() => handleOpenDetail(row)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' && e.target === e.currentTarget) handleOpenDetail(row);
                    }}
                  >
                    <TableCell align="center">
                      <Typography fontSize={PAGE_TYPE.td} color={COLORS.muted}>
                        {(page - 1) * PAGE_SIZE + index + 1}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography fontSize={PAGE_TYPE.td} fontWeight={700} color={COLORS.text}>
                        #{row.returnRequestId}
                      </Typography>
                    </TableCell>

                    <TableCell>
                      <Typography fontSize={PAGE_TYPE.td} fontWeight={700} color={COLORS.text} noWrap>
                        {row.orderNumber}
                      </Typography>
                    </TableCell>

                    <TableCell>
                      <Typography fontSize={PAGE_TYPE.td} fontWeight={600} color={COLORS.text}>
                        {row.customerName || 'Khách vãng lai'}
                      </Typography>
                      {row.customerPhone && (
                        <Typography fontSize={PAGE_TYPE.tdSub} color={COLORS.muted}>
                          {row.customerPhone}
                        </Typography>
                      )}
                    </TableCell>

                    <TableCell sx={{ maxWidth: 200 }}>
                      <Typography fontSize={PAGE_TYPE.td} color={COLORS.text} noWrap>
                        {row.reason}
                      </Typography>
                    </TableCell>

                    <TableCell align="right">
                      {/* nowrap: không để "₫" rơi xuống dòng riêng */}
                      <Typography fontSize={PAGE_TYPE.td} fontWeight={700} color={COLORS.green} noWrap>
                        {formatPrice(row.totalRefundAmount)}
                      </Typography>
                    </TableCell>

                    <TableCell>
                      <Typography fontSize={PAGE_TYPE.td} color={COLORS.muted}>
                        {row.requestedAt ? new Date(row.requestedAt).toLocaleDateString('vi-VN') : '—'}
                      </Typography>
                    </TableCell>

                    <TableCell>{getStatusChip(row.status)}</TableCell>

                    <TableCell align="center" onClick={(e) => e.stopPropagation()}>
                      {/* Mỗi dòng một nút chữ: việc cần làm tiếp (Duyệt / Nhận hàng / Nhập kho), đang chờ khách hoặc xong rồi thì chữ thường */}
                      <Button size="small" onClick={() => handleOpenDetail(row)} sx={actionButtonSx(awaitingShipment(row) ? 'WAITING' : row.status)}>
                        {actionLabel(row)}
                      </Button>
                    </TableCell>
                  </TableRow>
                ))}
            </TableBody>
          </Table>
        </TableContainer>

        <Divider />

        {/* PAGINATION */}
        <Pager
          page={page - 1}
          totalPages={totalPages}
          total={totalElements}
          size={PAGE_SIZE}
          noun="yêu cầu hoàn hàng"
          onPage={(p) => setPage(p + 1)}
        />
      </Card>

      {/* DIALOGS */}
      <CreateReturnDialog
        open={createDialogOpen}
        onClose={() => setCreateDialogOpen(false)}
        onSuccess={(msg) => {
          setSuccess(msg);
          loadData();
        }}
      />

      <ReturnDetailDialog
        open={detailDialogOpen}
        onClose={() => setDetailDialogOpen(false)}
        returnData={selectedReturn}
        onProcessed={(msg) => {
          setSuccess(msg);
          loadData();
        }}
      />
    </Box>
  );
}

