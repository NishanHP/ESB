import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react()],
  // The website and the API share one address, as in nginx.conf, so the browser needs no CORS rules
  server: { port: 5173, strictPort: true, proxy: { '/api': 'http://localhost:3001' } },
});
