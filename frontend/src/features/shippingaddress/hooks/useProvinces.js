import { useEffect, useState } from 'react';
import { fetchProvinces, fetchWards } from 'features/cart/vnAddress';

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
