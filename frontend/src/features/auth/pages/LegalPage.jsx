import { Link } from 'react-router-dom';
import { Box, Button, Typography } from '@mui/material';
import ShopAuthShell from 'features/auth/components/ShopAuthShell';

// Trang công khai, không cần đăng nhập. Meta (Facebook) bắt buộc có 2 đường dẫn này
// trước khi chuyển ứng dụng sang chế độ Live để mọi người đăng nhập bằng Facebook được.
const PAGES = {
  privacy: {
    title: 'Chính sách bảo mật',
    sections: [
      [
        'Thông tin THORS thu thập',
        'Khi bạn đăng ký hoặc đăng nhập, THORS lưu họ tên, email, số điện thoại (nếu bạn nhập) và lịch sử đơn hàng. ' +
          'Nếu bạn đăng nhập bằng Facebook hoặc Google, THORS chỉ nhận mã tài khoản, họ tên và email từ Facebook/Google. ' +
          'THORS không đọc bài viết, bạn bè hay tin nhắn cá nhân của bạn.'
      ],
      ['Mục đích sử dụng', 'Thông tin chỉ dùng để đăng nhập, xác minh email, xử lý và giao đơn hàng, và liên hệ khi cần hỗ trợ.'],
      [
        'Chia sẻ thông tin',
        'THORS không bán thông tin của bạn. Thông tin giao hàng (tên, số điện thoại, địa chỉ) chỉ được gửi cho đơn vị vận chuyển để giao đơn.'
      ],
      ['Xóa dữ liệu', 'Bạn có thể yêu cầu xóa tài khoản và dữ liệu bất kỳ lúc nào. Xem hướng dẫn ở trang Xóa dữ liệu.']
    ]
  },
  deletion: {
    title: 'Xóa dữ liệu người dùng',
    sections: [
      [
        'Gỡ THORS khỏi Facebook',
        'Vào Facebook → Cài đặt và quyền riêng tư → Cài đặt → Ứng dụng và trang web → chọn THORS → Gỡ. ' +
          'Sau khi gỡ, THORS không còn nhận thông tin từ Facebook của bạn.'
      ],
      [
        'Xóa tài khoản THORS',
        'Gửi email đến địa chỉ liên hệ của cửa hàng với tiêu đề "Xóa tài khoản", ghi rõ email bạn dùng để đăng nhập. ' +
          'THORS sẽ xóa tài khoản và liên kết Facebook trong vòng 30 ngày và báo lại cho bạn qua email.'
      ],
      [
        'Dữ liệu được giữ lại',
        'Hóa đơn của các đơn hàng đã mua có thể được giữ lại theo quy định kế toán, nhưng không còn gắn với tài khoản đăng nhập.'
      ]
    ]
  }
};

export default function LegalPage({ type }) {
  const page = PAGES[type];
  return (
    <ShopAuthShell variant="card" title={page.title}>
      <Box sx={{ textAlign: 'left' }}>
        {page.sections.map(([heading, text]) => (
          <Box key={heading} sx={{ mb: 2 }}>
            <Typography variant="subtitle1" sx={{ fontWeight: 600 }}>
              {heading}
            </Typography>
            <Typography variant="body2">{text}</Typography>
          </Box>
        ))}
        <Box sx={{ display: 'flex', gap: 1, mt: 3 }}>
          <Button component={Link} to={type === 'privacy' ? '/xoa-du-lieu' : '/chinh-sach-bao-mat'} variant="outlined">
            {type === 'privacy' ? 'Xóa dữ liệu' : 'Chính sách bảo mật'}
          </Button>
          <Button component={Link} to="/" variant="contained">
            Về trang chính
          </Button>
        </Box>
      </Box>
    </ShopAuthShell>
  );
}
