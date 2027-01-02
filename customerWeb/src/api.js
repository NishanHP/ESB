import { getToken } from './auth.jsx';

async function request(path, { method = 'GET', body, login = true } = {}) {
  const headers = {};
  if (login) {
    headers.authorization = `Bearer ${await getToken()}`;
  }
  if (body) {
    headers['content-type'] = 'application/json';
  }

  let response;
  try {
    response = await fetch(`/api${path}`, { method, headers, body: body && JSON.stringify(body) });
  } catch {
    throw new Error("Can't reach the shop. Check your connection and try again");
  }
  const answer = await response.json().catch(() => null);
  if (!response.ok || answer === null) {
    throw new Error(answer?.problems?.join('. ') ?? answer?.error ?? 'The shop is not available right now. Try again soon');
  }
  return answer;
}

export const getProducts = () => request('/products', { login: false });
export const placeOrder = (order) => request('/orders', { method: 'POST', body: order });
export const payOrder = (orderId) => request(`/orders/${orderId}/pay`, { method: 'POST' });
export const cancelOrder = (orderId) => request(`/orders/${orderId}/cancel`, { method: 'POST' });
export const getOrders = () => request('/orders');
export const getOrder = (orderId) => request(`/orders/${encodeURIComponent(orderId)}`);
