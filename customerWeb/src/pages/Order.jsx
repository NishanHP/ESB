import { useCallback, useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import { cancelOrder, getOrder, payOrder } from '../api.js';
import { code39 } from '../barcode.js';
import { money } from '../money.js';
import { hasFailed, isCancelling, isFinal, stagesOf, statusTitle } from '../stages.js';
import { Lines } from './Shop.jsx';

const REFRESH_MS = 3000;

export function Order() {
  const { orderId } = useParams();
  const [order, setOrder] = useState(null);
  const [error, setError] = useState(null);
  const [cancelError, setCancelError] = useState(null); // kept here, because the button can be gone by then

  const refresh = useCallback(async () => {
    try {
      setOrder(await getOrder(orderId));
      setError(null);
    } catch (e) {
      setError(e.message);
    }
  }, [orderId]);

  const done = order !== null && isFinal(order.status);
  useEffect(() => {
    if (done) {
      return undefined;
    }
    let timer;
    let stopped = false;
    async function keepRefreshing() {
      if (!document.hidden) {
        await refresh();
      }
      if (!stopped) {
        timer = setTimeout(keepRefreshing, REFRESH_MS);
      }
    }
    keepRefreshing();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, [done, refresh]);

  if (!order) {
    return error
      ? <div className="narrow"><p role="alert" className="problem">{error}</p><p><Link to="/orders">Go to my orders</Link></p></div>
      : <p>Loading your order</p>;
  }
  const { recipient, deliveryAddress, items, totalAmount, currency, paidAt } = order;
  return (
    <div className="order">
      <h1 role="status">{statusTitle(order)}</h1>
      <Advice order={order} />
      {error && <p role="alert" className="problem">{error} The last known status is shown.</p>}

      <article className="sheet waybill" aria-label={`Order ${orderId}`}>
        <div className="destination">
          <h2>Deliver to</h2>
          <address>
            <strong>{recipient.name}</strong>
            {deliveryAddress.street}<br />
            {[deliveryAddress.postalCode, deliveryAddress.city].filter(Boolean).join(' ')}<br />
            {recipient.phone}
          </address>
          <Barcode text={orderId} />
        </div>

        <ol className="stages" aria-label="Progress">
          {stagesOf(order).map(({ status, title, at }) => (
            <li key={status} className={at ? 'reached' : ''} aria-current={status === order.status ? 'step' : undefined}>
              <span>{title}</span>
              {at ? <time dateTime={at}>{when(at)}</time> : <span className="later">Not yet</span>}
            </li>
          ))}
        </ol>

        <div className="contents">
          <h2>Contents</h2>
          <Lines lines={items} currency={currency} />
        </div>

        {order.status === 'AWAITING_PAYMENT'
          ? <PaySlip orderId={orderId} amount={money(totalAmount, currency)} onPaid={refresh} />
          : <p className="total slip"><span>{paidAt ? 'Total paid' : 'Total'}</span> <strong>{money(totalAmount, currency)}</strong></p>}
      </article>
      {order.canCancel && <Cancel order={order} onDone={refresh} onError={setCancelError} />}
      {cancelError && <p role="alert" className="problem">{cancelError}</p>}
    </div>
  );
}

function PaySlip({ orderId, amount, onPaid }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  async function pay() {
    setBusy(true);
    setError(null);
    try {
      await payOrder(orderId);
      await onPaid(); // stays busy: the slip goes away once the payment is confirmed
    } catch (e) {
      setError(e.message);
      setBusy(false);
    }
  }

  return (
    <div className="slip due">
      <p className="total"><span>To pay</span> <strong>{amount}</strong></p>
      <button type="button" className="button" onClick={pay} disabled={busy}>
        {busy ? 'Confirming your payment' : `Pay ${amount}`}
      </button>
      <p className="hint">This is a demo. No card is needed and no money is taken.</p>
      {error && <p role="alert" className="problem">{error}</p>}
    </div>
  );
}

function Cancel({ order: { orderId, cancelUntil }, onDone, onError }) {
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);

  async function cancel() {
    setBusy(true);
    onError(null);
    try {
      await cancelOrder(orderId);
    } catch (e) {
      onError(e.message);
      setAsking(false);
    }
    await onDone(); // also after an error, because the order may have just been packed
    setBusy(false);
  }

  return (
    <section className="cancel" aria-label="Cancel this order">
      {asking ? (
        <>
          <p>Cancel this order? You can't undo this.</p>
          <button type="button" className="button" onClick={cancel} disabled={busy}>Yes, cancel it</button>
          <button type="button" className="button plain" onClick={() => setAsking(false)} disabled={busy}>Keep it</button>
        </>
      ) : (
        <>
          <button type="button" className="button plain" onClick={() => setAsking(true)}>Cancel order</button>
          {cancelUntil && <p className="hint">Possible until {when(cancelUntil)}, unless it's packed before then.</p>}
        </>
      )}
    </section>
  );
}

function Advice({ order }) {
  const { status, totalAmount, currency, paidAt, cancelRequestedAt } = order;
  if (isCancelling(order)) {
    return <p>We're asking the warehouse to stop. If it has just packed your order, the order still goes out.</p>;
  }
  if (hasFailed(status) && cancelRequestedAt) {
    return (
      <p>
        {paidAt
          ? `Nothing will be delivered. You paid ${money(totalAmount, currency)}. Contact us with the order number below to get it back.`
          : "You haven't paid, so there's nothing to get back."}
      </p>
    );
  }
  if (hasFailed(status)) {
    return (
      <p className="problem">
        We couldn't place this order, so nothing will be delivered. You paid {money(totalAmount, currency)}.
        Contact us with the order number below to get it back.
      </p>
    );
  }
  const advice = {
    AWAITING_PAYMENT: 'We start as soon as you pay.',
    PAID: "We're sending your order to the warehouse.",
    PLACED: "The warehouse is packing it. This page updates by itself, so you can also close it and come back.",
    PACKED: "We're planning the delivery route.",
    ON_HOLD: "It's packed, but something needs checking before delivery. You don't have to do anything.",
    DELIVERY_PLANNED: 'Your order has a place on a delivery route.',
  }[status];
  return (
    <>
      {cancelRequestedAt && <p>It was already packed, so we couldn't cancel it.</p>}
      {advice && <p>{advice}</p>}
    </>
  );
}

/** The order number as a barcode that a scanner can read. */
function Barcode({ text }) {
  const { bars, width } = code39(text);
  return (
    <figure>
      <svg className="barcode" viewBox={`0 0 ${width} 40`} preserveAspectRatio="none" aria-hidden="true">
        {bars.map((bar) => <rect key={bar.x} x={bar.x} width={bar.width} height="40" />)}
      </svg>
      <figcaption>{text}</figcaption>
    </figure>
  );
}

function when(at) {
  return new Date(at).toLocaleString(undefined, { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });
}
