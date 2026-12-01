import { useEffect, useState } from 'react';
import useSWR from 'swr';
import { useNavigate, useSearchParams } from 'react-router-dom';
import {
  Alert,
  Box,
  Button,
  Chip,
  Stack,
  Tab,
  Tabs,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert from 'components/FlashAlert';
import { Pager } from 'features/account/components/Blocks';
import MainCard from 'components/MainCard';
import { brand, cardSx } from 'features/account/tokens';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { Title } from './components';
import { DocumentAction } from './DocumentsPage';
import DocumentForm from './DocumentForm';
import OrderDetail from './OrderDetail';
import { money, number, orderCode, orderState, orderStateColor, orderStateLabel, statusLabel, when } from './model';

/** "Đặt hàng nhập" list: search, filter and paging are done by the backend. */
// Các cột số / ô nhập số: cùng độ rộng, canh phải, để các cột cách đều nhau
const NUM_COL = { width: 170, whiteSpace: 'nowrap' };

export default function OrdersPage() {
  const { owner, documents } = useWarehouse();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const [query, setQuery] = useState('');
  const [search, setSearch] = useState('');
  const [state, setState] = useState('');
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(20);
  const [detail, setDetail] = useState(params.get('id') ? Number(params.get('id')) : null);
  // A new ?id= (e.g. clicking a notification while already on this page) opens that document.
  const linkedId = params.get('id');
  useEffect(() => {
    if (linkedId) setDetail(Number(linkedId));
  }, [linkedId]);
  const [form, setForm] = useState(null);
  const [action, setAction] = useState(null);

  useEffect(() => {
    const t = setTimeout(() => {
      setSearch(query.trim());
      setPage(0);
    }, 300);
    return () => clearTimeout(t);
  }, [query]);

  const qs = new URLSearchParams({ page, size });
  if (search) qs.set('q', search);
  if (state) qs.set('state', state);
  const { data, error, isLoading } = useSWR(`/warehouse/orders?${qs}`, api, { keepPreviousData: true });
  const rows = data?.items || [];
  // Giữ số đếm cũ trong lúc tải lại để thanh tab không nhấp nháy
  const [counts, setCounts] = useState({});
  useEffect(() => {
    if (data?.state_counts) setCounts(data.state_counts);
  }, [data]);
  const allCount = Object.values(counts).reduce((n, c) => n + c, 0);

  return (
    <>
      <Title
        title="Đặt hàng nhập"
        subtitle="Đặt theo từng màu/size với nhà cung cấp và theo dõi trạng thái nhận hàng."
        action={
          <Button variant="contained" onClick={() => setForm({})}>
            Tạo phiếu đặt hàng
          </Button>
        }
      />
      {/* Thanh trạng thái dạng tab phía trên (giống trang Đơn hàng online), kèm số phiếu mỗi trạng thái */}
      <Box sx={{ ...cardSx, p: 0.5, mb: 2, bgcolor: brand.surface, borderRadius: '12px' }}>
        <Tabs
          value={state || 'ALL'}
          onChange={(_, v) => {
            setState(v === 'ALL' ? '' : v);
            setPage(0);
          }}
          variant="scrollable"
          scrollButtons="auto"
          allowScrollButtonsMobile
          sx={{
            minHeight: 44,
            '& .MuiTabs-indicator': { bgcolor: brand.cyan, height: 3, borderRadius: '3px 3px 0 0' },
            '& .MuiTab-root': {
              minHeight: 44,
              py: 1.25,
              px: { xs: 1.5, sm: 2 },
              textTransform: 'none',
              fontWeight: 600,
              fontSize: 14,
              color: brand.muted,
              '&.Mui-selected': { color: brand.ink, fontWeight: 700 },
              '&:hover': { color: brand.ink }
            }
          }}
        >
          {[['ALL', 'Tất cả', allCount], ...Object.entries(orderStateLabel)
              // Chủ cửa hàng không có tab "Chờ xác nhận"/"Từ chối" (đã gộp vào Nháp/Đã hủy)
              .filter(([k]) => !owner || !['PENDING_CONFIRMATION', 'REJECTED'].includes(k))
              .map(([k, v]) => [k, v, counts[k] || 0])].map(
            ([value, label, count]) => (
              <Tab
                key={value}
                value={value}
                sx={{ flex: 1, minWidth: { xs: 100, sm: 110 } }}
                label={
                  <Box component="span" sx={{ display: 'inline-flex', alignItems: 'center', gap: 1 }}>
                    <span>{label}</span>
                    {count > 0 && (
                      <Box
                        component="span"
                        sx={{
                          minWidth: 20,
                          height: 20,
                          px: 0.75,
                          borderRadius: '10px',
                          fontSize: 12,
                          fontWeight: 700,
                          display: 'inline-flex',
                          alignItems: 'center',
                          justifyContent: 'center',
                          color: brand.ink,
                          bgcolor: brand.neutralBg
                        }}
                      >
                        {count}
                      </Box>
                    )}
                  </Box>
                }
              />
            )
          )}
        </Tabs>
      </Box>
      <MainCard>
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={2} useFlexGap flexWrap="wrap" sx={{ mb: 2 }}>
          <TextField
            size="small"
            placeholder="Tìm mã phiếu, nhà cung cấp, người lập"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            sx={{ minWidth: 280, flex: 1 }}
            slotProps={{ htmlInput: { 'aria-label': 'Tìm phiếu đặt' } }}
          />
        </Stack>
        {error && <Alert severity="error">{error.message}</Alert>}
        <TableContainer sx={{ opacity: isLoading ? 0.6 : 1 }}>
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell align="center" sx={{ width: 56 }}>
                  STT
                </TableCell>
                <TableCell>Mã phiếu</TableCell>
                <TableCell>Nhà cung cấp</TableCell>
                <TableCell>Ngày đặt</TableCell>
                <TableCell align="right" sx={NUM_COL}>Tổng tiền</TableCell>
                <TableCell sx={{ pl: 6 }}>Trạng thái</TableCell>
                <TableCell align="right" sx={NUM_COL}>Đã đặt</TableCell>
                <TableCell align="right" sx={NUM_COL}>Đã nhập</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {rows.map((d, i) => (
                <TableRow key={d.receipt_id} hover sx={{ cursor: 'pointer' }} onClick={() => setDetail(d.receipt_id)}>
                  <TableCell align="center" sx={{ color: 'text.secondary' }}>
                    {page * size + i + 1}
                  </TableCell>
                  <TableCell>
                    <Typography color="primary" variant="subtitle2">
                      {orderCode(d.receipt_id)}
                    </Typography>
                  </TableCell>
                  <TableCell>{d.manufacturer_name}</TableCell>
                  <TableCell>{when(d.receipt_date)}</TableCell>
                  <TableCell align="right">{money(d.total_amount)}</TableCell>
                  {/* Cách cột Tổng tiền một khoảng; nhãn trạng thái cùng độ rộng, chữ canh giữa */}
                  <TableCell sx={{ pl: 6 }}>
                    <Chip
                      size="small"
                      sx={{ width: 136, justifyContent: 'center' }}
                      // Family chỉ lập và gửi phiếu; phiếu Family đã gửi chờ chủ cửa hàng xác nhận thì ghi "Nháp - Từ Family".
                      label={
                        d.status === 'PENDING_CONFIRMATION' && d.creator_role === 'FAMILY_MEMBER'
                          ? 'Nháp - Từ Family'
                          : orderStateLabel[orderState(d)] || statusLabel[d.status] || d.status
                      }
                      color={orderStateColor[orderState(d)] || 'default'}
                    />
                  </TableCell>
                  <TableCell align="right">{number(d.ordered_quantity)}</TableCell>
                  {/* Đã nhập = số thực nhận (kể cả nhận thừa và phiếu nhập đang kiểm ở trang Nhập hàng) */}
                  <TableCell align="right">{number(Number(d.received_quantity) + Number(d.checking_quantity || 0))}</TableCell>
                </TableRow>
              ))}
              {!rows.length && !isLoading && (
                <TableRow>
                  <TableCell colSpan={8} sx={{ py: 5, textAlign: 'center', color: 'text.secondary' }}>
                    Chưa có phiếu đặt phù hợp.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </TableContainer>
        <Pager
          page={Math.min(page, Math.max(0, Math.ceil((data?.total || 0) / size) - 1))}
          total={data?.total || 0}
          size={size}
          noun="phiếu đặt"
          onPage={setPage}
          onSize={(value) => {
            setSize(value);
            setPage(0);
          }}
          sizeOptions={[20, 50, 100]}
        />
      </MainCard>
      {!owner && (
        <Box sx={{ mt: 2 }}>
          <FlashAlert severity="info">
            Lập phiếu rồi bấm “Gửi chủ cửa hàng xác nhận”. Hàng chưa có trong hệ thống thì ghi vào ghi chú.
          </FlashAlert>
        </Box>
      )}
      {detail && (
        <OrderDetail
          id={detail}
          onClose={() => setDetail(null)}
          onEdit={(d) => {
            setDetail(null);
            setForm({ document: d });
          }}
          onAction={(doc, kind) => setAction({ doc, kind })}
          // Bấm mã phiếu nhập/trả: mở luôn trang của phiếu đó, kèm nút quay lại đơn đặt này.
          onOpenDocument={(id) => {
            const type = documents.find((x) => x.receipt_id === id)?.receipt_type;
            const back = encodeURIComponent(`/warehouse/orders?id=${detail}`);
            navigate(`/warehouse/${type === 'SUPPLIER_RETURN' ? 'returns' : 'receipts'}?id=${id}&back=${back}`);
          }}
        />
      )}
      {form && <DocumentForm type="PURCHASE_ORDER" document={form.document} onClose={() => setForm(null)} />}
      {action && (
        <DocumentAction
          action={action}
          onClose={() => setAction(null)}
          onDone={(result) => {
            if (action.kind === 'copy' && result?.receipt_id) setDetail(result.receipt_id);
          }}
        />
      )}
    </>
  );
}
