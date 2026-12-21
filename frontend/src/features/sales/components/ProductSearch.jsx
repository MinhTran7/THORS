import { useEffect, useMemo, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { Box, ClickAwayListener, IconButton, InputAdornment, TextField, Typography } from '@mui/material';
import { ScanOutlined, SearchOutlined, ShoppingCartOutlined } from '@ant-design/icons';
import { C } from '../theme';
import { BARCODE_PATTERN, SEARCH_MAX_RESULTS, SEARCH_MIN_CHARS, TYPING_CODE_PATTERN } from '../constants';
import { money, normalizeCode, searchText } from '../utils';

// Máy quét gõ mỗi phím cách nhau vài chục ms rồi Enter; người gõ thì chậm hơn. Chữ gõ vào ô được giữ lại tối đa
// SCAN_GAP_MS: có phím tiếp theo sát sau thì gom tiếp, chuỗi nhanh kết thúc bằng Enter (đủ SCAN_MIN_LENGTH ký tự)
// là mã quét, thêm thẳng vào hóa đơn mà không hiện vào ô; không thì đưa chữ vào ô như bình thường
const SCAN_GAP_MS = 60;
const SCAN_MIN_LENGTH = 4;
// Phím bổ trợ: không gõ ra chữ, không làm ngắt chuỗi phím của máy quét
const MODIFIER_KEYS = new Set([
  'Shift',
  'CapsLock',
  'Control',
  'Alt',
  'AltGraph',
  'Meta',
  'OS',
  'NumLock',
  'ScrollLock',
  'Fn',
  'Unidentified'
]);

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
export default function ProductSearch({ codes, onScan, onOpenCamera, onInfo }) {
  const [search, setSearch] = useState('');
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const listRef = useRef(null);
  const inputRef = useRef(null);
  // Các phím đang gom (chưa đưa vào ô): { text, start, end, timer } — start / end là vùng chọn lúc bắt đầu gom
  const burst = useRef(null);

  useEffect(() => () => clearTimeout(burst.current?.timer), []);

  // Đưa các phím đang gom vào ô (người gõ), đặt con trỏ sau chữ vừa đưa vào
  function flushBurst() {
    const b = burst.current;
    if (!b) return;
    clearTimeout(b.timer);
    burst.current = null;
    flushSync(() => {
      setSearch((prev) => (prev.slice(0, b.start) + b.text + prev.slice(b.end)).slice(0, 40));
      setActive(0);
      setOpen(true);
    });
    const caret = b.start + b.text.length;
    inputRef.current?.setSelectionRange(caret, caret);
  }

  const results = useMemo(() => findCodes(codes, search), [codes, search]);
  const current = results[active];

  useEffect(() => {
    listRef.current?.children[active]?.scrollIntoView({ block: 'nearest' });
  }, [active, open]);

  // Thêm sản phẩm, thành công thì xóa ô tìm kiếm. Quét / gõ mã vạch (byCode) thì luôn xóa, kể cả khi không thêm được
  // (thông báo đã nói lý do), để lần quét sau không bị gõ nối vào mã cũ
  async function add(code, byCode = false) {
    if (byCode) {
      setSearch('');
      setOpen(false);
    }
    const result = await onScan(code);
    if (result.ok) {
      setSearch('');
      setOpen(false);
    }
  }

  // Phím lên/xuống để chọn, Enter để thêm, Esc để đóng danh sách
  function onKeyDown(e) {
    // Ký tự thường: gom lại, chưa đưa vào ô (có thể là máy quét)
    if (e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey && !e.nativeEvent.isComposing) {
      e.preventDefault();
      const input = inputRef.current;
      const b = burst.current ?? { text: '', start: input?.selectionStart ?? search.length, end: input?.selectionEnd ?? search.length };
      clearTimeout(b.timer);
      b.text += e.key;
      b.timer = setTimeout(flushBurst, SCAN_GAP_MS);
      burst.current = b;
      return;
    }
    // Enter / Tab (máy quét kết thúc mã bằng một trong hai) ngay sau một chuỗi phím nhanh: mã quét, thêm thẳng vào hóa đơn, ô tìm kiếm giữ nguyên
    if ((e.key === 'Enter' || e.key === 'Tab') && burst.current?.text.length >= SCAN_MIN_LENGTH) {
      e.preventDefault();
      clearTimeout(burst.current.timer);
      const code = burst.current.text;
      burst.current = null;
      onScan(code);
      return;
    }
    // Shift / CapsLock / Ctrl...: máy quét giữ Shift để gõ chữ hoa (T, H...), không làm ngắt chuỗi đang gom
    if (MODIFIER_KEYS.has(e.key)) return;
    // Phím khác (xóa, mũi tên, Enter của người gõ...): đưa chữ đang gom vào ô trước rồi mới xử lý
    flushBurst();
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      const step = e.key === 'ArrowDown' ? 1 : -1;
      setActive((i) => (results.length ? (i + step + results.length) % results.length : 0));
    } else if (e.key === 'Escape') {
      setOpen(false);
    } else if (e.key === 'Enter') {
      // Đọc từ ô (vừa đưa chữ đang gom vào nên state trong hàm này có thể chưa kịp mới)
      const keyword = normalizeCode(inputRef.current?.value ?? search);
      // Mã vạch: cả ô là mã, hoặc mã vừa quét nối sau chữ cũ còn trong ô (lấy mã cuối nếu có trong danh sách)
      const tail = keyword.match(/TH\d{6,}(?:-\d+)?$/)?.[0];
      const scanned = BARCODE_PATTERN.test(keyword) ? keyword : tail && codes.some((entry) => entry.code === tail) ? tail : null;
      const code = scanned ?? current?.code;
      if (!code) return;
      e.preventDefault();
      add(code, Boolean(scanned));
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
            inputRef={inputRef}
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
