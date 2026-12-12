import { useCallback, useEffect, useState } from 'react';
import { fetchProvinces, fetchWards } from 'features/cart/vnAddress';
import { shippingAddressApi } from './api';

export function useAddresses() {
  const [addresses, setAddresses] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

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

  useEffect(() => {
    reload();
  }, [reload]);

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

export function useProvinces(provinceCode) {
  const [provinces, setProvinces] = useState([]);
  const [wards, setWards] = useState([]);
  const [provinceError, setProvinceError] = useState('');
  const [wardError, setWardError] = useState('');

  useEffect(() => {
    fetchProvinces()
      .then(setProvinces)
      .catch(() => setProvinceError('Không tải được danh sách Tỉnh/Thành phố.'));
  }, []);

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
