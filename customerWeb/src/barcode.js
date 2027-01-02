// Code 39: each character is nine bars and spaces, of which the ones marked 1 are wide
const CODES = {
  0: '000110100', 1: '100100001', 2: '001100001', 3: '101100000', 4: '000110001', 5: '100110000', 6: '001110000',
  7: '000100101', 8: '100100100', 9: '001100100', A: '100001001', B: '001001001', C: '101001000', D: '000011001',
  E: '100011000', F: '001011000', G: '000001101', H: '100001100', I: '001001100', J: '000011100', K: '100000011',
  L: '001000011', M: '101000010', N: '000010011', O: '100010010', P: '001010010', Q: '000000111', R: '100000110',
  S: '001000110', T: '000010110', U: '110000001', V: '011000001', W: '111000000', X: '010010001', Y: '110010000',
  Z: '011010000', '-': '010000101', '*': '010010100',
};
const WIDE = 2.5;

/** Returns where the bars go. Works for the letters, digits and dashes of an order ID. */
export function code39(text) {
  const bars = [];
  let x = 0;
  for (const character of `*${text.toUpperCase()}*`) {
    const code = CODES[character];
    if (!code) {
      throw new Error(`Code 39 can't show ${character}`);
    }
    [...code].forEach((wide, index) => {
      const width = wide === '1' ? WIDE : 1;
      if (index % 2 === 0) {
        bars.push({ x, width });
      }
      x += width;
    });
    x += 1; // gap between characters
  }
  return { bars, width: x - 1 };
}
