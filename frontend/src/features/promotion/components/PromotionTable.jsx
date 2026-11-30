import { useState } from 'react';
import {
  Box,
  IconButton,
  ListItemIcon,
  Menu,
  MenuItem,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Tooltip,
  Typography
} from '@mui/material';
import { CheckCircleOutlined, DeleteOutlined, EditOutlined, EllipsisOutlined, PauseCircleOutlined, StopOutlined } from '@ant-design/icons';
import { PAGE_TYPE } from 'themes/pageType';
import { C, SCHEDULE_TONE } from '../theme';
import { capText, discountText, formatDateTime, isActive, isRunning, money, SCHEDULE_LABEL } from '../utils';

export function ScheduleBadge({ schedule, sx }) {
  const tone = SCHEDULE_TONE[schedule] || SCHEDULE_TONE.ENDED;
  return (
    <Box
      sx={{
        display: 'inline-block',
        fontWeight: 700,
        borderRadius: 1.5,
        px: 1,
        py: 0.2,
        fontSize: 11,
        bgcolor: tone.bg,
        color: tone.color,
        ...sx
      }}
    >
      {SCHEDULE_LABEL[schedule] || '—'}
    </Box>
  );
}

// Cột Trạng thái chỉ để xem; bật / tắt nằm trong menu ⋯ của dòng (giống trang Sản phẩm, Danh mục)
function StatusBadge({ promotion }) {
  const on = isRunning(promotion);
  return (
    <Box
      sx={{
        display: 'inline-block',
        mt: 0.5,
        px: 1.5,
        py: 0.35,
        borderRadius: 1.75,
        fontSize: 13,
        fontWeight: 600,
        bgcolor: on ? '#E7F6F1' : '#F0F2F4',
        color: on ? '#168B70' : '#75869F'
      }}
    >
      {promotion.schedule === 'ENDED' ? 'Đã kết thúc' : on ? 'Đang bật' : 'Đang tắt'}
    </Box>
  );
}

// Menu ⋯ của một dòng: bật / tắt (hỏi xác nhận trong actions.toggle), kết thúc sớm, xóa
function RowMenu({ promotion, actions }) {
  const [anchor, setAnchor] = useState(null);
  const close = () => setAnchor(null);
  const run = (fn) => () => {
    close();
    fn(promotion);
  };
  const turningOff = isActive(promotion);
  const itemSx = { fontSize: 13.5, fontWeight: 600, py: 1, borderRadius: 1.5 };
  return (
    <>
      <Action title="Tùy chọn khác" onClick={(e) => setAnchor(e.currentTarget)}>
        <EllipsisOutlined style={{ fontSize: 17 }} />
      </Action>
      <Menu
        anchorEl={anchor}
        open={Boolean(anchor)}
        onClose={close}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }}
        transformOrigin={{ vertical: 'top', horizontal: 'right' }}
        slotProps={{ paper: { sx: { borderRadius: 3, boxShadow: '0 4px 16px rgba(0,0,0,0.08)', p: 0.5 } } }}
      >
        <MenuItem onClick={run(actions.toggle)} sx={{ ...itemSx, color: turningOff ? '#B45309' : '#168B70' }}>
          <ListItemIcon sx={{ color: 'inherit' }}>{turningOff ? <PauseCircleOutlined /> : <CheckCircleOutlined />}</ListItemIcon>
          {turningOff ? 'Tắt khuyến mãi' : 'Bật khuyến mãi'}
        </MenuItem>
        {promotion.canEndEarly && (
          <MenuItem onClick={run(actions.endEarly)} sx={{ ...itemSx, color: C.discount }}>
            <ListItemIcon sx={{ color: 'inherit' }}>
              <StopOutlined />
            </ListItemIcon>
            Kết thúc sớm
          </MenuItem>
        )}
        {promotion.canDelete && (
          <MenuItem onClick={run(actions.remove)} sx={{ ...itemSx, color: C.danger }}>
            <ListItemIcon sx={{ color: 'inherit' }}>
              <DeleteOutlined />
            </ListItemIcon>
            Xóa
          </MenuItem>
        )}
      </Menu>
    </>
  );
}

function UsageBar({ used = 0, limit }) {
  const percent = Math.min(100, (used / limit) * 100);
  return (
    <Box sx={{ maxWidth: 170 }}>
      <Box sx={{ display: 'flex', justifyContent: 'space-between', gap: 1 }}>
        <Typography sx={{ fontSize: 12.5, fontWeight: 600, color: C.text }}>
          {used}/{limit} lượt
        </Typography>
        <Typography sx={{ fontSize: 11.5, color: C.muted }}>{Math.round(percent)}%</Typography>
      </Box>
      <Box sx={{ mt: 0.75, height: 6, borderRadius: 3, bgcolor: C.border, overflow: 'hidden' }}>
        <Box sx={{ width: `${percent}%`, height: '100%', bgcolor: percent >= 100 ? C.error : percent >= 80 ? '#F59E0B' : '#67E8F9' }} />
      </Box>
    </Box>
  );
}

function Action({ title, hover = '#0F172A', onClick, children }) {
  return (
    <Tooltip title={title}>
      <IconButton size="small" onClick={onClick} sx={{ color: C.muted, p: 0.75, '&:hover': { color: hover, bgcolor: 'transparent' } }}>
        {children}
      </IconButton>
    </Tooltip>
  );
}

