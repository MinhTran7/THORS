import { useCallback, useEffect, useState } from 'react';
import { fetchProvinces, fetchWards } from 'features/cart/vnAddress';
import { shippingAddressApi } from './api';

// Danh sách địa chỉ của khách, kèm thao tác đặt mặc định và xóa (xong thì tải lại)
export function useAddresses() {
  const [addresses, setAddresses] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

  // Tải lại danh sách
  const reload = useCallback(async () => {
    try {
      setAddresses(await shippingAddressApi.list());
      setError('');
    } catch (err) {
      setError(err.message || 'Không thể tải danh sách địa chỉ giao hàng.');
    } finally {
      setLoading(false);
    }
  }, []);

  // Tải danh sách khi mở trang
  useEffect(() => {
    reload();
  }, [reload]);

  // Gọi API cho một địa chỉ rồi tải lại danh sách
  const thenReload = (request) => async (address) => {
    await request(address.addressId);
    await reload();
  };

  return {
    addresses,
    loading,
    error,
    clearError: () => setError(''),
    makeDefault: thenReload(shippingAddressApi.setDefault),
    remove: thenReload(shippingAddressApi.remove)
  };
}

// Chi tiết một địa chỉ
export function useAddress(id) {
  const [address, setAddress] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    shippingAddressApi
      .detail(id)
      .then(setAddress)
      .catch((err) => setError(err.message || 'Không thể tải địa chỉ giao hàng.'));
  }, [id]);

  return { address, error };
}

// Lưu địa chỉ: có id thì sửa, không có thì thêm mới
export const saveAddress = (id) => (body) => (id ? shippingAddressApi.update(id, body) : shippingAddressApi.create(body));

// Danh sách tỉnh/thành và phường/xã của tỉnh đang chọn
export function useProvinces(provinceCode) {
  const [provinces, setProvinces] = useState([]);
  const [wards, setWards] = useState([]);
  const [provinceError, setProvinceError] = useState('');
  const [wardError, setWardError] = useState('');

  // Tải danh sách tỉnh/thành một lần
  useEffect(() => {
    fetchProvinces()
      .then(setProvinces)
      .catch(() => setProvinceError('Không tải được danh sách Tỉnh/Thành phố.'));
  }, []);

  // Đổi tỉnh thì tải lại danh sách phường/xã
  useEffect(() => {
    setWards([]);
    setWardError('');
    if (!provinceCode) return undefined;
    let alive = true;
    fetchWards(provinceCode)
      .then((list) => alive && setWards(list))
      .catch(() => alive && setWardError('Không tải được danh sách Phường/Xã.'));
    return () => {
      alive = false;
    };
  }, [provinceCode]);

  return { provinces, wards, error: provinceError || wardError };
}
