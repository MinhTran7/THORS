import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link as RouterLink, Outlet, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { Box, GlobalStyles, Menu, MenuItem } from '@mui/material';
import { keyframes } from '@emotion/react';
import { ThemeProvider } from '@mui/material/styles';
import { useAuth } from 'features/auth/AuthProvider';
import { homeFor } from 'features/auth/validation';
import { STORE_NAME } from 'features/account/constants';
import { api } from 'services/http';
import { categoryTree, descendantsOf } from 'features/shop/ShopCommon';
import { aboutLines, useWebsiteSettings } from 'features/website/websiteSettings';
import StoreSearch from 'features/shop/StoreSearch';
import StoreNotificationBell from 'features/notification/StoreNotificationBell';
import { ThorsLogo } from 'features/auth/components/ShopAuthArt';
import ImageSearchButton from 'features/imagesearch/ImageSearchButton';
import PendingCartHandler from 'features/shop/PendingCartHandler';
import { C, FONT_URL, LOGO_FONT, SANS, Icon, container, countBadgeSx, iconBtnSx, linkSx } from 'features/shop/storeTheme';

/**
 * Khung giao diện cửa hàng cho khách: thanh thông báo + header + footer kiểu thời trang tối giản.
 * Dùng cho trang chủ, chi tiết sản phẩm, giỏ hàng, đặt hàng, đặt hàng thành công (xem OptionalLayout).
 * Nội dung trang nằm ở <Outlet />.
 */

// Nạp font một lần
function useStoreFonts() {
  useEffect(() => {
    if (document.querySelector(`link[href="${FONT_URL}"]`)) return;
    const link = document.createElement('link');
    link.rel = 'stylesheet';
    link.href = FONT_URL;
    document.head.appendChild(link);
  }, []);
}

// Đổi màu chính (nút, link MUI) sang đen và font sang Be Vietnam Pro cho các trang bên trong
function storeTheme(outer) {
  if (!outer?.palette || !outer?.typography) return outer;
  const typography = Object.fromEntries(
    Object.entries(outer.typography).map(([key, value]) => [
      key,
      value && typeof value === 'object' && 'fontFamily' in value ? { ...value, fontFamily: SANS } : value
    ])
  );
  return {
    ...outer,
    palette: {
      ...outer.palette,
      primary: { ...outer.palette.primary, main: C.ink, light: '#3A3A3A', dark: '#000000', contrastText: '#FFFFFF' }
    },
    typography: { ...typography, fontFamily: SANS }
  };
}

// Theme chung của app dùng biến CSS (--palette-primary-*) và nút chính màu xanh ngọc cố định (themes/overrides/Button.js).
// Khi đang ở giao diện cửa hàng thì đổi sang tông cửa hàng: màu chủ đạo đỏ đô, nút vuông — áp cả cho hộp thoại (Dialog) vì nằm ngoài <main>.
// Rời khỏi giao diện cửa hàng (vào trang quản lý) thì khối này bị gỡ, màu quay về như cũ.
const STOREFRONT_GLOBALS = {
  'html:root': {
    '--palette-primary-main': C.primary,
    '--palette-primary-mainChannel': '138 43 43',
    '--palette-primary-dark': C.primaryDark,
    '--palette-primary-darkChannel': '110 31 31',
    '--palette-primary-light': '#A84A4A',
    '--palette-primary-lightChannel': '168 74 74',
    '--palette-primary-lighter': C.sand,
    '--palette-primary-contrastText': '#FFFFFF'
  },
  // MUI mới không còn class .MuiButton-containedPrimary, nên chọn theo cặp class variant + color.
  // Kiểu giống nút "MUA HÀNG" ở giỏ hàng: nền đỏ đô, chữ trắng in hoa, góc vuông.
  'html body .MuiButton-contained.MuiButton-colorPrimary, html body .MuiButton-containedPrimary': {
    backgroundColor: C.primary,
    color: '#FFFFFF',
    borderRadius: 0,
    boxShadow: 'none',
    fontWeight: 600,
    letterSpacing: '0.04em',
    textTransform: 'uppercase',
    '&::after': { borderRadius: 0 },
    '&:hover': { backgroundColor: C.primaryDark, boxShadow: 'none' },
    '&.Mui-disabled': { backgroundColor: '#D9C3C0', color: '#FFFFFF' }
  },
  'html body .MuiButton-outlined.MuiButton-colorPrimary, html body .MuiButton-outlinedPrimary': {
    borderColor: C.primary,
    color: C.primary,
    borderRadius: 0,
    fontWeight: 600,
    letterSpacing: '0.04em',
    textTransform: 'uppercase',
    '&::after': { borderRadius: 0 },
    '&:hover': { borderColor: C.primary, backgroundColor: '#F6ECEA' }
  },
  'html body .MuiButton-text.MuiButton-colorPrimary, html body .MuiButton-textPrimary': {
    color: C.primary,
    '&:hover': { backgroundColor: '#F6ECEA' }
  }
};

