import * as Yup from 'yup';

/**
 * LUẬT KIỂM TRA DỮ LIỆU NHẬP (Yup) dùng chung cho các màn hình xác thực,
 * và các hàm chọn trang chuyển tới sau khi đăng nhập.
 * Backend kiểm tra lại lần nữa (ContactNormalizer.java), nên luật ở đây chỉ để báo lỗi sớm cho người dùng.
 */

// Mật khẩu MỚI (đăng ký, đổi / đặt lại mật khẩu): 8–64 ký tự, có ít nhất 1 chữ cái và 1 chữ số, không có
// khoảng trắng (trước đây "   123" - 3 dấu cách + 123 - vẫn đặt được), tối đa 72 byte (giới hạn của BCrypt).
// Màn hình ĐĂNG NHẬP không dùng luật này, chỉ yêu cầu không để trống (mật khẩu cũ vẫn đăng nhập được).
// features/account/validation.js dùng lại luật này (tên newPassword) cho đổi mật khẩu / tạo thành viên.
// Backend kiểm tra lại y hệt, cùng thứ tự câu báo, ở ContactNormalizer.password.
export const PASSWORD_HINT = 'Mật khẩu từ 8 ký tự, có cả chữ và số, không có khoảng trắng.';
export const password = Yup.string()
  .required('Nhập mật khẩu.')
  .test('space', 'Mật khẩu không được có khoảng trắng.', (v) => !v || !/\s/.test(v))
  .min(8, 'Mật khẩu cần ít nhất 8 ký tự.')
  .max(64, 'Mật khẩu tối đa 64 ký tự.')
  .test('letter-digit', 'Mật khẩu phải có cả chữ và số.', (v) => !v || (/\p{L}/u.test(v) && /[0-9]/.test(v)))
  .test(
    'bytes',
    'Mật khẩu có nhiều chữ có dấu nên bị quá dài. Hãy bớt chữ có dấu hoặc rút ngắn mật khẩu.',
    (v) => !v || new TextEncoder().encode(v).length <= 72
  );

// Ô "Xác nhận mật khẩu": không trống và phải trùng ô password
export const confirmation = Yup.string()
  .required('Xác nhận mật khẩu.')
  .oneOf([Yup.ref('password')], 'Mật khẩu xác nhận không khớp.');

// Ô email (tên trường là identifier): bỏ khoảng trắng đầu/cuối, đúng dạng email, không trống.
// Dùng ở ĐĂNG NHẬP (LoginPage.jsx) và đăng ký.
export const identity = Yup.string()
  .trim()
  .email('Email không hợp lệ.')
  .required('Nhập email.');

