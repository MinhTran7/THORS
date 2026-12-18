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
  MenuItem,
  Tab,
  Tabs
} from '@mui/material';
import { DateRangeFilter, FilterField, FilterResetButton, filterInputSx, Pager, Toolbar } from 'features/account/components/Blocks';
import { useDebounced } from 'features/account/hooks';
import { brand, cardSx as panelSx } from 'features/account/tokens';
import { PAGE_TYPE, pageTitleSx } from 'themes/pageType';
import { SearchOutlined, PlusOutlined } from '@ant-design/icons';
import { StatusPill } from 'features/account/components/Chips';
import { BrandButton, OutlineButton } from 'features/account/components/Brand';
import { useToast } from 'features/account/components/Toast';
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

// Kênh bán của đơn bị đổi trả
const CHANNELS = [
  { value: '', label: 'Tất cả' },
  { value: 'IN_STORE', label: 'Tại quầy' },
  { value: 'WEB', label: 'Website' },
  { value: 'FACEBOOK', label: 'Facebook' }
];

// Thông báo trên trang: cùng kiểu trang Danh mục
const alertSx = { mb: 2.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600 };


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

// Trạng thái còn việc cửa hàng phải làm (Duyệt / Nhận hàng / Nhập kho) -> nút chính;
// đang chờ khách gửi hàng hoặc đã xong -> nút viền.
const ACTION_COLOR = { PENDING: '#0E7490', APPROVED: '#168B70', RECEIVED: '#168B70' };
// Nút trong bảng cùng cỡ nút "Xác nhận đơn" ở trang đơn hàng
const rowButtonSx = { fontSize: 12.5, py: 0.5, px: 1, whiteSpace: 'nowrap', maxWidth: 140 };

// Khung bảng giống trang đơn hàng
const tableCardSx = { bgcolor: '#FFFFFF', borderRadius: 3.5, border: '1px solid #E2E8F0', boxShadow: '0 1px 3px rgba(0,0,0,0.02)', overflow: 'hidden' };