function useCartCount(enabled) {
  const [count, setCount] = useState(0);
  const refresh = useCallback(async () => {
    try {
      const data = await api('/cart');
      setCount((data.items || []).reduce((sum, item) => sum + Number(item.quantity || 0), 0));
    } catch {
      // Không lấy được giỏ hàng thì giữ nguyên số hiện tại
    }
  }, []);
  useEffect(() => {
    if (!enabled) return undefined;
    refresh();
    window.addEventListener('thors:cart-changed', refresh);
    return () => window.removeEventListener('thors:cart-changed', refresh);
  }, [enabled, refresh]);
  return enabled ? count : 0;
}

// 3 menu xổ xuống trên header (kiểu Santino). Mỗi menu: link "Tất cả ...", các danh mục, lối tắt bên phải.
const MEGA_MENUS = [
  {
    key: 'products',
    label: 'Sản phẩm',
    allLabel: 'Tất cả sản phẩm',
    allTo: '/shop/category/all',
    categoryTo: (id) => `/shop/category/${id}`
  },
  {
    key: 'new',
    label: 'Hàng mới',
    allLabel: 'Tất cả hàng mới về',
    allTo: '/shop/new-arrivals',
    categoryTo: (id) => `/shop/new-arrivals?category=${id}`
  },
  {
    key: 'sale',
    label: 'Sale',
    accent: true,
    allLabel: 'Tất cả hàng đang giảm giá',
    allTo: '/shop/sale',
    categoryTo: (id) => `/shop/sale?category=${id}`
  }
];

