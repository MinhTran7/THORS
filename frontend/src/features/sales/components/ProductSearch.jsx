import { useEffect, useMemo, useRef, useState } from 'react';
import { Box, ClickAwayListener, IconButton, InputAdornment, TextField, Typography } from '@mui/material';
import { ScanOutlined, SearchOutlined, ShoppingCartOutlined } from '@ant-design/icons';
import { C } from '../theme';
import { BARCODE_PATTERN, SEARCH_MAX_RESULTS, SEARCH_MIN_CHARS, TYPING_CODE_PATTERN } from '../constants';
import { money, normalizeCode, searchText } from '../utils';

// Tách chữ (đã bỏ dấu) thành các từ
const wordsOf = (value) =>
  searchText(value)
    .split(/[^a-z0-9]+/)
    .filter(Boolean);

// Sản phẩm khớp khi mọi từ khóa là đầu của một từ trong tên, màu hoặc size
function matches(entry, keywords) {
  const words = wordsOf(`${entry.productName} ${entry.color} ${entry.size}`);
  return keywords.every((key) => words.some((word) => word.startsWith(key)));
}

// Tìm theo mã vạch đúng hoặc theo tên; còn hàng xếp trước
function findCodes(codes, search) {
  const code = normalizeCode(search);
  const exact = codes.find((entry) => entry.code === code);
  if (exact) return [exact];
  if (TYPING_CODE_PATTERN.test(code)) return [];
  const keywords = wordsOf(search);
  if (keywords.join('').length < SEARCH_MIN_CHARS) return [];
  return codes
    .filter((entry) => matches(entry, keywords))
    .sort((a, b) => (b.stock > 0) - (a.stock > 0))
    .slice(0, SEARCH_MAX_RESULTS);
}

// Ô tìm kiếm / quét mã sản phẩm, chọn bằng chuột hoặc phím mũi tên
export default function ProductSearch({ codes, onScan, onPrefetch, onOpenCamera, onInfo }) {
  const [search, setSearch] = useState('');
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const listRef = useRef(null);

  const results = useMemo(() => findCodes(codes, search), [codes, search]);
  const current = results[active];

  useEffect(() => {
    listRef.current?.children[active]?.scrollIntoView({ block: 'nearest' });
  }, [active, open]);

  useEffect(() => {
    if (current) onPrefetch(current.code, current.productId);
  }, [current, onPrefetch]);

  // Thêm sản phẩm, thành công thì xóa ô tìm kiếm
  async function add(code) {
    const result = await onScan(code);
    if (result.ok) {
      setSearch('');
      setOpen(false);
    }
  }

  // Phím lên/xuống để chọn, Enter để thêm, Esc để đóng danh sách
  function onKeyDown(e) {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      const step = e.key === 'ArrowDown' ? 1 : -1;
      setActive((i) => (results.length ? (i + step + results.length) % results.length : 0));
    } else if (e.key === 'Escape') {
      setOpen(false);
    } else if (e.key === 'Enter') {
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
                  onInfo={() => onInfo(entry)}
                />
              ))}
            </Box>
          )}
        </Box>
      </ClickAwayListener>
    </Box>
  );
}

// Một dòng kết quả tìm kiếm; bấm vào ảnh để xem thông tin sản phẩm, bấm chỗ khác để thêm vào hóa đơn
function CodeOption({ entry, selected, onHover, onClick, onInfo }) {
  const isOut = entry.stock <= 0;
  // Đang có khuyến mãi sản phẩm: hiện thêm giá gốc gạch ngang
  const discounted = entry.price != null && Number(entry.originalPrice) > Number(entry.price);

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
        title="Xem thông tin sản phẩm"
        onClick={(e) => {
          e.stopPropagation();
          onInfo();
        }}
        sx={{
          cursor: 'zoom-in',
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
      <Box sx={{ textAlign: 'right', flexShrink: 0 }}>
        {entry.price != null && (
          <Typography sx={{ fontSize: 13, fontWeight: 700, color: C.text }}>
            {discounted && (
              <Box component="span" sx={{ mr: 0.75, fontSize: 11.5, fontWeight: 400, color: C.subtle, textDecoration: 'line-through' }}>
                {money(entry.originalPrice)}
              </Box>
            )}
            {money(entry.price)}
          </Typography>
        )}{' '}
      </Box>
    </Box>
  );
}