export default function ReturnsPage() {
  const [returnList, setReturnList] = useState([]);
  const [totalElements, setTotalElements] = useState(0);
  const [totalPages, setTotalPages] = useState(1);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  // Thông báo kết quả thao tác: dùng chung toast của hệ thống (useToast) – nổi giữa đáy, tự ẩn
  const [toast, showToast] = useToast();

  // Filters
  const [activeTab, setActiveTab] = useState('ALL');
  const [search, setSearch] = useState('');
  // Gõ xong mới tìm (giống trang Đơn hàng online), không gọi API sau mỗi phím
  const query = useDebounced(search.trim());
  const [page, setPage] = useState(1);
  // Lọc thêm giống trang Đơn hàng: kênh bán và khoảng ngày gửi yêu cầu
  const [channel, setChannel] = useState('');
  const [dateFrom, setDateFrom] = useState('');
  const [dateTo, setDateTo] = useState('');
  const filtered = Boolean(search || channel || dateFrom || dateTo);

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
        channel,
        dateFrom,
        dateTo,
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
  }, [activeTab, query, channel, dateFrom, dateTo, page]);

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
          {/* Bỏ dòng mô tả nhỏ dưới tiêu đề trang cho gọn */}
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

      {/* Thông báo thành công: toast chung của hệ thống */}
      {toast}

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
              placeholder="Tìm theo mã đơn, mã hóa đơn, tên khách hàng hoặc SĐT..."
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
          <FilterField label="Kênh" width={150}>
            <TextField
              select
              fullWidth
              size="small"
              value={channel}
              onChange={(e) => {
                setChannel(e.target.value);
                setPage(1);
              }}
              slotProps={{ select: { displayEmpty: true }, htmlInput: { 'aria-label': 'Kênh bán' } }}
              sx={filterInputSx()}
            >
              {CHANNELS.map((c) => (
                <MenuItem key={c.value} value={c.value}>
                  {c.label}
                </MenuItem>
              ))}
            </TextField>
          </FilterField>
          {/* Ngày gửi yêu cầu: ô lọc ngày dùng chung (Hôm nay / 7 ngày / 30 ngày / Tháng này / Từ – Đến) */}
          <DateRangeFilter
            from={dateFrom}
            to={dateTo}
            onChange={({ from, to }) => {
              setDateFrom(from);
              setDateTo(to);
              setPage(1);
            }}
          />
          <FilterResetButton
            disabled={!filtered}
            onClick={() => {
              setSearch('');
              setChannel('');
              setDateFrom('');
              setDateTo('');
              setPage(1);
            }}
          />
        </Box>
      </Toolbar>

      {/* DATA TABLE */}
      {/* Cùng kiểu bảng "Danh sách đơn hàng" / hóa đơn bán tại quầy */}
      <Card sx={tableCardSx}>
        <TableContainer sx={{ overflowX: 'auto' }}>
          <Table size="medium" sx={{ minWidth: 960 }}>
            <TableHead>
              <TableRow
                sx={{ '& th': { borderBottom: '1px solid #E2E8F0', py: 1.75, bgcolor: '#F8FAFC', color: '#475569', fontSize: PAGE_TYPE.th, fontWeight: 600 } }}
              >
                <TableCell align="center" sx={{ width: 64 }}>
                  STT
                </TableCell>
                <TableCell>Mã đơn hàng</TableCell>
                <TableCell>Thời gian</TableCell>
                <TableCell>Khách hàng</TableCell>
                <TableCell>Tiền hoàn</TableCell>
                <TableCell>Trạng thái</TableCell>
                <TableCell align="center" sx={{ width: 160 }}>
                  Thao tác
                </TableCell>
              </TableRow>
            </TableHead>

            <TableBody>
              {loading && (
                <TableRow>
                  <TableCell colSpan={7} align="center" sx={{ py: 6 }}>
                    <Stack spacing={1} sx={{ alignItems: 'center' }}>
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
                  <TableCell colSpan={7} align="center" sx={{ py: 6 }}>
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
                      '&:hover': { bgcolor: '#FAFCFE' },
                      '&:focus-visible': { outline: `2px solid ${COLORS.cyan}`, outlineOffset: '-2px' },
                      '& td': { borderBottom: '1px solid #F1F5F9', py: 2 }
                    }}
                    onClick={() => handleOpenDetail(row)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' && e.target === e.currentTarget) handleOpenDetail(row);
                    }}
                  >
                    <TableCell align="center" sx={{ fontSize: PAGE_TYPE.td, color: '#64748B' }}>
                      {(page - 1) * PAGE_SIZE + index + 1}
                    </TableCell>

                    {/* Mã đơn hàng */}
                    <TableCell>
                      <Typography sx={{ fontWeight: 800, fontSize: PAGE_TYPE.td, color: '#1E293B', whiteSpace: 'nowrap' }}>{row.orderNumber}</Typography>
                    </TableCell>

                    {/* Thời gian yêu cầu: ngày đậm, giờ nhạt bên dưới */}
                    <TableCell>
                      <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 600, color: '#1E293B' }}>
                        {row.requestedAt ? new Date(row.requestedAt).toLocaleDateString('vi-VN') : '—'}
                      </Typography>
                      <Typography sx={{ fontSize: PAGE_TYPE.tdSub, color: '#94A3B8' }}>
                        {row.requestedAt ? new Date(row.requestedAt).toLocaleTimeString('vi-VN', { hour12: false }) : ''}
                      </Typography>
                    </TableCell>

                    {/* Khách hàng */}
                    <TableCell>
                      <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 600, color: '#1E293B' }}>{row.customerName || 'Khách vãng lai'}</Typography>
                      <Typography sx={{ fontSize: PAGE_TYPE.tdSub, color: '#94A3B8' }}>{row.customerPhone || '—'}</Typography>
                    </TableCell>

                    {/* Tiền hoàn */}
                    <TableCell>
                      {/* nowrap: không để "₫" rơi xuống dòng riêng */}
                      <Typography sx={{ fontWeight: 800, fontSize: PAGE_TYPE.td, color: '#1E293B', whiteSpace: 'nowrap' }}>
                        {formatPrice(row.totalRefundAmount)}
                      </Typography>
                    </TableCell>

                    {/* Trạng thái: các nhãn rộng bằng nhau (theo nhãn dài nhất "Đã nhận hàng"), chữ ở giữa */}
                    <TableCell sx={{ '& .MuiChip-root': { width: 124, justifyContent: 'center' } }}>{getStatusChip(row.status)}</TableCell>

                    <TableCell align="center" onClick={(e) => e.stopPropagation()} onKeyDown={(e) => e.stopPropagation()} sx={{ cursor: 'default' }}>
                      {/* Việc cửa hàng cần làm tiếp (Duyệt / Nhận hàng / Nhập kho) là nút chính;
                          đang chờ khách gửi hàng hoặc xong rồi thì nút viền ("Chờ khách gửi" / "Xem") */}
                      {ACTION_COLOR[row.status] && !awaitingShipment(row) ? (
                        <BrandButton size="small" fullWidth disableElevation onClick={() => handleOpenDetail(row)} sx={rowButtonSx}>
                          {actionLabel(row)}
                        </BrandButton>
                      ) : (
                        <OutlineButton size="small" fullWidth onClick={() => handleOpenDetail(row)} sx={{ ...rowButtonSx, color: brand.ink, borderColor: brand.line }}>
                          {actionLabel(row)}
                        </OutlineButton>
                      )}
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
          showToast(msg);
          loadData();
        }}
      />

      <ReturnDetailDialog
        open={detailDialogOpen}
        onClose={() => setDetailDialogOpen(false)}
        returnData={selectedReturn}
        onProcessed={(msg) => {
          showToast(msg);
          loadData();
        }}
      />
    </Box>
  );
}

