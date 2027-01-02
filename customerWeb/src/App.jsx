import { useEffect } from 'react';
import { Link, NavLink, Route, Routes, useLocation } from 'react-router';
import { logOut, useAuth } from './auth.jsx';
import { useShop } from './shop.jsx';
import { Checkout } from './pages/Checkout.jsx';
import { Login } from './pages/Login.jsx';
import { Order } from './pages/Order.jsx';
import { Orders } from './pages/Orders.jsx';
import { Shop } from './pages/Shop.jsx';

export function App() {
  const { pathname } = useLocation();
  useEffect(() => {
    window.scrollTo(0, 0);
  }, [pathname]);

  return (
    <>
      <Header />
      <main>
        <Routes>
          <Route path="/" element={<Shop />} />
          <Route path="/login" element={<Login />} />
          <Route path="/checkout" element={<CustomersOnly><Checkout /></CustomersOnly>} />
          <Route path="/orders" element={<CustomersOnly><Orders /></CustomersOnly>} />
          <Route path="/orders/:orderId" element={<CustomersOnly><Order /></CustomersOnly>} />
          <Route path="*" element={<NotFound />} />
        </Routes>
      </main>
    </>
  );
}

function Header() {
  const { user } = useAuth();
  const { cart } = useShop();
  const count = Object.values(cart).reduce((sum, quantity) => sum + quantity, 0);
  return (
    <header className="header">
      <Link to="/" className="logo"><img src="/swifttrack.png" alt="SwiftTrack" /></Link>
      <nav>
        <NavLink to="/" end>Shop</NavLink>
        {user && <NavLink to="/orders">My orders</NavLink>}
        {count > 0 && <NavLink to="/checkout">Checkout ({count})</NavLink>}
      </nav>
      {user
        ? <p className="who">{user.name} <button type="button" className="link" onClick={logOut}>Log out</button></p>
        : user === null && <p className="who"><Link to="/login">Log in or sign up</Link></p>}
    </header>
  );
}

// Shows the login screen in place, so the visitor comes back to the page they asked for
function CustomersOnly({ children }) {
  return useAuth().user ? children : <Login />;
}

function NotFound() {
  return (
    <div className="narrow">
      <h1>There's no page here</h1>
      <p><Link to="/">Go to the shop</Link></p>
    </div>
  );
}
