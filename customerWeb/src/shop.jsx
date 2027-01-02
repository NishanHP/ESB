import { createContext, use, useEffect, useState } from 'react';
import { getProducts } from './api.js';
import { setQuantity } from './cart.js';

const KEY = 'cart';
const ShopContext = createContext(null);
export const useShop = () => use(ShopContext);

/** Holds the products and the cart. The cart survives a reload and the trip to the login page. */
export function ShopProvider({ children }) {
  const [products, setProducts] = useState(null);
  const [error, setError] = useState(null);
  const [cart, setCart] = useState(readCart);

  useEffect(() => {
    getProducts().then(setProducts, (e) => setError(e.message));
  }, []);

  useEffect(() => {
    try {
      localStorage.setItem(KEY, JSON.stringify(cart));
    } catch {
      // Storage can be turned off. The cart then lasts until the page is closed
    }
  }, [cart]);

  return (
    <ShopContext value={{
      products, error, cart,
      change: (itemId, quantity) => setCart((current) => setQuantity(current, itemId, quantity)),
      empty: () => setCart({}),
    }}>
      {children}
    </ShopContext>
  );
}

function readCart() {
  try {
    const saved = JSON.parse(localStorage.getItem(KEY));
    return saved && typeof saved === 'object' && !Array.isArray(saved) ? saved : {};
  } catch {
    return {};
  }
}