function MegaMenu({ menu, categories, open, onClose, onEnter, onLeave }) {
  // Hàng ngang trên cùng: danh mục lớn. Rê chuột (hoặc chạm) vào danh mục lớn thì bên dưới hiện các danh mục con,
  // mỗi danh mục con là một cột, các danh mục cháu nằm dưới cột đó (vd Giày nữ -> Giày cao gót, Giày Thể Thao Nữ).
  const tree = useMemo(() => categoryTree(categories), [categories]);
  const [activeId, setActiveId] = useState(null);
  const lastPointer = useRef('mouse');
  if (!open || !menu) return null;
  const active = tree.find((c) => c.categoryId === activeId) || tree[0];

  const subLink = { ...linkSx, display: 'block', py: 0.6, fontSize: 15, color: C.muted, '&:hover': { color: C.ink } };
  return (
    <Box
      id={`mega-${menu.key}`}
      onPointerEnter={(e) => e.pointerType === 'mouse' && onEnter()}
      onPointerLeave={(e) => e.pointerType === 'mouse' && onLeave()}
      onPointerDown={(e) => {
        lastPointer.current = e.pointerType;
      }}
      onClick={(e) => {
        if (e.target.closest('a') && !e.defaultPrevented) onClose();
      }}
      sx={{
        position: 'absolute',
        top: '100%',
        left: 0,
        right: 0,
        bgcolor: '#FFFFFF',
        borderTop: `1px solid ${C.line}`,
        boxShadow: '0 12px 24px rgba(0,0,0,.08)',
        zIndex: 30,
        maxHeight: 'calc(100vh - 120px)',
        overflowY: 'auto'
      }}
    >
      <Box sx={{ ...container, py: { xs: 3, md: 4 }, display: 'flex', flexWrap: 'wrap', gap: { xs: 3, md: 6 } }}>
        <Box sx={{ flex: 1, minWidth: 0 }}>
          <Box
            component={RouterLink}
            to={menu.allTo}
            sx={{ ...linkSx, display: 'inline-block', fontSize: 17, fontWeight: 600, color: C.muted, mb: 1.5 }}
          >
            {menu.allLabel}
          </Box>

          {/* Hàng ngang: danh mục lớn (điện thoại thì vuốt ngang) */}
          <Box
            component="ul"
            sx={{
              listStyle: 'none',
              m: 0,
              p: 0,
              display: 'flex',
              flexWrap: { xs: 'nowrap', md: 'wrap' },
              overflowX: { xs: 'auto', md: 'visible' },
              columnGap: { xs: 3, md: 4 },
              borderBottom: `1px solid ${C.line}`
            }}
          >
            {tree.map((c) => {
              const isActive = active?.categoryId === c.categoryId;
              const hasKids = c.children.length > 0;
              return (
                <Box component="li" key={c.categoryId} sx={{ flexShrink: 0 }}>
                  <Box
                    component={RouterLink}
                    to={menu.categoryTo(c.categoryId)}
                    aria-haspopup={hasKids ? 'true' : undefined}
                    aria-expanded={hasKids ? isActive : undefined}
                    onPointerEnter={(e) => e.pointerType === 'mouse' && setActiveId(c.categoryId)}
                    onFocus={() => setActiveId(c.categoryId)}
                    onClick={(e) => {
                      // Màn hình cảm ứng: chạm lần đầu để xem danh mục con, chạm lần nữa mới mở trang
                      if (lastPointer.current !== 'mouse' && hasKids && !isActive) {
                        e.preventDefault();
                        setActiveId(c.categoryId);
                      }
                    }}
                    sx={{
                      ...linkSx,
                      display: 'block',
                      py: 1.25,
                      mb: '-1px',
                      fontSize: 16,
                      fontWeight: 600,
                      whiteSpace: 'nowrap',
                      color: isActive ? C.accent : C.ink,
                      borderBottom: '2px solid',
                      borderColor: isActive ? C.accent : 'transparent'
                    }}
                  >
                    {c.categoryName}
                  </Box>
                </Box>
              );
            })}
          </Box>

          {/* Danh mục con của danh mục đang trỏ: mỗi cột = 1 danh mục con + các danh mục cháu bên dưới */}
          {active && (
            <Box sx={{ pt: 3 }}>
              {active.children.length > 0 && (
                <Box
                  sx={{
                    display: 'grid',
                    gridTemplateColumns: { xs: 'repeat(2, minmax(0, 1fr))', md: 'repeat(4, minmax(0, 1fr))' },
                    columnGap: 4,
                    rowGap: 2.5
                  }}
                >
                  {active.children.map((sub) => (
                    <Box key={sub.categoryId} sx={{ minWidth: 0 }}>
                      <Box
                        component={RouterLink}
                        to={menu.categoryTo(sub.categoryId)}
                        sx={{ ...linkSx, display: 'block', py: 0.6, fontSize: 15, fontWeight: 700 }}
                      >
                        {sub.categoryName}
                      </Box>
                      {descendantsOf(sub).map((leaf) => (
                        <Box key={leaf.categoryId} component={RouterLink} to={menu.categoryTo(leaf.categoryId)} sx={subLink}>
                          {leaf.categoryName}
                        </Box>
                      ))}
                    </Box>
                  ))}
                </Box>
              )}
            </Box>
          )}
        </Box>
      </Box>
    </Box>
  );
}

const slideIn = keyframes`
  from { clip-path: inset(0 0 0 100%); opacity: .4; }
  to { clip-path: inset(0 0 0 0); opacity: 1; }
`;