const tableSx = {
  minWidth: 1100,
  tableLayout: 'fixed',
  '& th': {
    color: C.muted,
    fontSize: PAGE_TYPE.th,
    fontWeight: 700,
    textTransform: 'uppercase',
    letterSpacing: 0.5,
    py: 1.75,
    borderBottom: `1px solid ${C.borderLight}`
  },
  '& td': { borderColor: C.borderLight, py: 2, fontSize: PAGE_TYPE.td, color: C.text }
};

const small = { fontSize: PAGE_TYPE.tdSub, color: C.subtle };

// Bảng danh sách khuyến mãi; mã giảm giá online có thêm cột Áp dụng và Lượt dùng
export default function PromotionTable({ kind, rows, startIndex, actions, onView }) {
  const voucher = kind === 'ORDER';
  return (
    <TableContainer sx={{ overflowX: 'auto' }}>
      <Table sx={tableSx}>
        <TableHead>
          <TableRow>
            <TableCell align="center" sx={{ pl: 3, width: '5%' }}>
              STT
            </TableCell>
            <TableCell sx={{ width: '14%' }}>Tên khuyến mãi</TableCell>
            <TableCell sx={{ width: '10%' }}>Mức giảm</TableCell>
            <TableCell sx={{ width: '14%' }}>Thời gian</TableCell>
            {voucher && <TableCell sx={{ width: '18%' }}>Áp dụng</TableCell>}
            {voucher && <TableCell sx={{ width: '18%' }}>Lượt dùng</TableCell>}
            <TableCell sx={{ width: '12%' }}>Trạng thái</TableCell>
            <TableCell align="center" sx={{ pr: 3, width: '9%' }}>
              Thao tác
            </TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {rows.length === 0 ? (
            <TableRow>
              <TableCell colSpan={voucher ? 8 : 6} align="center" sx={{ py: 6 }}>
                <Typography sx={{ color: C.muted, fontSize: 14 }}>Không có chương trình khuyến mãi nào phù hợp.</Typography>
              </TableCell>
            </TableRow>
          ) : (
            rows.map((p, index) => (
              // Bấm vào dòng (hoặc Enter) là xem chi tiết, không cần icon mắt
              <TableRow
                key={p.promotionId}
                hover
                tabIndex={0}
                role="link"
                aria-label={`Xem chi tiết ${p.name}`}
                onClick={() => onView(p)}
                onKeyDown={(e) => e.key === 'Enter' && onView(p)}
                sx={{
                  cursor: 'pointer',
                  '&:hover': { bgcolor: '#FAFCFE' },
                  '&:focus-visible': { outline: `2px solid ${C.cyan}`, outlineOffset: '-2px' }
                }}
              >
                <TableCell align="center" sx={{ pl: 3, color: `${C.muted} !important`, fontWeight: 600 }}>
                  {startIndex + index + 1}
                </TableCell>
                <TableCell>
                  <Typography sx={{ fontWeight: 800, fontSize: PAGE_TYPE.td, overflowWrap: 'anywhere' }}>{p.name}</Typography>
                  {p.description && (
                    <Typography
                      sx={{
                        ...small,
                        mt: 0.25,
                        display: '-webkit-box',
                        WebkitLineClamp: 2,
                        WebkitBoxOrient: 'vertical',
                        overflow: 'hidden'
                      }}
                    >
                      {p.description}
                    </Typography>
                  )}
                </TableCell>
                <TableCell>
                  <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 600 }}>{discountText(p)}</Typography>
                  {capText(p) && <Typography sx={small}>{capText(p)}</Typography>}
                </TableCell>
                <TableCell>
                  <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 600 }}>{formatDateTime(p.startDate)}</Typography>
                  <Typography sx={small}>đến {formatDateTime(p.endDate)}</Typography>
                  <ScheduleBadge schedule={p.schedule} sx={{ mt: 0.35 }} />
                </TableCell>
                {voucher && (
                  <TableCell>
                    <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 600 }}>Đơn hàng online</Typography>
                    <Typography sx={small}>Đơn từ {money(p.minOrderValue)}</Typography>
                  </TableCell>
                )}
                {voucher && (
                  <TableCell>
                    <UsageBar used={p.usedCount} limit={p.usageLimit} />
                  </TableCell>
                )}
                <TableCell>
                  <StatusBadge promotion={p} />
                </TableCell>
                {/* Nút thao tác / menu ⋯ không làm mở chi tiết */}
                <TableCell align="center" sx={{ pr: 3 }} onClick={(e) => e.stopPropagation()} onKeyDown={(e) => e.stopPropagation()}>
                  <Stack direction="row" spacing={0.5} sx={{ justifyContent: 'center' }}>
                    <Action title="Chỉnh sửa" onClick={() => actions.edit(p)}>
                      <EditOutlined style={{ fontSize: 17 }} />
                    </Action>
                    <RowMenu promotion={p} actions={actions} />
                  </Stack>
                </TableCell>
              </TableRow>
            ))
          )}
        </TableBody>
      </Table>
    </TableContainer>
  );
}
