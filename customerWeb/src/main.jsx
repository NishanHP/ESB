import '@fontsource-variable/archivo/wdth.css';
import { createRoot } from 'react-dom/client';
import { BrowserRouter } from 'react-router';
import { App } from './App.jsx';
import { AuthProvider } from './auth.jsx';
import { ShopProvider } from './shop.jsx';
import './styles.css';

createRoot(document.getElementById('root')).render(
  <AuthProvider>
    <ShopProvider>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </ShopProvider>
  </AuthProvider>,
);