function StoreHeader({ categories }) {
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const [params] = useSearchParams();
  const { account, logout } = useAuth();
  const query = pathname === '/shop/category/all' ? params.get('q') || '' : '';
  const isCustomer = account?.role === 'CUSTOMER';
  const cartCount = useCartCount(isCustomer);
  const { search } = useLocation();
  // Thanh tìm kiếm trượt ra đè lên menu + logo; chuyển trang (tìm xong, mở sản phẩm) thì tự đóng
  const [searchOpen, setSearchOpen] = useState(false);
  useEffect(() => setSearchOpen(false), [pathname, search]);
  // Bấm ra ngoài thanh tìm kiếm (và khung gợi ý) thì đóng luôn, không cần nút X
  const searchBoxRef = useRef(null);
  useEffect(() => {
    if (!searchOpen) return undefined;
    const onDown = (e) => {
      // Bấm trong hộp thoại mở từ thanh tìm kiếm (vd tìm bằng ảnh) thì không đóng, kẻo hộp thoại mất theo
      if (e.target.closest?.('.MuiDialog-root')) return;
      if (!searchBoxRef.current?.contains(e.target)) setSearchOpen(false);
    };
    document.addEventListener('pointerdown', onDown);
    return () => document.removeEventListener('pointerdown', onDown);
  }, [searchOpen]);
  const [menuAnchor, setMenuAnchor] = useState(null);

  // Menu xổ xuống (Sản phẩm / Hàng mới / Sale): mở khi rê chuột hoặc bấm, đóng khi rời chuột, nhấn Esc hoặc chuyển trang
  const [openKey, setOpenKey] = useState(null);
  const closeTimer = useRef(null);
  const openMega = (key) => {
    clearTimeout(closeTimer.current);
    setOpenKey(key);
  };
  const leaveMega = () => {
    clearTimeout(closeTimer.current);
    closeTimer.current = setTimeout(() => setOpenKey(null), 150);
  };
  useEffect(() => setOpenKey(null), [pathname]);
  useEffect(() => {
    if (!openKey) return undefined;
    const onKey = (e) => e.key === 'Escape' && setOpenKey(null);
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [openKey]);
  useEffect(() => () => clearTimeout(closeTimer.current), []);



  const go = (to) => {
    setMenuAnchor(null);
    navigate(to);
  };

  const signOut = async () => {
    setMenuAnchor(null);
    try {
      await logout();
    } finally {
      navigate('/', { replace: true });
    }
  };

  const menuItems = isCustomer
    ? [
        // Đơn hàng nằm ngay trên header; thông báo xem ở chuông, khuyến mãi ở menu "Khuyến mãi"
        ['/profile', 'Tài khoản của tôi'],
        ['/addresses', 'Địa chỉ giao hàng'],
        ['/body-profile', 'Số đo của tôi']
      ]
    : [
        [homeFor(account?.role), 'Trang quản lý'],
        ['/profile', 'Tài khoản']
      ];

  return (
    <Box component="header" sx={{ position: 'sticky', top: 0, zIndex: 20, bgcolor: '#FFFFFF', borderBottom: `1px solid ${C.line}` }}>
      <Box
        sx={{
          ...container,
          position: 'relative',
          py: '18px',
          display: 'flex',
          flexWrap: 'wrap',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 2
        }}
      >
        {searchOpen && (
          // Trượt từ phải sang trái, che menu và logo; bấm ra ngoài, nút X hoặc Esc để đóng
          <Box
            ref={searchBoxRef}
            sx={{
              position: 'absolute',
              inset: 0,
              zIndex: 5,
              px: container.px,
              bgcolor: '#FFFFFF',
              display: 'flex',
              alignItems: 'center',
              gap: { xs: 1, sm: 2 },
              animation: `${slideIn} .28s ease-out`,
              '@media (prefers-reduced-motion: reduce)': { animation: 'none' }
            }}
          >
            <Box sx={{ flex: 1, minWidth: 0 }}>
              <StoreSearch categories={categories} initialQuery={query} autoFocus onClose={() => setSearchOpen(false)} />
            </Box>
            <Box component="button" type="button" aria-label="Đóng tìm kiếm" onClick={() => setSearchOpen(false)} sx={iconBtnSx}>
              <Icon>
                <path d="M6 6l12 12M18 6 6 18" />
              </Icon>
            </Box>
          </Box>
        )}
        <Box
          component="nav"
          aria-label="Danh mục chính"
          sx={{
            display: 'flex',
            gap: { xs: 2, sm: '28px' },
            fontSize: 14,
            fontWeight: 500,
            flex: { xs: '1 1 100%', md: '1 1 360px' },
            order: { xs: 3, md: 0 },
            flexWrap: { xs: 'nowrap', md: 'wrap' },
            overflowX: { xs: 'auto', md: 'visible' },
            whiteSpace: 'nowrap'
          }}
        >
          {MEGA_MENUS.map((m) => {
            const isOpen = openKey === m.key;
            const color = isOpen || m.accent ? C.accent : C.ink;
            return (
              // Bấm chữ = sang thẳng trang (Tất cả sản phẩm / Hàng mới về / Sale); rê chuột vẫn xổ menu danh mục;
              // mũi tên bên cạnh mở/đóng menu (cho điện thoại và bàn phím)
              <Box
                key={m.key}
                onPointerEnter={(e) => e.pointerType === 'mouse' && openMega(m.key)}
                onPointerLeave={(e) => e.pointerType === 'mouse' && leaveMega()}
                sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.25 }}
              >
                <Box
                  component={RouterLink}
                  to={m.allTo}
                  onClick={() => setOpenKey(null)}
                  sx={{
                    ...linkSx,
                    color,
                    textDecoration: isOpen ? 'underline' : 'none',
                    textUnderlineOffset: '6px'
                  }}
                >
                  {m.label}
                </Box>
                <Box
                  component="button"
                  type="button"
                  aria-label={`${isOpen ? 'Đóng' : 'Mở'} danh mục ${m.label}`}
                  aria-expanded={isOpen}
                  aria-controls={`mega-${m.key}`}
                  onClick={() => setOpenKey((k) => (k === m.key ? null : m.key))}
                  sx={{
                    p: 0.25,
                    border: 0,
                    bgcolor: 'transparent',
                    color,
                    cursor: 'pointer',
                    display: 'flex',
                    alignItems: 'center'
                  }}
                >
                  <Box component="span" sx={{ display: 'flex', transform: isOpen ? 'rotate(180deg)' : 'none', transition: 'transform .2s' }}>
                    <Icon size={14}>
                      <path d="M6 9l6 6 6-6" />
                    </Icon>
                  </Box>
                </Box>
              </Box>
            );
          })}
          <Box component={RouterLink} to="/promotions" sx={{ ...linkSx, color: C.teal, fontWeight: 600 }}>
            Khuyến mãi
          </Box>
        </Box>

        {/* Logo giống trang đăng nhập */}
        <Box
          component={RouterLink}
          to="/"
          aria-label={`${STORE_NAME} — Trang chủ`}
          sx={{ ...linkSx, display: 'inline-flex', alignItems: 'center', gap: 1.25, fontFamily: LOGO_FONT, fontSize: { xs: 22, sm: 30 }, letterSpacing: '0.12em', flex: '0 0 auto', '&:hover': { color: C.ink } }}
        >
          <ThorsLogo size={34} />
          <span>{STORE_NAME.toUpperCase()}</span>
        </Box>

        <Box
          sx={{ display: 'flex', gap: 0.5, justifyContent: 'flex-end', alignItems: 'center', flex: { xs: '0 0 auto', md: '1 1 200px' } }}
        >
          <Box
            component="button"
            type="button"
            aria-label="Tìm kiếm"
            aria-expanded={searchOpen}
            onClick={() => setSearchOpen((v) => !v)}
            sx={iconBtnSx}
          >
            <Icon>
              <circle cx="11" cy="11" r="7" />
              <path d="M20 20l-4-4" />
            </Icon>
          </Box>
          <ImageSearchButton />

          {isCustomer && <StoreNotificationBell />}

          {/* Đơn hàng: chỉ hiện khi khách đã đăng nhập */}
          {isCustomer && (
            <Box
              component={RouterLink}
              to="/orders"
              aria-label="Đơn hàng của tôi"
              aria-current={pathname.startsWith('/orders') ? 'page' : undefined}
              sx={{
                ...linkSx,
                display: 'flex',
                alignItems: 'center',
                gap: 0.75,
                height: 44,
                px: 1,
                fontSize: 14,
                fontWeight: 500,
                color: pathname.startsWith('/orders') ? C.accent : C.ink
              }}
            >
              <Icon>
                <path d="M6 3h12v18l-3-2-3 2-3-2-3 2z" />
                <path d="M9 8h6M9 12h6M9 16h3" />
              </Icon>
              <Box component="span" sx={{ display: { xs: 'none', md: 'inline' } }}>
                Đơn hàng
              </Box>
            </Box>
          )}

          {account ? (
            <>
              <Box
                component="button"
                type="button"
                aria-label="Tài khoản"
                aria-haspopup="menu"
                aria-expanded={Boolean(menuAnchor)}
                onClick={(e) => setMenuAnchor(e.currentTarget)}
                sx={iconBtnSx}
              >
                <Icon>
                  <circle cx="12" cy="8" r="4" />
                  <path d="M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6" />
                </Icon>
              </Box>
              <Menu anchorEl={menuAnchor} open={Boolean(menuAnchor)} onClose={() => setMenuAnchor(null)}>
                {menuItems.map(([to, label]) => (
                  <MenuItem key={to} onClick={() => go(to)}>
                    {label}
                  </MenuItem>
                ))}
                <MenuItem onClick={signOut}>Đăng xuất</MenuItem>
              </Menu>
            </>
          ) : (
            <Box
              component={RouterLink}
              // Đăng nhập xong quay lại đúng trang đang xem (trang chủ thì không cần)
              to={pathname === '/' ? '/login' : `/login?returnTo=${encodeURIComponent(pathname + search)}`}
              sx={{ ...linkSx, display: 'flex', alignItems: 'center', height: 44, px: 1, fontSize: 14, fontWeight: 500 }}
            >
              Đăng nhập
            </Box>
          )}

          {(isCustomer || !account) && (
            <Box
              component={RouterLink}
              // Chưa đăng nhập: đăng nhập xong vào thẳng giỏ hàng
              to={isCustomer ? '/cart' : `/login?returnTo=${encodeURIComponent('/cart')}`}
              aria-label={isCustomer ? `Giỏ hàng, ${cartCount} sản phẩm` : 'Đăng nhập để xem giỏ hàng'}
              // Số trong giỏ dùng chấm đỏ giống chuông thông báo (trước đây là chữ "(4)" cạnh icon)
              sx={{ ...iconBtnSx, position: 'relative' }}
            >
              <Icon>
                <path d="M5 8h14l-1 12H6L5 8z" />
                <path d="M9 8V6a3 3 0 0 1 6 0v2" />
              </Icon>
              {cartCount > 0 && (
                <Box component="span" aria-hidden="true" sx={countBadgeSx}>
                  {cartCount > 99 ? '99+' : cartCount}
                </Box>
              )}
            </Box>
          )}
        </Box>
      </Box>

      <MegaMenu
        menu={MEGA_MENUS.find((m) => m.key === openKey)}
        categories={categories}
        open={Boolean(openKey)}
        onClose={() => setOpenKey(null)}
        onEnter={() => openMega(openKey)}
        onLeave={leaveMega}
      />

    </Box>
  );
}

