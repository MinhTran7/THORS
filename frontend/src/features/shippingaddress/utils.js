import { toLocalPhone } from 'features/account/validation';
import { DETAIL_MAX, DETAIL_MIN, NAME_MAX, NAME_MIN } from './constants';

// Ghép địa chỉ đầy đủ: số nhà, phường, tỉnh
export const fullAddress = (detail, wardName, provinceName) => [detail, wardName, provinceName].filter(Boolean).join(', ');

// Bỏ khoảng trắng thừa trong tên
const cleanName = (name) => name.trim().replace(/\s+/g, ' ');

// Địa chỉ đã lưu -> giá trị form sửa
export const toForm = (address) => ({
  recipientName: address.recipientName,
  phone: toLocalPhone(address.phone),
  provinceCode: address.provinceCode,
  wardCode: address.wardCode,
  addressDetail: address.addressDetail,
  isDefault: address.isDefault
});

// Giá trị form -> dữ liệu gửi lên server (kèm tên tỉnh, phường)
export const toRequest = (form, province, ward) => ({
  recipientName: cleanName(form.recipientName),
  phone: form.phone,
  provinceCode: province.code,
  provinceName: province.name,
  wardCode: ward.code,
  wardName: ward.name,
  addressDetail: form.addressDetail.trim(),
  isDefault: form.isDefault
});

const NAME = /^[\p{L}\p{M} ]+$/u;
const PHONE = /^0\d{9}$/;

// Kiểm tra form, trả về lỗi theo từng ô (giống kiểm tra ở server)
export function validateAddress(form, province, ward) {
  const errors = {};
  const name = cleanName(form.recipientName);
  const detail = form.addressDetail.trim();
  if (!name) errors.recipientName = 'Tên người nhận là bắt buộc.';
  else if (!NAME.test(name)) errors.recipientName = 'Tên người nhận chỉ được gồm chữ cái và khoảng trắng.';
  else if (name.length < NAME_MIN || name.length > NAME_MAX)
    errors.recipientName = `Tên người nhận phải từ ${NAME_MIN} đến ${NAME_MAX} ký tự.`;
  if (!form.phone) errors.phone = 'Số điện thoại là bắt buộc.';
  else if (!PHONE.test(form.phone)) errors.phone = 'Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).';
  if (!province) errors.provinceCode = 'Vui lòng chọn Tỉnh/Thành phố.';
  if (!ward) errors.wardCode = 'Vui lòng chọn Phường/Xã.';
  if (!detail) errors.addressDetail = 'Số nhà, tên đường là bắt buộc.';
  else if (detail.length < DETAIL_MIN || detail.length > DETAIL_MAX)
    errors.addressDetail = `Số nhà, tên đường phải từ ${DETAIL_MIN} đến ${DETAIL_MAX} ký tự.`;
  return errors;
}
