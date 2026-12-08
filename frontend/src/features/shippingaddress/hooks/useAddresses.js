import { useCallback, useEffect, useState } from 'react';
import { shippingAddressApi } from '../api';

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
