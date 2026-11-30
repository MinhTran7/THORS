import { useEffect, useMemo, useRef, useState } from 'react';
import { Box, ClickAwayListener, IconButton, InputAdornment, TextField, Typography } from '@mui/material';
import { ScanOutlined, SearchOutlined, ShoppingCartOutlined } from '@ant-design/icons';
import { C } from '../theme';
import { BARCODE_PATTERN, normalizeCode, searchText } from '../utils';

const MAX_RESULTS = 50; // hiện khoảng 8 dòng, còn lại cuộn
const MIN_CHARS = 2;
const TYPING_CODE = /^TH\d*$/; // "TH", "TH000…": đang gõ mã, chưa đủ mã thì không gợi ý theo tên

const wordsOf = (value) =>
  searchText(value)
    .split(/[^a-z0-9]+/)
    .filter(Boolean);

// Mỗi từ khóa phải là đầu của một từ trong tên/màu/size ("dep" khớp "Dép")
function matches(entry, keywords) {
  const words = wordsOf(`${entry.productName} ${entry.color} ${entry.size}`);
  return keywords.every((key) => words.some((word) => word.startsWith(key)));
}

// Biến thể khớp theo tên/màu/size, còn hàng xếp trước.
// Mã vạch phải gõ đúng cả mã mới ra biến thể đó (không tìm theo một phần mã)
function findCodes(codes, search) {
  const code = normalizeCode(search);
  const exact = codes.find((entry) => entry.code === code);
  if (exact) return [exact];
  if (TYPING_CODE.test(code)) return [];
  const keywords = wordsOf(search);
  if (keywords.join('').length < MIN_CHARS) return [];
  return codes
    .filter((entry) => matches(entry, keywords))
    .sort((a, b) => (b.stock > 0) - (a.stock > 0))
    .slice(0, MAX_RESULTS);
}

// Ô tìm sản phẩm theo tên hoặc mã vạch biến thể (TH…): bấm chọn hoặc ↑ ↓ + Enter là thêm thẳng vào hóa đơn
export default function ProductSearch({ codes, onScan, onPrefetch, onOpenCamera }) {
  const [search, setSearch] = useState('');
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const listRef = useRef(null);

  const results = useMemo(() => findCodes(codes, search), [codes, search]);
  const current = results[active];

  // ↑ ↓ tới dòng ngoài vùng nhìn thấy thì cuộn danh sách theo
  useEffect(() => {
    listRef.current?.children[active]?.scrollIntoView({ block: 'nearest' });
  }, [active, open]);

  // Biến thể đang chọn: tải sẵn giá và tồn, để bấm chọn hoặc Enter là vào hóa đơn ngay
  useEffect(() => {
    if (current) onPrefetch(current.code, current.productId);
  }, [current, onPrefetch]);

  async function add(code) {
    const result = await onScan(code);
    if (result.ok) {
      setSearch('');
      setOpen(false);
    }
  }

  function onKeyDown(e) {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      const step = e.key === 'ArrowDown' ? 1 : -1;
      setActive((i) => (results.length ? (i + step + results.length) % results.length : 0));
    } else if (e.key === 'Escape') {
      setOpen(false);
    } else if (e.key === 'Enter') {
      // Biến thể đang chọn, hoặc mã đầy đủ dạng TH… chưa có trong danh sách (mã vừa tạo chưa tải về)
      const keyword = normalizeCode(search);
      const code = current?.code ?? (BARCODE_PATTERN.test(keyword) ? keyword : null);
      if (!code) return;
      e.preventDefault();
      add(code);
    }
  }

  return (
    <Box sx={{ display: 'flex', gap: 1.5, mb: 2 }}>
      <ClickAwayListener onClickAway={() => setOpen(false)}>
        <Box sx={{ position: 'relative', flex: 1 }}>
          <TextField
            fullWidth
            size="small"
            placeholder="Tìm theo tên hoặc quét mã sản phẩm"
            value={search}
            onFocus={() => setOpen(true)}
            onChange={(e) => {
              setSearch(e.target.value);
              setActive(0);
              setOpen(true);
            }}
            onKeyDown={onKeyDown}
            slotProps={{
              htmlInput: { maxLength: 40, autoComplete: 'off', spellCheck: false },
              input: {
                startAdornment: (
                  <InputAdornment position="start">
                    <SearchOutlined style={{ color: C.subtle, fontSize: 16 }} />
                  </InputAdornment>
                ),
                endAdornment: (
                  <InputAdornment position="end">
                    <IconButton
                      size="small"
                      aria-label="Quét mã bằng camera"
                      title="Có máy quét: cứ bóp cò là thêm vào hóa đơn. Không có máy quét: bấm để quét bằng camera."
                      onClick={onOpenCamera}
                    >
                      <ScanOutlined style={{ color: C.muted, fontSize: 18 }} />
                    </IconButton>
                  </InputAdornment>
                )
              }
            }}
            sx={{
              bgcolor: C.surface,
              '& .MuiOutlinedInput-root': {
                borderRadius: 2.5,
                height: 42,
                '& fieldset, &:hover fieldset': { borderColor: C.border },
                '&.Mui-focused fieldset': { borderColor: C.cyan }
              }
            }}
          />

          {open && results.length > 0 && (
            <Box
              ref={listRef}
              sx={{
                position: 'absolute',
                top: 48,
                left: 0,
                right: 0,
                zIndex: 20,
                bgcolor: C.surface,
                border: `1px solid ${C.border}`,
                borderRadius: 2.5,
                boxShadow: '0 10px 24px rgba(15, 23, 42, 0.12)',
                maxHeight: 460,
                overflowY: 'auto'
              }}
            >
              {results.map((entry, index) => (
                <CodeOption
                  key={entry.code}
                  entry={entry}
                  selected={index === active}
                  onHover={() => setActive(index)}
                  onClick={() => add(entry.code)}
                />
              ))}
            </Box>
          )}
        </Box>
      </ClickAwayListener>
    </Box>
  );
}