const footerColSx = { flex: '1 1 160px', display: 'flex', flexDirection: 'column', gap: 1.25, fontSize: 14 };
const footerTitleSx = { color: '#FFFFFF', fontWeight: 600, mb: 0.5 };

// Biểu tượng của các dòng liên hệ ở footer (nội dung sửa ở Kênh bán hàng > Website)
const CONTACT_ICONS = {
  hotline: <path d="M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2" />,
  email: (
    <>
      <rect x="3" y="5" width="18" height="14" rx="2" />
      <path d="m3 7 9 6 9-6" />
    </>
  ),
  address: (
    <>
      <path d="M12 21s-7-6-7-11a7 7 0 0 1 14 0c0 5-7 11-7 11z" />
      <circle cx="12" cy="10" r="2.5" />
    </>
  )
};

/** Thanh thông báo trên cùng. Nội dung rỗng thì ẩn. */
export function AnnouncementBar({ text }) {
  if (!text) return null;
  return (
    <Box sx={{ bgcolor: C.deep, color: '#FFFFFF', fontSize: 13, letterSpacing: '0.04em', display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 1, textAlign: 'center', py: '11px', px: 2 }}>
      <Icon size={18}>
        <path d="M3 7h11v9H3z" />
        <path d="M14 10h4l3 3v3h-7" />
        <circle cx="7" cy="17.5" r="1.5" />
        <circle cx="17" cy="17.5" r="1.5" />
      </Icon>
      {text}
    </Box>
  );
}

