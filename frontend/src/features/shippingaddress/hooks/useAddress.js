import { useEffect, useState } from 'react';
import { shippingAddressApi } from '../api';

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
