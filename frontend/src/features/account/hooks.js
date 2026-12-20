import { useEffect, useState } from 'react';
import useSWR from 'swr';
import { accountsApi } from './api';

// Giá trị chỉ đổi sau khi người dùng ngừng gõ delay ms, để ô tìm kiếm không gọi API theo từng phím
export function useDebounced(value, delay = 300) {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const id = setTimeout(() => setDebounced(value), delay);
    return () => clearTimeout(id);
  }, [value, delay]);
  return debounced;
}
// Hồ sơ của người đang đăng nhập; các nơi dùng chung một bản nhớ của SWR
export function useProfile() {
  return useSWR('account-profile', accountsApi.profile, { revalidateOnFocus: false });
}