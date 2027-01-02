import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { placeOrder } from '../api.js';
import { useAuth } from '../auth.jsx';
import { cartLines, cartTotal } from '../cart.js';
import { money } from '../money.js';
import { useShop } from '../shop.jsx';
import { Lines } from './Shop.jsx';

export function Checkout() {
  const { user } = useAuth();
  const { products, error: shopError, cart, empty } = useShop();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  if (shopError) {
    return <p role="alert" className="problem">{shopError}</p>;
  }
  if (!products) {
    return <p>Loading your order</p>;
  }
  const lines = cartLines(cart, products);
  if (lines.length === 0) {
    return (
      <div className="narrow">
        <h1>Your order is empty</h1>
        <p><Link to="/">Go to the shop</Link></p>
      </div>
    );
  }

  async function submit(event) {
    event.preventDefault();
    const field = (name) => event.target.elements[name].value.trim();
    setBusy(true);
    setError(null);
    try {
      const { orderId } = await placeOrder({
        recipient: { name: field('name'), phone: field('phone') },
        deliveryAddress: {
          street: field('street'), city: field('city'), ...(field('postalCode') && { postalCode: field('postalCode') }),
        },
        items: lines.map(({ itemId, quantity }) => ({ itemId, quantity })),
      });
      await navigate(`/orders/${orderId}`, { replace: true });
      empty();
    } catch (e) {
      setError(e.message);
      setBusy(false);
    }
  }

  return (
    <div className="shop">
      <form onSubmit={submit} aria-labelledby="checkout">
        <h1 id="checkout">Where should it go?</h1>
        <fieldset>
          <legend>Who receives it</legend>
          <Field name="name" label="Name" autoComplete="name" defaultValue={user.name} />
          <Field name="phone" label="Phone" type="tel" autoComplete="tel" hint="The driver calls this number if needed" />
        </fieldset>
        <fieldset>
          <legend>Address</legend>
          <Field name="street" label="Street and number" autoComplete="street-address" />
          <div className="pair">
            <Field name="city" label="City" autoComplete="address-level2" />
            <Field name="postalCode" label="Postal code (optional)" autoComplete="postal-code" required={false} />
          </div>
        </fieldset>
        {error && <p role="alert" className="problem">{error}</p>}
        <button type="submit" className="button" disabled={busy}>{busy ? 'Placing your order' : 'Place order'}</button>
        <p className="hint">You pay in the next step.</p>
      </form>

      <aside className="sheet copy" aria-labelledby="your-order">
        <h2 id="your-order">Your order</h2>
        <Lines lines={lines} />
        <p className="total"><span>Total</span> <strong>{money(cartTotal(lines))}</strong></p>
        <p><Link to="/">Change items</Link></p>
      </aside>
    </div>
  );
}

function Field({ name, label, hint, required = true, ...input }) {
  return (
    <div className="field">
      <label htmlFor={name}>{label}</label>
      {/* The pattern refuses a value of only spaces */}
      <input id={name} name={name} required={required} maxLength={200} pattern=".*\S.*"
        aria-describedby={hint && `${name}-hint`} {...input} />
      {hint && <p className="hint" id={`${name}-hint`}>{hint}</p>}
    </div>
  );
}
