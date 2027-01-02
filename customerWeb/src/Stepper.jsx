import { MAX_QUANTITY } from './cart.js';

export function Stepper({ name, quantity, onChange }) {
  return (
    <div className="stepper" role="group" aria-label={`Quantity of ${name}`}>
      <button type="button" onClick={() => onChange(quantity - 1)} aria-label={`One ${name} less`}>−</button>
      <output>{quantity}</output>
      <button type="button" onClick={() => onChange(quantity + 1)} disabled={quantity >= MAX_QUANTITY}
        aria-label={`One ${name} more`}>+</button>
    </div>
  );
}
