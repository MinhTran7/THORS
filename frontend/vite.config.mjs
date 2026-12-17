import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import jsconfigPaths from 'vite-jsconfig-paths';
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const target = env.BACKEND_PROXY_TARGET || 'http://localhost:8080';
  const proxy = Object.fromEntries(['/api', '/oauth2', '/login/oauth2'].map((p) => [p, { target, changeOrigin: false }]));
  // Cho phép mở trang qua tên miền ngrok (scripts/start-ngrok.ps1) và tên miền máy chủ (thors-shop.duckdns.org);
  // ngoài ra Vite chỉ nhận localhost
  const allowedHosts = ['.ngrok-free.app', '.ngrok-free.dev', '.ngrok.app', '.ngrok.dev', 'thors-shop.duckdns.org'];
  return {
    plugins: [react(), jsconfigPaths()],
    server: { port: 3000, strictPort: true, host: 'localhost', proxy, allowedHosts },
    preview: { port: 3000, strictPort: true, host: 'localhost', proxy, allowedHosts },
    build: { sourcemap: false, chunkSizeWarningLimit: 1000 }
  };
});