/** Footer cửa hàng. settings: thông tin website (đã gộp mặc định), xem features/website/websiteSettings.js */
export function StoreFooter({ settings }) {
  const about = aboutLines(settings.about);
  const contacts = [
    { key: 'hotline', label: 'Hotline', value: settings.hotline },
    ...(settings.email ? [{ key: 'email', label: 'Email', value: settings.email }] : []),
    { key: 'address', label: 'Địa chỉ', value: settings.address }
  ];
  const rowSx = { display: 'flex', gap: 1.25, alignItems: 'flex-start', '& svg': { flexShrink: 0, mt: '2px' } };
  return (
    <Box component="footer" sx={{ bgcolor: C.deep, color: '#E9DCD8', mt: 'auto' }}>
      <Box sx={{ ...container, pt: 9, pb: 4, display: 'flex', flexDirection: 'column', gap: 6 }}>
        <Box sx={{ display: 'flex', flexWrap: 'wrap', gap: 5 }}>
          <Box sx={{ flex: '2 1 280px', display: 'flex', flexDirection: 'column', gap: '14px' }}>
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5, fontFamily: SANS, fontWeight: 700, fontSize: 24, letterSpacing: '0.12em', color: '#FFFFFF' }}>
              <Box sx={{ display: 'flex', p: 0.75, bgcolor: '#FFFFFF', borderRadius: '12px' }}>
                <ThorsLogo size={28} />
              </Box>
              {STORE_NAME.toUpperCase()}
            </Box>
            {settings.tagline && (
              <Box component="p" sx={{ m: 0, fontSize: 14, lineHeight: 1.7, maxWidth: 320, whiteSpace: 'pre-line' }}>
                {settings.tagline}
              </Box>
            )}
          </Box>
          {about.length > 0 && (
            <Box sx={footerColSx}>
              <Box sx={footerTitleSx}>Về {STORE_NAME}</Box>
              {about.map((text, i) => (
                <Box key={i} sx={rowSx}>
                  <Icon size={16}>
                    <path d="M5 12l5 5L20 7" />
                  </Icon>
                  <span>{text}</span>
                </Box>
              ))}
            </Box>
          )}
          <Box sx={footerColSx}>
            <Box sx={footerTitleSx}>Liên hệ</Box>
            {contacts.map((c) => (
              <Box key={c.key} sx={rowSx}>
                <Icon size={16}>{CONTACT_ICONS[c.key]}</Icon>
                <span>
                  {c.label}: {c.value || 'Đang cập nhật'}
                </span>
              </Box>
            ))}
          </Box>
        </Box>
        <Box
          sx={{
            borderTop: '1px solid rgba(255,255,255,.18)',
            pt: 3,
            display: 'flex',
            flexWrap: 'wrap',
            justifyContent: 'space-between',
            gap: 1.5,
            fontSize: 13,
            color: '#CDB9B4'
          }}
        >
          <span>
            © {new Date().getFullYear()} {STORE_NAME}
          </span>
          {settings.closingNote && <span>{settings.closingNote}</span>}
        </Box>
      </Box>
    </Box>
  );
}