// Một biến thể trong gợi ý: ảnh, tên, mã · màu · size, số có thể bán; hết hàng thì mờ
function CodeOption({ entry, selected, onHover, onClick }) {
  const isOut = entry.stock <= 0;

  return (
    <Box
      onClick={onClick}
      onMouseMove={selected ? undefined : onHover}
      sx={{
        display: 'flex',
        alignItems: 'center',
        gap: 1.25,
        px: 1.5,
        py: 1,
        cursor: 'pointer',
        opacity: isOut ? 0.55 : 1,
        bgcolor: selected ? C.borderLight : 'transparent'
      }}
    >
      <Box
        sx={{
          width: 40,
          height: 40,
          borderRadius: 1.5,
          bgcolor: C.bg,
          border: `1px solid ${C.border}`,
          flexShrink: 0,
          overflow: 'hidden',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center'
        }}
      >
        {entry.image ? (
          <Box component="img" src={entry.image} alt={entry.productName} sx={{ width: '100%', height: '100%', objectFit: 'cover' }} />
        ) : (
          <ShoppingCartOutlined style={{ fontSize: 16, color: C.faint }} />
        )}
      </Box>
      <Box sx={{ flex: 1, minWidth: 0 }}>
        <Typography
          sx={{ fontSize: 13, fontWeight: 700, color: C.text, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}
        >
          {entry.productName}
        </Typography>
        <Typography sx={{ fontSize: 11.5, color: C.subtle }}>
          <Box component="span" sx={{ fontFamily: 'monospace', color: C.body, fontWeight: 600 }}>
            {entry.code}
          </Box>
          {[entry.color, entry.size].filter(Boolean).map((part) => ` · ${part}`)}
        </Typography>
      </Box>
      <Typography sx={{ fontSize: 11.5, color: isOut ? C.error : C.muted, flexShrink: 0 }}>
        {isOut ? 'Hết hàng' : `Tồn: ${entry.stock}`}
      </Typography>
    </Box>
  );
}
