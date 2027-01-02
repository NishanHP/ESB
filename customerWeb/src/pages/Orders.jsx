import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { getOrders } from '../api.js';
import { money } from '../money.js';
import { statusTitle } from '../stages.js';

export function Orders() {
  const [orders, setOrders] = useState(null);
  const [error, setError] = useState(null);
  useEffect(() => {
    getOrders().then(setOrders, (e) => setError(e.message));
  }, []);

  return (
    <div className="narrow">
      <h1>My orders</h1>
      {error && <p role="alert" className="problem">{error}</p>}
      {!orders && !error && <p>Loading your orders</p>}
      {orders?.length === 0 && <p>You haven't ordered anything yet. <Link to="/">Go to the shop</Link></p>}
      {orders?.length > 0 && (
        <ul className="orders">
          {orders.map(({ orderId, createdAt, items, totalAmount, currency, ...order }) => (
            <li key={orderId}>
              <Link to={`/orders/${orderId}`}>{items.map(({ name, quantity }) => `${quantity} × ${name}`).join(', ')}</Link>
              <span>{new Date(createdAt).toLocaleDateString(undefined, { day: 'numeric', month: 'long' })}</span>
              <span>{money(totalAmount, currency)}</span>
              <strong>{statusTitle(order)}</strong>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