// Email ở MỌI bước sắp gửi OTP (đăng ký, quên mật khẩu, hoàn tất Facebook): luật phổ biến như các app khác.
//  - Phần trước @: chữ không dấu, số và . _ % + - ; không bắt đầu/kết thúc bằng dấu chấm, tối đa 64 ký tự.
//  - Phần sau @: tên miền có dấu chấm, đuôi cuối từ 2 chữ cái trở lên (vd gmail.com, fpt.edu.vn).
//  - Không có khoảng trắng, không có 2 dấu chấm liền nhau, tối đa 100 ký tự.
// Rời ô email thì tự bỏ khoảng trắng đầu/cuối và đổi sang chữ thường (xem tidyEmail).
// Backend kiểm tra lại y hệt ở ContactNormalizer.newEmail.
const EMAIL_RULE =
  /^[a-z0-9](?:[a-z0-9._%+-]*[a-z0-9])?@(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$/i;
/** Chuẩn hóa email: bỏ khoảng trắng hai đầu, chữ thường. */
export const tidyEmail = (v) => v.trim().toLowerCase();
// Tên miền hay bị gõ nhầm → tên miền đúng. Gặp là báo lỗi ngay, gợi ý email đúng.
// (Backend còn tra DNS để chặn mọi tên miền không nhận email, vd gmail.co.)
const DOMAIN_TYPOS = {
  'gmail.co': 'gmail.com',
  'gmail.con': 'gmail.com',
  'gmail.cm': 'gmail.com',
  'gmail.om': 'gmail.com',
  'gmail.vn': 'gmail.com',
  'gmail.com.vn': 'gmail.com',
  'gmai.com': 'gmail.com',
  'gmial.com': 'gmail.com',
  'gmal.com': 'gmail.com',
  'gamil.com': 'gmail.com',
  'gnail.com': 'gmail.com',
  'gmaill.com': 'gmail.com',
  'yaho.com': 'yahoo.com',
  'yahoo.con': 'yahoo.com',
  'hotmail.co': 'hotmail.com',
  'hotmial.com': 'hotmail.com',
  'outlook.co': 'outlook.com',
  'outlok.com': 'outlook.com',
  'icloud.co': 'icloud.com'
};
/** Email gõ nhầm tên miền (vd gmail.co) → trả email đúng để gợi ý; không nhầm thì null. */
const typoFix = (v) => {
  const at = v.lastIndexOf('@');
  const fix = at > 0 && DOMAIN_TYPOS[v.slice(at + 1)];
  return fix ? v.slice(0, at + 1) + fix : null;
};
export const newEmail = Yup.string()
  .transform((v) => (typeof v === 'string' ? tidyEmail(v) : v))
  .required('Nhập email.')
  .max(100, 'Email tối đa 100 ký tự.')
  .test('space', 'Email không được có khoảng trắng.', (v) => !v || !/\s/.test(v))
  .test('dots', 'Email không được có hai dấu chấm liền nhau.', (v) => !v || !v.includes('..'))
  .test('local', 'Phần trước @ tối đa 64 ký tự.', (v) => !v || v.split('@')[0].length <= 64)
  .matches(EMAIL_RULE, 'Email chưa đúng định dạng, ví dụ: ten@gmail.com.')
  .test('typo', '', function (v) {
    const fix = v && typoFix(v);
    return !fix || this.createError({ message: `Tên miền email bị gõ nhầm. Có phải bạn muốn nhập ${fix}?` });
  });

// Gọn họ tên: bỏ khoảng trắng đầu/cuối, nhiều khoảng trắng liền nhau giữa các chữ gộp lại còn 1.
// Vd "  Trần   Minh  Lâm " → "Trần Minh Lâm".
export const tidyName = (v) => v.replace(/\s+/g, ' ').trim();

// Bộ luật cho màn hình đăng ký
export const registerSchema = Yup.object({
  // Họ tên: chỉ chữ cái (có dấu tiếng Việt), 2–100 ký tự. Khoảng trắng thừa giữa các chữ không báo lỗi
  // mà tự gộp về 1 (xem tidyName). Backend kiểm tra lại y hệt ở ContactNormalizer.personName.
  fullName: Yup.string()
    .transform((v) => (typeof v === 'string' ? tidyName(v) : v))
    .required('Nhập họ tên.')
    .min(2, 'Họ tên cần ít nhất 2 ký tự.')
    .max(100, 'Họ tên tối đa 100 ký tự.')
    .matches(/^[\p{L}\p{M} ]+$/u, 'Họ tên chỉ gồm chữ cái, không có số hay ký tự đặc biệt.'),
  identifier: newEmail,
  password,
  confirmPassword: confirmation
});

// Chỉ chấp nhận đường dẫn nội bộ an toàn để quay lại (bắt đầu bằng "/", không phải "//", không chứa "\",
// không quay lại chính các trang đăng nhập / đăng ký / xác thực). Sai thì về /workspace.
// Mục đích: chặn kẻ xấu gửi link ?returnTo=https://trang-gia-mao để đẩy người dùng sang web khác.
export const safeReturn = (path) =>
  typeof path === 'string' &&
  path.startsWith('/') &&
  !path.startsWith('//') &&
  !path.includes('\\') &&
  !path.startsWith('/login') &&
  !path.startsWith('/register') &&
  !path.startsWith('/auth')
    ? path
    : '/workspace';

/**
 * Trang chủ theo vai trò. Chỉ chủ cửa hàng có Bảng điều khiển (/workspace);
 * admin vào Quản lý tài khoản, thành viên gia đình vào Bán tại quầy, khách về cửa hàng.
 */
export const homeFor = (role) =>
  ({ CUSTOMER: '/', ADMIN: '/accounts', FAMILY_MEMBER: '/in-store-sales' })[role] ?? '/workspace';

/**
 * Trang mở ra ngay sau khi ĐĂNG NHẬP:
 *  - Khách hàng: quay lại trang đang xem dở (giỏ hàng, sản phẩm, đặt hàng...).
 *  - Owner / Family Member / Admin: luôn vào trang chủ của vai trò (homeFor), không quay lại trang trước.
 */
export const landingAfterLogin = (account, path) => (account?.role === 'CUSTOMER' ? safeReturn(path) : homeFor(account?.role));