export default function StorefrontLayout() {
  useStoreFonts();
  const { account } = useAuth();
  const { pathname } = useLocation();
  const [categories, setCategories] = useState([]);
  // Thông tin chung của website (thanh thông báo, footer) — sửa ở Kênh bán hàng > Website
  const website = useWebsiteSettings();
  // Trang chủ và chi tiết sản phẩm tự canh lề; các trang khác (giỏ hàng, đặt hàng...) được bọc khung có lề
  const fullBleed = pathname === '/' || pathname.startsWith('/shop/');

  // Danh mục chỉ tải 1 lần khi mở web. Nếu lúc đó backend đang khởi động lại / mạng chập chờn thì trước đây
  // danh sách rỗng mãi (bộ lọc chỉ còn "Tất cả") cho tới khi F5. Giờ tự thử lại sau 2s, 4s, 8s… (tối đa 30s)
  // và khi quay lại tab, tới khi lấy được.
  useEffect(() => {
    let alive = true;
    let loaded = false;
    let timer;
    let delay = 2000;
    const load = () => {
      clearTimeout(timer);
      api('/shop/categories')
        .then((d) => {
          if (!alive) return;
          const items = d?.items || [];
          setCategories(items);
          loaded = items.length > 0;
          if (!loaded) throw new Error('empty');
        })
        .catch(() => {
          if (!alive || loaded) return;
          timer = setTimeout(load, delay);
          delay = Math.min(delay * 2, 30000);
        });
    };
    const retryOnFocus = () => {
      if (!loaded && document.visibilityState === 'visible') {
        delay = 2000;
        load();
      }
    };
    load();
    window.addEventListener('focus', retryOnFocus);
    document.addEventListener('visibilitychange', retryOnFocus);
    return () => {
      alive = false;
      clearTimeout(timer);
      window.removeEventListener('focus', retryOnFocus);
      document.removeEventListener('visibilitychange', retryOnFocus);
    };
  }, []);

  // Sang trang khác thì cuộn lên đầu (link có #... do trang chủ tự cuộn)
  useEffect(() => {
    window.scrollTo(0, 0);
  }, [pathname]);

  return (
    <Box
      sx={{
        fontFamily: SANS,
        color: C.ink,
        bgcolor: '#FFFFFF',
        minHeight: '100vh',
        display: 'flex',
        flexDirection: 'column',
        '& .MuiButton-root': { borderRadius: 0, boxShadow: 'none' }
      }}
    >
      <GlobalStyles styles={STOREFRONT_GLOBALS} />
      <AnnouncementBar text={website.announcement} />
      <StoreHeader categories={categories} />

      <Box component="main" sx={{ flex: 1, bgcolor: fullBleed ? '#FFFFFF' : C.cream }}>
        <ThemeProvider theme={storeTheme}>
          {fullBleed ? (
            <Outlet context={{ categories }} />
          ) : (
            <Box sx={{ ...container, py: { xs: 3, md: 5 } }}>
              <Outlet context={{ categories }} />
            </Box>
          )}
        </ThemeProvider>
      </Box>

      <StoreFooter settings={website} />

      {/* Chọn "Thêm vào giỏ hàng" khi chưa đăng nhập -> đăng nhập xong được đưa tới /cart: thêm sản phẩm đã chọn
          ở đây (khung chung của mọi trang cửa hàng), vì trang giỏ hàng trước đây không gắn PendingCartHandler
          nên sản phẩm bị bỏ quên. Giỏ hàng nghe sự kiện thors:cart-changed để tự tải lại. */}
      {account?.role === 'CUSTOMER' && <PendingCartHandler />}
    </Box>
  );
}
