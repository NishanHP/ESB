// Line drawings, as on the side of a shipping box
const DRAWINGS = {
  'LAPTOP-1': <><path d="M14 14h36v24H14zM8 44h48l-4 6H12z" /><path d="M28 44h8" /></>,
  'PHONE-1': <><rect x="20" y="8" width="24" height="48" rx="4" /><path d="M29 50h6M29 13h6" /></>,
  'MOUSE-1': <><rect x="20" y="12" width="24" height="40" rx="12" /><path d="M32 12v14M20 26h24" /></>,
  'CABLE-1': <><path d="M10 20h12v8H10zM42 36h12v8H42z" /><path d="M22 24h10c12 0-12 16 0 16h10" /></>,
};
const BOX = <path d="M10 20l22-10 22 10v24L32 54 10 44zM10 20l22 10 22-10M32 30v24" />;

export function ProductPicture({ itemId }) {
  return (
    <svg className="picture" viewBox="0 0 64 64" aria-hidden="true">{DRAWINGS[itemId] ?? BOX}</svg>
  );
}
