import { Link } from 'react-router';
import { cartLines, cartTotal } from '../cart.js';
import { money } from '../money.js';
import { ProductPicture } from '../ProductPicture.jsx';
import { useShop } from '../shop.jsx';
import { Stepper } from '../Stepper.jsx';

export function Shop() {
  const { products, error, cart, change } = useShop();
  if (error) {
    return <p role="alert" className="problem">{error}</p>;
  }
  if (!products) {
    return <p>Loading products</p>;
  }
  const lines = cartLines(cart, products);

  return (
    <div className="shop">
      <section aria-labelledby="products">
        <h1 id="products">Pick your tech. We'll show you every step to your door.</h1>
        <ul className="products">
          {products.map((product) => (
            <Product key={product.itemId} product={product} quantity={cart[product.itemId] ?? 0}
              onChange={(quantity) => change(product.itemId, quantity)} />
          ))}
        </ul>
      </section>

      <aside className="sheet copy" aria-labelledby="your-order">
        <h2 id="your-order">Your order</h2>
        {lines.length === 0 ? <p>Add something from the list, and it shows up here.</p> : (
          <>
            <Lines lines={lines} />
            <p className="total"><span>Total</span> <strong>{money(cartTotal(lines))}</strong></p>
            <Link to="/checkout" className="button">Go to checkout</Link>
          </>
        )}
      </aside>
    </div>
  );
}

function Product({ product: { itemId, name, unitPrice, currency, weightKg, dimensions }, quantity, onChange }) {
  return (
    <li>
      <ProductPicture itemId={itemId} />
      <div>
        <h2>{name}</h2>
        <p className="price">{money(unitPrice, currency)}</p>
        <details>
          <summary>More info</summary>
          <dl>
            <dt>Weight</dt><dd>{weightKg} kg</dd>
            <dt>Size</dt><dd>{dimensions.replaceAll('x', ' × ')} cm</dd>
          </dl>
        </details>
      </div>
      {quantity === 0
        ? <button type="button" className="button plain" onClick={() => onChange(1)} aria-label={`Add ${name}`}>Add</button>
        : <Stepper name={name} quantity={quantity} onChange={onChange} />}
    </li>
  );
}

export function Lines({ lines, currency }) {
  return (
    <ul className="lines">
      {lines.map(({ itemId, name, quantity, unitPrice }) => (
        <li key={itemId}><span>{quantity} × {name}</span> <span>{money(unitPrice * quantity, currency)}</span></li>
      ))}
    </ul>
  );
}
