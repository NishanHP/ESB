export function money(amount, currency = 'LKR') {
  return new Intl.NumberFormat('en-LK', {
    style: 'currency', currency, currencyDisplay: 'code', trailingZeroDisplay: 'stripIfInteger',
  }).format(amount);
}
