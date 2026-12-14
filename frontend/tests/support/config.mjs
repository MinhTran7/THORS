// Đọc tests/.env (không cần thư viện dotenv)
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = path.dirname(fileURLToPath(import.meta.url));
const envFile = path.resolve(dir, '..', '.env');
const fileEnv = {};
if (fs.existsSync(envFile)) {
  for (const line of fs.readFileSync(envFile, 'utf8').split(/\r?\n/)) {
    const m = line.match(/^\s*([A-Z0-9_]+)\s*=\s*(.*)\s*$/);
    if (m) fileEnv[m[1]] = m[2].replace(/^["']|["']$/g, '');
  }
}
const env = (k, d = '') => process.env[k] ?? fileEnv[k] ?? d;
const num = (k) => (env(k) ? Number(env(k)) : undefined);
const product = (key, id, name, size, color) => ({
  id: num(`${key}_ID`) ?? id,
  name: env(`${key}_NAME`, name),
  size: env(`${key}_SIZE`, size),
  color: env(`${key}_COLOR`, color)
});

export const config = {
  baseURL: env('BASE_URL', 'http://localhost:3000'),
  users: {
    A: { identifier: env('CUSTOMER_A_ID'), password: env('CUSTOMER_A_PASSWORD'), accountId: num('CUSTOMER_A_ACCOUNT_ID') },
    B: { identifier: env('CUSTOMER_B_ID'), password: env('CUSTOMER_B_PASSWORD') },
    OWNER: { identifier: env('OWNER_ID'), password: env('OWNER_PASSWORD') },
    FAMILY: { identifier: env('FAMILY_ID'), password: env('FAMILY_PASSWORD') },
    ADMIN: { identifier: env('ADMIN_ID'), password: env('ADMIN_PASSWORD') }
  },
  products: {
    // 3 sản phẩm test mặc định (giống sheet Place Order). Chỉ cần ghi đè trong tests/.env nếu đổi sản phẩm.
    // Theo dữ liệu mới: sandal < tối thiểu voucher GIAM50K (350.000 ₫) = jacket < shoes
    sandal: product('SANDAL', 13, 'Quần Short Nam Form Basic', '28', 'Xám'), //              150.000 ₫, tồn 10
    jacket: product('JACKET', 18, 'Áo Hoodie Nam Nữ Form Basic', 'M', 'Xám'), //            350.000 ₫, tồn 10
    shoes: product('SHOES', 16, 'Áo Khoác Lông Cừu Khóa Nửa Thân Nữ', 'M', 'Be') //        500.000 ₫, tồn 10
  },
  vouchers: {
    GIAM50K: num('VOUCHER_GIAM50K'),
    GIAM50K_NAME: env('VOUCHER_GIAM50K_NAME', 'GIAM50K'),
    HETHAN: num('VOUCHER_HETHAN'),
    SAPCHAY: num('VOUCHER_SAPCHAY'),
    TAMDUNG: num('VOUCHER_TAMDUNG'),
    MOTLUOT: num('VOUCHER_MOTLUOT'),
    SALE: num('PROMO_SALE_DEP') // SALE-DEP: giảm 20% cho sản phẩm sandal (giảm theo sản phẩm)
  },
  province: env('PROVINCE', 'Thành phố Hà Nội'),
  provinceCode: env('PROVINCE_CODE', '1'),
  wardCode: env('WARD_CODE', '70'),
  ward: env('WARD', 'Phường Hoàn Kiếm'),
  payosEnabled: env('PAYOS_ENABLED') === 'true',
  runSlow: env('RUN_SLOW') === 'true',
  hasAdmin: !!env('ADMIN_ID')
};
